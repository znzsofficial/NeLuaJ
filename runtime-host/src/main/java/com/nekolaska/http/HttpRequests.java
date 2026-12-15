package com.nekolaska.http;

import com.nekolaska.host.LuaTaskHost;

import javax.net.ssl.SSLException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Page-owned UTF-8 GET requests. Lua selects a trusted endpoint by key, never a URL.
 * All ordinary failures resume await with (nil, error, status, attempts).
 * Explicit cancel resumes the caller. Releasing a request or closing its page
 * silently detaches pending listeners. Close the owning page before this service.
 */
public final class HttpRequests implements LuaTaskHost.Requests, AutoCloseable {
    private final Map<String, URL> targets = new HashMap<>();
    private final Set<Request> live = new HashSet<>();
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(6));
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    // disconnect() can block on some stacks. Keep it off UI, Lua and deadline threads.
    private final ThreadPoolExecutor cleanup = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.DiscardPolicy());
    private final int maxBytes, deadlineMs;
    private volatile boolean closed;

    public HttpRequests(Map<String, String> endpoints) {
        this(endpoints, 256 * 1024, 7000);
    }

    HttpRequests(Map<String, String> endpoints, int maxBytes, int deadlineMs) {
        if (maxBytes < 1 || deadlineMs < 1) throw new IllegalArgumentException("Invalid HTTP limits");
        this.maxBytes = maxBytes;
        this.deadlineMs = deadlineMs;
        for (Map.Entry<String, String> entry : endpoints.entrySet()) {
            try {
                URL url = new URL(entry.getValue());
                boolean local = "http".equals(url.getProtocol()) && "127.0.0.1".equals(url.getHost());
                if ((!local && !"https".equals(url.getProtocol())) || url.getHost().isEmpty()
                        || url.getUserInfo() != null || url.getRef() != null)
                    throw new IllegalArgumentException("Expected a trusted HTTPS endpoint");
                targets.put(Objects.requireNonNull(entry.getKey()), url);
            } catch (MalformedURLException e) {
                throw new IllegalArgumentException("Invalid endpoint", e);
            }
        }
        io.allowCoreThreadTimeOut(true);
        cleanup.allowCoreThreadTimeOut(true);
        timer.setRemoveOnCancelPolicy(true);
    }

    @Override public Runnable register(String key, LuaTaskHost.Reply reply) {
        Objects.requireNonNull(reply);
        URL url = targets.get(key);
        String error;
        synchronized (live) {
            if (closed) error = "closed";
            else if (url == null) error = "unknown";
            else {
                Request request = new Request(key, url, reply);
                live.add(request);
                try {
                    request.deadline = timer.schedule(() -> request.stop("timeout"), deadlineMs, TimeUnit.MILLISECONDS);
                    io.execute(request.work);
                    return () -> request.stop(null);
                } catch (RejectedExecutionException busy) {
                    request.detach();
                    error = "busy";
                }
            }
        }
        reply.success(null, error, 0, 0);
        return () -> {};
    }

    /** Cancel all current requests for the key. Requests registered later are unaffected. */
    public boolean cancel(String key) {
        Request[] pending;
        synchronized (live) {
            if (closed) return false;
            pending = live.toArray(new Request[0]);
        }
        boolean cancelled = false;
        for (Request request : pending) {
            if (request.key.equals(key)) cancelled |= request.stop("cancelled");
        }
        return cancelled;
    }

    @Override public void close() {
        Request[] pending;
        synchronized (live) {
            if (closed) return;
            closed = true;
            pending = live.toArray(new Request[0]);
        }
        for (Request request : pending) request.stop(null);
        timer.shutdownNow();
        io.shutdownNow();
        cleanup.shutdown();
    }

    private final class Request {
        final String key;
        final URL url;
        final FutureTask<Void> work = new FutureTask<>(this::run, null);
        final AtomicReference<HttpURLConnection> active = new AtomicReference<>();
        volatile LuaTaskHost.Reply listener;
        ScheduledFuture<?> deadline;
        volatile int attempts;
        volatile int status;

        Request(String key, URL url, LuaTaskHost.Reply listener) {
            this.key = key;
            this.url = url;
            this.listener = listener;
        }

        LuaTaskHost.Reply detach() {
            synchronized (live) {
                LuaTaskHost.Reply target = listener;
                listener = null;
                live.remove(this);
                if (deadline != null) deadline.cancel(false);
                return target;
            }
        }

        boolean stop(String error) {
            LuaTaskHost.Reply target = detach();
            if (target == null) return false;
            work.cancel(true);
            io.remove(work);
            HttpURLConnection connection = active.get();
            if (connection != null) cleanup.execute(connection::disconnect);
            if (error != null && !closed) target.success(null, error, "cancelled".equals(error) ? 0 : status, attempts);
            return true;
        }

        void run() {
            String body = null;
            String error = null;
            while (listener != null) {
                status = 0;
                attempts++;
                try {
                    HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                    active.set(connection);
                    try {
                        if (listener == null) return;
                        connection.setInstanceFollowRedirects(false);
                        connection.setUseCaches(false);
                        connection.setConnectTimeout(2500);
                        connection.setReadTimeout(2500);
                        connection.setRequestProperty("Accept-Encoding", "identity");
                        status = connection.getResponseCode();
                        if (status >= 200 && status < 300) {
                            body = read(connection);
                            error = null;
                            break;
                        }
                        error = "http";
                        if ((status != 408 && status != 502 && status != 503 && status != 504)
                                || connection.getHeaderField("Retry-After") != null) break;
                    } finally {
                        try { connection.disconnect(); } finally { active.set(null); }
                    }
                } catch (TooLarge e) {
                    error = "too_large";
                    break;
                } catch (CharacterCodingException e) {
                    error = "invalid_text";
                    break;
                } catch (SSLException | ProtocolException | RuntimeException e) {
                    error = "network";
                    break;
                } catch (IOException e) {
                    error = e instanceof SocketTimeoutException ? "timeout" : "network";
                }
                if (attempts >= 2 || listener == null) break;
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            LuaTaskHost.Reply target = detach();
            if (target != null && !closed) target.success(error == null ? body : null, error, status, attempts);
        }

        String read(HttpURLConnection connection) throws IOException {
            if (connection.getContentLengthLong() > maxBytes) throw new TooLarge();
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = stream.read(buffer)) != -1;) {
                    if (listener == null) throw new IOException("Cancelled");
                    if (n > maxBytes - bytes.size()) throw new TooLarge();
                    bytes.write(buffer, 0, n);
                }
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            }
        }
    }

    private static final class TooLarge extends IOException {}
}
