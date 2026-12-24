package com.nekolaska.ui;

import java.io.*;
import java.nio.charset.CharacterCodingException;
import org.junit.Test;
import static org.junit.Assert.*;

public class DocumentAccessTest {
    @Test public void replacementRevokesOnlyOldReadsAndRejectsLateData() {
        var access = new DocumentAccess();
        String a = "content://docs/a", b = "content://docs/b";
        int[] cancelled = {0};
        access.remember(a);
        access.remember(b);
        long id = access.id(a);
        var first = access.begin(id, () -> cancelled[0]++);
        var second = access.begin(id, () -> cancelled[0]++);
        var unrelated = access.begin(access.id(b), () -> fail("Completed stream cancelled"));
        assertEquals(a, first.uri);
        access.remember(a);
        assertEquals(2, cancelled[0]);
        assertFalse(first.finish());
        assertFalse(second.finish());
        assertThrows(SecurityException.class, () -> access.begin(id, () -> {}));
        assertTrue(unrelated.finish());
        var replacement = access.begin(access.id(a), () -> cancelled[0]++);
        access.close();
        access.close();
        assertFalse(replacement.finish());
        assertEquals(3, cancelled[0]);
    }

    @Test public void oldestOpenStreamIsRevokedAtSelectionLimit() {
        var access = new DocumentAccess();
        String uri = "content://docs/old";
        access.remember(uri);
        boolean[] cancelled = {false};
        var oldest = access.begin(access.id(uri), () -> cancelled[0] = true);
        for (int i = 0; i < 16; i++) access.remember("content://docs/" + i);
        assertTrue(cancelled[0]);
        assertFalse(oldest.finish());
    }

    @Test public void selectionExpiresOnReplacementEvictionAndClose() {
        var access = new DocumentAccess();
        assertFalse(access.remember("file:///tmp/test"));
        String name = "content://docs/one";
        assertEquals(0L, access.id(name));
        assertTrue(access.remember(name));
        long first = access.id(name);
        assertEquals(name, access.lookup(first));
        assertEquals(0L, new DocumentAccess().id(name));
        access.remember(name);
        assertNull(access.lookup(first));
        for (int i = 1; i <= 16; i++) access.remember("content://docs/" + i);
        assertEquals(0L, access.id(name));
        access.close();
        assertEquals(0L, access.id("content://docs/16"));
        assertFalse(access.remember(name));
    }

    @Test public void strictTextReadIsBoundedAndClosesOnFailure() throws Exception {
        int max = 256 * 1024;
        assertEquals(max, DocumentAccess.text(new ByteArrayInputStream(new byte[max])).length());
        boolean[] closed = {false};
        var large = new ByteArrayInputStream(new byte[max + 1]) {
            @Override public void close() { closed[0] = true; }
        };
        assertThrows(IOException.class, () -> DocumentAccess.text(large));
        assertTrue(closed[0]);
        assertThrows(CharacterCodingException.class, () ->
                DocumentAccess.text(new ByteArrayInputStream(new byte[]{(byte) 0xff})));
    }
}
