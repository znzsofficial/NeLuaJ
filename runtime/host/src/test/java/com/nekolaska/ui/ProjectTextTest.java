package com.nekolaska.ui;

import org.junit.Test;
import com.nekolaska.layout.ImageAsset;
import java.io.*;
import java.nio.charset.CharacterCodingException;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProjectTextTest {
    @Test public void imagePathsAndDecodeLimitsAreCheckedBeforeAllocation() throws Exception {
        var data = new byte[]{(byte) 0xff, 0, 1};
        var text = new ProjectText(path -> {
            assertEquals("图/avatar.PNG", path);
            return new ByteArrayInputStream(data);
        });
        assertArrayEquals(data, text.image("assets/图/avatar.PNG"));
        for (String bad : new String[]{"assets/../a.png", "assets/.a.jpg", "assets//a.png",
                "icon.png", "assets/x.svg", "https://example.org/a.png", "assets/a\\b.webp"})
            assertThrows(bad, IllegalArgumentException.class, () -> text.image(bad));
        assertEquals(1, ImageAsset.sample(512, 512));
        assertEquals(2, ImageAsset.sample(513, 512));
        assertEquals(8, ImageAsset.sample(16384, 1));
        assertThrows(IOException.class, () -> ImageAsset.sample(16384, 16384));
        assertThrows(IOException.class, () -> ImageAsset.sample(-1, 0));
    }

    @Test public void rejectsReservedNamesBeforeOpeningAnything() throws Exception {
        var text = new ProjectText(path -> {
            assertEquals("nelua.json", path);
            return new ByteArrayInputStream("{}".getBytes(UTF_8));
        });
        for (String path : new String[]{"", "/a", "a/", "a//b", "../x", "x/./b", ".secret", "a\\b",
                "a:b", "a./b", "a /b", "x\n", "main.LUA", "a/b.lUaC", "modules.LIST", "nelua.json",
                "NELUA.MANIFEST", "a".repeat(234)})
            assertThrows(path, IllegalArgumentException.class, () -> text.asset(path));
        assertEquals("{}", text.configuration());
    }

    @Test public void validatesUtf8AndByteLimitAndClosesOnEveryPath() throws Exception {
        String large = "🙂".repeat(65536);
        for (byte[] data : new byte[][]{large.getBytes(UTF_8), new byte[262145], {(byte)0x80}}) {
            AtomicBoolean closed = new AtomicBoolean();
            var text = new ProjectText(path -> new ByteArrayInputStream(data) {
                @Override public void close() { closed.set(true); }
            });
            if (data.length == 262144) assertEquals(large, text.asset("图/文本.txt"));
            else if (data.length > 262144) assertThrows(IOException.class, () -> text.asset("large"));
            else assertThrows(CharacterCodingException.class, () -> text.asset("broken"));
            assertTrue(closed.get());
        }
    }

    @Test public void interruptDuringReadStopsAtBlockBoundaryAndCloses() {
        AtomicBoolean closed = new AtomicBoolean();
        var text = new ProjectText(path -> new ByteArrayInputStream(new byte[16384]) {
            @Override public int read(byte[] b, int off, int len) {
                assertEquals(0, pos);
                Thread.currentThread().interrupt();
                return super.read(b, off, len);
            }
            @Override public void close() { closed.set(true); }
        });
        try {
            assertThrows(InterruptedIOException.class, () -> text.asset("large"));
            assertTrue(closed.get());
        } finally {
            Thread.interrupted();
        }
    }
}
