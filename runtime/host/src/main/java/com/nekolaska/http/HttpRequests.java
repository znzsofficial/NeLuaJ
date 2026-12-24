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
 * Page-owned UTF-8 GET and POST requests. Lua selects a trusted endpoint by key, never a URL.
 * All ordinary failures resume await with (nil, error, status, attempts).
 * Explicit cancel resumes the caller. Releasing a request or closing its page
 * silently detaches pending listeners. Close the owning page before this service.
 */
public final class HttpRequests implements LuaTaskHost.Requests, AutoCloseable {
    private static final int BACKOFF_MS = 200;
    private final Map<String, URL> targets = new HashMap<>();
    private final Set<Request> live = new HashSet<>();
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(6));
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    // disconnect() can block on some stacks. Keep it off UI, Lua and deadline threads.
    private final ThreadPoolExecutor cleanup = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.DiscardPolicy());
    private final int maxBytes, deadlineMs;
    private final Connections connections;
    private volatile boolean closed;

    @FunctionalInterface
    interface Connections {
        HttpURLConnection open(URL url) throws IOException;
    }

    public HttpRequests(Map<String, String> endpoints) {
        this(endpoints, 256 * 1024, 7000);
    }

    HttpRequests(Map<String, String> endpoints, int maxBytes, int deadlineMs) {
        this(endpoints, maxBytes, deadlineMs, url -> (HttpURLConnection) url.openConnection());
    }

    HttpRequests(Map<String, String> endpoints, int maxBytes, int deadlineMs, Connections connections) {
        this.connections = Objects.requireNonNull(connections);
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
        return enqueue(key, HttpRequestSpec.get(targets.get(key)), reply);
    }

    public Runnable registerRequest(Object[] args, LuaTaskHost.Reply reply) {
        Objects.requireNonNull(reply);
        HttpRequestSpec spec;
        String key;
        try {
            if (args == null || args.length != 1 || !(args[0] instanceof HttpOptions options)
                    || options.endpoint() == null || options.endpoint().isEmpty())
                throw new IllegalArgumentException();
            key = options.endpoint();
            spec = HttpRequestSpec.prepare(targets.get(key), options);
        } catch (IOException | IllegalArgumentException | ClassCastException invalid) {
            reply.success(null, "arguments", 0, 0);
            return () -> {};
        }
        return enqueue(key, spec, reply);
    }

    private Runnable enqueue(String key, HttpRequestSpec spec, LuaTaskHost.Reply reply) {
        Objects.requireNonNull(reply);
        String error;
        synchronized (live) {
            if (closed) error = "closed";
            else if (spec.url == null) error = "unknown";
            else {
                Request request = new Request(key, spec, reply);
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
        final HttpRequestSpec spec;
        final FutureTask<Void> work = new FutureTask<>(this::run, null);
        final AtomicReference<HttpURLConnection> active = new AtomicReference<>();
        final long expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMs);
        volatile LuaTaskHost.Reply listener;
        ScheduledFuture<?> deadline;
        volatile int attempts;
        volatile int status;

        Request(String key, HttpRequestSpec spec, LuaTaskHost.Reply listener) {
            this.key = key;
            this.spec = spec;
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
            if (connection != null) cleanup.execute(() -> {
                try { disconnect(connection); }
                catch (RuntimeException ignored) { /* cancellation has already detached the listener */ }
            });
            if (error != null && !closed) target.success(null, error, "cancelled".equals(error) ? 0 : status, attempts);
            return true;
        }

        // Claim only when the cleanup job actually runs. If it is queued or
        // discarded, the I/O thread can still release the connection itself.
        private void disconnect(HttpURLConnection connection) {
            if (active.compareAndSet(connection, null)) connection.disconnect();
        }

        // Claim each attempt under the same lock as cancellation. The timer
        // may run late, so queueing and retry delay must count here too.
        private boolean beginAttempt() {
            synchronized (live) {
                if (listener == null || closed || expires - System.nanoTime() <= 0) return false;
                status = 0;
                attempts++;
                return true;
            }
        }

        void run() {
            String body = null;
            String error = null;
            while (true) {
                if (!beginAttempt()) {
                    error = "timeout";
                    break;
                }
                try {
                    HttpURLConnection connection = connections.open(spec.url);
                    active.set(connection);
                    try {
                        if (listener == null) return;
                        connection.setInstanceFollowRedirects(false);
                        connection.setUseCaches(false);
                        connection.setConnectTimeout(2500);
                        connection.setReadTimeout(2500);
                        connection.setRequestProperty("Accept-Encoding", "identity");
                        spec.headers.forEach(connection::setRequestProperty);
                        if (spec.body != null) {
                            connection.setRequestMethod("POST");
                            connection.setDoOutput(true);
                            // Fixed-length streaming also disables automatic replay on authentication.
                            connection.setFixedLengthStreamingMode(spec.body.length);
                            if (listener == null || closed) return;
                            try (var output = connection.getOutputStream()) {
                                for (int i = 0; i < spec.body.length; i += 8192) {
                                    if (listener == null || closed) return;
                                    output.write(spec.body, i, Math.min(8192, spec.body.length - i));
                                }
                            }
                        }
                        if (listener == null || closed) return;
                        status = connection.getResponseCode();
                        if (listener == null || closed) return;
                        if (status >= 200 && status < 300) {
                            body = read(connection);
                            error = null;
                            break;
                        }
                        error = "http";
                        if ((status != 408 && status != 502 && status != 503 && status != 504)
                                || connection.getHeaderField("Retry-After") != null) break;
                    } finally {
                        disconnect(connection);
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
                // Preserve the concrete failure if even the backoff cannot
                // fit. Waiting for the timer would mask it as a timeout.
                if (spec.body != null || attempts >= 2 || listener == null || closed ||
                        expires - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(BACKOFF_MS)) break;
                try {
                    Thread.sleep(BACKOFF_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            LuaTaskHost.Reply target = detach();
            if (target != null && !closed) target.success(error == null ? body : null, error, status, attempts);
        }

        String read(HttpURLConnection connection) throws IOException {
            long expected = connection.getContentLengthLong();
            if (expected > maxBytes) throw new TooLarge();
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = stream.read(buffer)) != -1;) {
                    if (listener == null) throw new IOException("Cancelled");
                    if (n > maxBytes - bytes.size()) throw new TooLarge();
                    bytes.write(buffer, 0, n);
                }
                // Some stacks signal an early EOF as an ordinary end of stream.
                // Never deliver a truncated prefix as a successful UTF-8 body.
                if (expected >= 0 && bytes.size() < expected)
                    throw new IOException("Truncated HTTP response");
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            }
        }
    }

    private static final class TooLarge extends IOException {}
}
