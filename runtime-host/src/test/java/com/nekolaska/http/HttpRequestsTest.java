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
