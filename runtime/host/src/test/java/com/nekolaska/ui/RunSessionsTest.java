package com.nekolaska.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class RunSessionsTest {
    @Test public void imageResourcesCloseExactlyOnceAfterLastDetachOrCacheExpiry() throws Exception {
        var timers = new ArrayList<Runnable>();
        var released = new ArrayList<String>();
        var runs = new RunSessions<String>(timers::add, released::add);
        runs.start("id", "image");
        assertEquals("image", runs.acquire("id")); // child page
        runs.release("id", true);
        assertEquals("image", runs.tryAcquire("id")); // recreated root
        runs.release("id", false);
        runs.release("id", true);
        assertEquals("image", runs.tryAcquire("id"));
        timers.get(0).run();
        assertTrue(released.isEmpty());
        runs.release("id", false);
        assertEquals(java.util.List.of("image"), released);
        assertNull(runs.tryAcquire("id"));
        for (String id : new String[]{"a", "b", "c"}) {
            runs.start(id, id);
            runs.release(id, true);
        }
        assertEquals(java.util.List.of("image", "a"), released);
        timers.forEach(Runnable::run);
        assertEquals(java.util.List.of("image", "a", "b", "c"), released);
    }

    @Test public void shutdownCannotLeaveAnIdleImageWithNoExpirationCallback() {
        var runs = new RunSessions<String>(expire -> {
            throw new java.util.concurrent.RejectedExecutionException("stopped");
        });
        runs.start("id", "old");
        runs.release("id", true);
        assertThrows(IOException.class, () -> runs.acquire("id"));
    }

    @Test public void childPinSurvivesParentCloseAndDelayedUiDispatch() throws Exception {
        var timer = new ArrayList<Runnable>();
        var runs = new RunSessions<String>(timer::add);
        runs.start("id", "original");
        runs.release("id", true);
        assertEquals("original", runs.acquire("id"));
        timer.get(0).run();
        assertEquals("original", runs.acquire("id"));
        runs.release("id", false);
        runs.release("id", false);
        assertThrows(IOException.class, () -> runs.acquire("id"));
    }

    @Test public void childKeepsOriginalImageAfterParentCloses() throws Exception {
        var runs = new RunSessions<Object>(unused -> fail("Normal close should expire immediately"));
        Object first = new Object();
        runs.start("first", first);
        runs.start("second", new Object());
        assertSame(first, runs.acquire("first"));
        runs.release("first", false);
        assertSame(first, runs.acquire("first"));
        runs.release("first", false);
        runs.release("first", false);
        assertThrows(IOException.class, () -> runs.acquire("first"));
        assertNotSame(first, runs.acquire("second"));
    }

    @Test public void staleExpiryCannotEvictRecreatedSessionsOrTheirNewGracePeriod() throws Exception {
        var timers = new ArrayList<Runnable>();
        var runs = new RunSessions<String>(timers::add);
        runs.start("id", "original");
        runs.release("id", true);
        assertEquals("original", runs.acquire("id"));
        runs.release("id", true);
        timers.get(0).run();
        assertEquals("original", runs.acquire("id"));
        timers.get(1).run();
        assertEquals("original", runs.acquire("id"));
        runs.release("id", false);
        runs.release("id", true);
        timers.get(2).run();
        assertThrows(IOException.class, () -> runs.acquire("id"));
    }

    @Test public void recreationWindowHasBoundedIdleCapacity() throws Exception {
        var runs = new RunSessions<String>(unused -> {});
        runs.start("live", "live");
        for (String id : new String[]{"a", "b", "c"}) {
            runs.start(id, id);
            runs.release(id, true);
        }
        assertThrows(IOException.class, () -> runs.acquire("a"));
        assertEquals("live", runs.acquire("live"));
        assertEquals("b", runs.acquire("b"));
        assertEquals("c", runs.acquire("c"));
    }

    @Test public void storeIdentityDependsOnDirectoryAndPackageAndPreservesExistingFiles() {
        String scope = UUID.randomUUID().toString();
        String pkg = "org.example.app";
        String name = new RunStorage(scope, pkg).preferences;
        assertEquals("run-" + scope + "-" + UUID.nameUUIDFromBytes(pkg.getBytes(StandardCharsets.UTF_8)), name);
        assertNotEquals(name, new RunStorage(UUID.randomUUID().toString(), pkg).preferences);
        assertNotEquals(name, new RunStorage(scope, "org.example.other").preferences);
        assertThrows(IllegalArgumentException.class, () -> new RunStorage("0-0-0-0-0", pkg));
    }

    @Test public void anonymousRunsUseSeparateBoundedMemoryAndRecoverAfterRemoval() {
        var first = new RunStorage(null, "org.example.app");
        var other = new RunStorage(null, "org.example.app");
        assertNull(first.preferences);
        String value = "a".repeat(65536);
        for (int i = 0; i < 4; i++) assertEquals(true, first.transientRequest("store.put", "" + i, value)[0]);
        assertEquals("storage", first.transientRequest("store.put", "large", "1")[1]);
        assertEquals(value, first.transientRequest("store.get", "0", null)[0]);
        assertNull(other.transientRequest("store.get", "0", null)[0]);
        first.transientRequest("store.remove", "0", null);
        assertEquals(true, first.transientRequest("store.put", "large", value)[0]);
    }
}
