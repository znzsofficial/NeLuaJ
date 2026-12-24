package com.nekolaska.compiler;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class JavaPlatformTypesTest {
    private static InputStream resource() {
        return JavaPlatformTypes.class.getResourceAsStream("/nelua-platform.zip");
    }

    private static char[][] objectName() {
        return new char[][]{"java".toCharArray(), "lang".toCharArray(), "Object".toCharArray()};
    }

    @Test public void missingInvalidAndCancelledLoadsNeverPublishAnIndex() throws Exception {
        var opens = new AtomicInteger();
        var archive = new JavaPlatformTypes.Archive(() -> switch (opens.incrementAndGet()) {
            case 1 -> null;
            case 2 -> new ByteArrayInputStream(new byte[0]);
            default -> resource();
        });
        assertThrows(IOException.class, () -> archive.open(() -> false));
        assertThrows(IOException.class, () -> archive.open(() -> false));
        var checks = new AtomicInteger();
        assertThrows(CancellationException.class, () -> archive.open(() -> checks.incrementAndGet() > 4));
        var active = archive.open(() -> false);
        assertTrue(active.contains("java/lang/Object"));
        assertTrue(active.isPackage(null, "java".toCharArray()));
        assertFalse(active.contains("demo/Example"));
        assertThrows(CancellationException.class, () -> archive.open(() -> true));
        assertNotNull(archive.open(() -> false).findType(objectName()));
        assertEquals(4, opens.get());
    }

    @Test public void concurrentSessionsReuseOnlyArchiveData() throws Exception {
        var opens = new AtomicInteger();
        var archive = new JavaPlatformTypes.Archive(() -> {
            opens.incrementAndGet();
            return resource();
        });
        var cancelled = new AtomicBoolean();
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> archive.open(cancelled::get));
            var second = workers.submit(() -> archive.open(() -> false));
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertNotSame(a, b);
            assertEquals(1, opens.get());
            assertNotSame(a.findType(objectName()).getBinaryType(), b.findType(objectName()).getBinaryType());
            cancelled.set(true);
            assertThrows(CancellationException.class, () -> a.findType(objectName()));
            a.cleanup();
            assertNotNull(b.findType(objectName()));
        } finally {
            workers.shutdownNow();
        }
    }
}
