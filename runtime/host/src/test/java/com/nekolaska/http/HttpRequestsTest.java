package com.nekolaska.http;

import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class HttpRequestsTest {
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final AtomicInteger hits = new AtomicInteger();
    private final CountDownLatch twoActive = new CountDownLatch(2);
    private final CountDownLatch release = new CountDownLatch(1);
    private HttpServer server;
    private String base;

    private static final class Replies implements LuaTaskHost.Reply {
        final BlockingQueue<Object[]> results = new LinkedBlockingQueue<>();
        @Override public void success(Object... values) { results.add(values); }
        @Override public void failure(Throwable failure) { results.add(new Object[]{failure}); }
        void expect(Object... values) throws Exception {
            assertArrayEquals(values, results.poll(4, TimeUnit.SECONDS));
        }
    }

    @Before public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.createContext("/retry", e -> send(e, hits.incrementAndGet() == 1 ? 503 : 200, "成功".getBytes(UTF_8)));
        server.createContext("/miss", e -> send(e, 404, new byte[0]));
        server.createContext("/redirect", e -> {
            e.getResponseHeaders().add("Location", base + "/retry");
            send(e, 302, new byte[0]);
        });
        server.createContext("/big", e -> send(e, 200, new byte[50]));
        server.createContext("/invalid", e -> send(e, 200, new byte[]{(byte) 0xff}));
        server.createContext("/wait", e -> {
            twoActive.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            send(e, 200, new byte[0]);
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void send(HttpExchange e, int status, byte[] data) throws IOException {
        try (e) {
            e.sendResponseHeaders(status, 0); // chunked, no size hint
            e.getResponseBody().write(data);
        }
    }

    @After public void stop() {
        release.countDown();
        if (server != null) server.stop(0);
        pool.shutdownNow();
    }

    @Test public void pageContinuesAfter404AndRetries503() throws Exception {
        try (var client = new HttpRequests(Map.of("a", base + "/miss", "b", base + "/retry"));
             var page = new LuaPage(1, 0, e -> fail(e.toString()), g -> {}, client)) {
            var result = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.launch("http", """
                    local first, err, code, n = await("a")
                    local body, problem, ok, attempts = await("b")
                    return first, err, code, n, body, problem, ok, attempts
                    """, 7000, result::complete);
            var response = result.get(9, TimeUnit.SECONDS);
            assertEquals(String.valueOf(response.error), TaskScope.Status.SUCCESS, response.status);
            assertArrayEquals(new Object[]{null,"http",404L,1L,"成功",null,200L,2L}, response.value);
            assertEquals(2, hits.get());
        }
    }

    @Test public void endpointsDoNotFollowRedirectsOrAcceptOversizeOrInvalidText() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new HttpRequests(Map.of("bad", "http://example.org/")));
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("a", base + "/redirect", "b", base + "/big",
                "c", base + "/invalid"), 16, 4000)) {
            client.register("a", replies);
            replies.expect(null, "http", 302, 1);
            assertEquals(0, hits.get());
            client.register("b", replies);
            replies.expect(null, "too_large", 200, 1);
            client.register("c", replies);
            replies.expect(null, "invalid_text", 200, 1);
            client.register(base, replies);
            replies.expect(null, "unknown", 0, 0);
        }
    }

    @Test public void truncatedSuccessRetriesWithoutPublishingPartialText() throws Exception {
        server.createContext("/short", exchange -> {
            if (hits.incrementAndGet() > 1) {
                send(exchange, 200, "complete".getBytes(UTF_8));
                return;
            }
            try (exchange) {
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.sendResponseHeaders(200, 8);
                exchange.getResponseBody().write("part".getBytes(UTF_8));
            }
        });
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("short", base + "/short"))) {
            client.register("short", replies);
            replies.expect("complete", null, 200, 2);
            assertEquals(2, hits.get());
            assertTrue(replies.results.isEmpty());
        }
    }

    @Test public void retryAfterPreventsImmediateReplay() throws Exception {
        server.createContext("/later", exchange -> {
            hits.incrementAndGet();
            exchange.getResponseHeaders().set("Retry-After", "60");
            send(exchange, 503, new byte[0]);
        });
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("later", base + "/later"))) {
            client.register("later", replies);
            replies.expect(null, "http", 503, 1);
            assertEquals(1, hits.get());
        }
    }

    @Test public void endpointQueryIsEncodedAndBodyIsUtf8() throws Exception {
        server.createContext("/echo", exchange -> {
            String response = exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawQuery()
                    + " " + exchange.getRequestHeaders().getFirst("Accept")
                    + " " + exchange.getRequestHeaders().getFirst("Content-Type")
                    + " " + new String(exchange.getRequestBody().readAllBytes(), UTF_8);
            send(exchange, 201, response.getBytes(UTF_8));
        });
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("echo", base + "/echo?fixed=%2F", "read", base + "/echo"))) {
            var query = Map.of("z", "你 #", "a+b", "&=/~");
            client.registerRequest(new Object[]{new HttpOptions("echo", "POST", query,
                    Map.of("accept", "application/json", "content-type", "application/json"), "{\"值\":\"😀\"}")}, replies);
            replies.expect("POST fixed=%2F&a%2Bb=%26%3D%2F~&z=%E4%BD%A0%20%23 application/json application/json {\"值\":\"😀\"}",
                    null, 201, 1);
            client.registerRequest(new Object[]{new HttpOptions("read", "GET", Map.of("q", "%20"),
                    Map.of("Accept", "text/plain"), null)}, replies);
            replies.expect("GET q=%2520 text/plain null ", null, 201, 1);
            client.registerRequest(new Object[]{new HttpOptions("read", "POST", Map.of(),
                    Map.of("Accept", "*/*"), null)}, replies);
            replies.expect("POST null */* text/plain; charset=utf-8 ", null, 201, 1);
        }
    }

    @Test public void postNeverReplaysOnHttpErrorsOrRedirectsAndGetStillRetries() throws Exception {
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("write", base + "/retry", "redirect", base + "/redirect"))) {
            client.registerRequest(new Object[]{new HttpOptions("write", "POST", Map.of(), Map.of(), "ok")}, replies);
            replies.expect(null, "http", 503, 1);
            client.registerRequest(new Object[]{new HttpOptions("redirect", "POST", Map.of(), Map.of(), "")}, replies);
            replies.expect(null, "http", 302, 1);
            assertEquals(1, hits.getAndSet(0));
            client.registerRequest(new Object[]{new HttpOptions("write", "GET", Map.of(), Map.of(), null)}, replies);
            replies.expect("成功", null, 200, 2);
        }
        try (var client = new HttpRequests(Map.of("write", base + "/retry"), 1024, 3000,
                url -> { throw new IOException("offline"); })) {
            client.registerRequest(new Object[]{new HttpOptions("write", "POST", Map.of(), Map.of(), "ok")}, replies);
            replies.expect(null, "network", 0, 1);
        }
    }

    @Test public void invalidArgumentsNeverReachTransport() throws Exception {
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("a", base + "/retry"))) {
            for (Object option : new Object[]{"not a record", HttpOptions.invalid(),
                    new HttpOptions("a", "DELETE", Map.of(), Map.of(), null),
                    new HttpOptions("a", "GET", Map.of(), Map.of(), ""),
                    new HttpOptions("a", "GET", Map.of("", "bad"), Map.of(), null),
                    new HttpOptions("a", "GET", Map.of("q", " ".repeat(1400)), Map.of(), null),
                    new HttpOptions("a", "POST", Map.of(), Map.of(), "中".repeat(90000)),
                    new HttpOptions("a", "POST", Map.of(), Map.of(), "\ud800"),
                    new HttpOptions("a", "POST", Map.of(), Map.of("Host", "localhost"), null),
                    new HttpOptions("a", "GET", Map.of(), Map.of("Accept", "a", "ACCEPT", "b"), null),
                    new HttpOptions("a", "GET", Map.of(), Map.of("Accept", "a\r\nCookie: b"), null)}) {
                client.registerRequest(new Object[]{option}, replies);
                replies.expect(null, "arguments", 0, 0);
            }
            client.registerRequest(new Object[]{new HttpOptions(base, "GET", Map.of(), Map.of(), null)}, replies);
            replies.expect(null, "unknown", 0, 0);
            assertEquals(0, hits.get());
        }
    }

    @Test public void cancellingUploadClosesOutputWithoutRetryOrLateResponse() throws Exception {
        var replies = new Replies();
        var writing = new CountDownLatch(1);
        var disconnected = new CompletableFuture<Void>();
        var closedOutput = new CountDownLatch(1);
        var releases = new AtomicInteger();
        try (var client = new HttpRequests(Map.of("send", base + "/wait"), 1024, 5000, url ->
                new HttpURLConnection(url) {
                    @Override public void connect() {}
                    @Override public boolean usingProxy() { return false; }
                    @Override public java.io.OutputStream getOutputStream() {
                        return new java.io.OutputStream() {
                            @Override public void write(int b) {
                                writing.countDown();
                                disconnected.orTimeout(3, TimeUnit.SECONDS).join();
                            }
                            @Override public void close() { closedOutput.countDown(); }
                        };
                    }
                    @Override public int getResponseCode() { hits.incrementAndGet(); return 200; }
                    @Override public void disconnect() {
                        releases.incrementAndGet();
                        disconnected.complete(null);
                    }
                })) {
            client.registerRequest(new Object[]{new HttpOptions("send", "POST", Map.of(), Map.of(), "x")}, replies);
            assertTrue(writing.await(2, TimeUnit.SECONDS));
            assertTrue(client.cancel("send"));
            replies.expect(null, "cancelled", 0, 1);
            assertTrue(closedOutput.await(2, TimeUnit.SECONDS));
            assertEquals(1, releases.get());
            assertEquals(0, hits.get());
            assertTrue(replies.results.isEmpty());
        }
    }

    @Test public void cancellationDuringRetryDisconnectsOnceAndSkipsTheBody() throws Exception {
        var retry = new CountDownLatch(1);
        var disconnected = new CompletableFuture<Void>();
        var releases = new AtomicInteger();
        var reads = new AtomicInteger();
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("key", base + "/retry", "hold", base + "/wait",
                "next", base + "/miss"), 1024, 5000, url -> {
            if (!url.getPath().equals("/retry") || hits.get() == 0)
                return (HttpURLConnection) url.openConnection();
            return new HttpURLConnection(url) {
                @Override public void connect() {}
                @Override public boolean usingProxy() { return false; }
                @Override public int getResponseCode() {
                    retry.countDown();
                    // Simulate a transport that ignores interruption and returns late headers.
                    disconnected.orTimeout(3, TimeUnit.SECONDS).join();
                    return 200;
                }
                @Override public long getContentLengthLong() {
                    reads.incrementAndGet();
                    return 0;
                }
                @Override public void disconnect() {
                    releases.incrementAndGet();
                    disconnected.complete(null);
                }
            };
        })) {
            // Reserve one of the two workers so "next" runs after the retry's finally block.
            client.register("hold", new Replies());
            client.register("key", replies);
            assertTrue(retry.await(3, TimeUnit.SECONDS));
            assertTrue(client.cancel("key"));
            replies.expect(null, "cancelled", 0, 2);
            client.register("next", replies);
            replies.expect(null, "http", 404, 1);
            assertEquals(1, releases.get());
            assertEquals(0, reads.get());
            assertTrue(replies.results.isEmpty());
        }
    }

    @Test public void closingPageSuppressesActiveAndQueuedRetries() throws Exception {
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("wait", base + "/wait", "later", base + "/retry"))) {
            client.register("wait", replies);
            client.register("wait", replies);
            assertTrue(twoActive.await(3, TimeUnit.SECONDS));
            client.register("later", replies);
        }
        release.countDown();
        assertNull(replies.results.poll(400, TimeUnit.MILLISECONDS));
        assertEquals(0, hits.get());
    }

    @Test public void deadlineWinsAndLateReleaseIsSafe() throws Exception {
        var replies = new Replies();
        try (var client = new HttpRequests(Map.of("slow", base + "/wait"), 20, 500)) {
            Runnable cancel = client.register("slow", replies);
            replies.expect(null, "timeout", 0, 1);
            cancel.run();
            assertFalse(client.cancel("slow"));
            assertTrue(replies.results.isEmpty());
        }
    }

    @Test public void cancellationReclaimsSlotsAndOnlyExplicitCancelWakesWaiters() throws Exception {
        var replies = new Replies();
        var client = new HttpRequests(Map.of("active", base + "/wait", "queued", base + "/wait"));
        try (client) {
            client.register("active", replies);
            Runnable releaseOne = client.register("active", replies);
            assertTrue(twoActive.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 6; i++) client.register("queued", replies);
            client.register("queued", replies);
            replies.expect(null, "busy", 0, 0);
            assertTrue(client.cancel("queued"));
            for (int i = 0; i < 6; i++) replies.expect(null, "cancelled", 0, 0);
            assertFalse(client.cancel("queued"));
            client.register("queued", replies);
            releaseOne.run();
            releaseOne.run();
            assertTrue(client.cancel("active"));
            replies.expect(null, "cancelled", 0, 1);
        }
        release.countDown();
        client.register("active", replies);
        replies.expect(null, "closed", 0, 0);
        assertTrue(replies.results.isEmpty());
    }
}
