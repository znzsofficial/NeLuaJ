package com.nekolaska.ui;

import com.nekolaska.host.LuaTaskHost;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class DocumentExportTest {
    private static final class Reply implements LuaTaskHost.Reply {
        Object[] result;
        @Override public void success(Object... values) { assertNull(result); result = values; }
        @Override public void failure(Throwable error) { throw new AssertionError(error); }
    }

    @Test public void invalidNamesAndOversizedUtf8NeverOpenPicker() {
        for (String name : new String[]{"", "..", "x/y", "x\\y", "line\nbreak", "a".repeat(129)}) {
            var reply = new Reply();
            assertNull(DocumentExport.prepare(name, "ok", reply));
            assertArrayEquals(new Object[]{null, "arguments"}, reply.result);
        }
        var reply = new Reply();
        assertNull(DocumentExport.prepare("test", "甲".repeat(DocumentExport.MAX_BYTES / 3 + 1), reply));
        assertArrayEquals(new Object[]{null, "limit"}, reply.result);
    }

    @Test public void utf8WritesOnlyToTheOwningRequestOnce() {
        String text = "画板😀\r\n".repeat(1000);
        var reply = new Reply();
        var save = DocumentExport.prepare("画板.txt", text, reply);
        assertFalse(save.start(new Reply(), () -> fail()));
        assertTrue(save.start(reply, () -> fail()));
        assertFalse(save.start(reply, () -> fail()));
        var data = new ByteArrayOutputStream();
        save.write(() -> data);
        assertArrayEquals(text.getBytes(UTF_8), data.toByteArray());
        assertArrayEquals(new Object[]{true}, reply.result);
        save.cancel();
    }

    @Test public void cancellationBeforeLaunchAndDuringWriteRejectsLateResults() {
        var reply = new Reply();
        var waiting = DocumentExport.prepare("a", "test", reply);
        waiting.cancel();
        assertFalse(waiting.start(reply, () -> fail()));
        var writing = DocumentExport.prepare("b", "b".repeat(20000), reply);
        int[] count = {0};
        assertTrue(writing.start(reply, () -> count[0]++));
        var output = new ByteArrayOutputStream() {
            @Override public void write(byte[] b, int off, int len) {
                super.write(b, off, len);
                writing.cancel();
            }
        };
        writing.write(() -> output);
        writing.cancel();
        assertEquals(1, count[0]);
        assertTrue(output.size() < 20000);
        assertNull(reply.result);
    }

    @Test public void providerFailureOnCloseIsNotSuccess() {
        var reply = new Reply();
        var save = DocumentExport.prepare("empty.txt", "", reply);
        assertTrue(save.start(reply, () -> fail()));
        save.write(() -> new ByteArrayOutputStream() {
            @Override public void close() throws IOException { throw new IOException("full"); }
        });
        assertArrayEquals(new Object[]{null, "unavailable"}, reply.result);
    }

    @Test public void pausedSaveIsDroppedAcrossDestroyAndRestore() {
        var old = new PageRequests<Object>();
        old.resumed();
        int code = old.begin(PageRequests.Kind.EXPORT, new Object(), null);
        old.paused();
        old.arrive(PageRequests.Kind.EXPORT, code, null, ignored -> fail());
        var snapshot = old.snapshot();
        old.clear();
        old.resumed();
        var recreated = new PageRequests<Object>();
        recreated.restore(snapshot.next(), snapshot.child(), snapshot.outcome());
        assertFalse(recreated.matches(PageRequests.Kind.EXPORT, code));
        assertNull(recreated.restored());
    }
}
