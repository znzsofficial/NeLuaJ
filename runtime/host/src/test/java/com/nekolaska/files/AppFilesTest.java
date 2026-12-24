package com.nekolaska.files;

import com.nekolaska.host.LuaTaskHost;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;

public class AppFilesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private AppFiles files;
    private Path root;

    @Before public void open() {
        root = temp.getRoot().toPath().resolve("draft");
        files = new AppFiles(root.toFile());
    }

    @After public void close() { files.close(); }

    private static class Reply implements LuaTaskHost.Reply {
        final LinkedBlockingQueue<Object[]> values = new LinkedBlockingQueue<>();
        @Override public void success(Object... args) { values.add(args); }
        @Override public void failure(Throwable error) { values.add(new Object[]{error}); }
        Object[] result() throws InterruptedException {
            var result = values.poll(5, TimeUnit.SECONDS);
            assertNotNull("Request did not finish", result);
            return result;
        }
    }

    private Object[] call(String name, Object... args) throws Exception {
        var reply = new Reply();
        files.register("appfile." + name, args, reply);
        return reply.result();
    }

    private static void success(Object value, Object[] result) { assertArrayEquals(new Object[]{value}, result); }
    private static void rejected(String reason, Object[] result) { assertArrayEquals(new Object[]{null, reason}, result); }

    @Test public void textBinaryAndSingleSortedListing() throws Exception {
        success(new String[0], call("list", ""));
        success(false, call("exists", "folder/title"));
        rejected("missing", call("read", "folder/title"));
        success(true, call("write", "folder/title", "标题😀"));
        success(true, call("exists", "folder"));
        success("标题😀", call("read", "folder/title"));
        success(true, call("write", "folder/title", ""));
        success("", call("read", "folder/title"));
        byte[] raw = {0, 1, (byte)0xff};
        success(true, call("writeBytes", "folder/data", raw));
        success(raw, call("readBytes", "folder/data"));
        rejected("encoding", call("read", "folder/data"));
        success(new String[]{"data", "title"}, call("list", "folder"));
        rejected("directory", call("delete", "folder"));
        success(true, call("delete", "folder/data"));
        rejected("missing", call("delete", "folder/data"));
    }

    @Test public void invalidPathsAndOversizedWritesLeaveOldContentIntact() throws Exception {
        for (String path : List.of("", ".", "..", "../x", "a/../x", "a//b", "a/", "/root", "C:/x",
                "c:rel", "a\\b", "a\0b", "a/./b", "t/".repeat(16) + "f", ".nelua-stage-1.tmp"))
            rejected("path", call("write", path, "ignored"));
        rejected("arguments", call("writeBytes", "ok", "wrong type"));
        rejected("arguments", call("read", "ok", 2));
        success(true, call("write", "ok", "previous"));
        rejected("encoding", call("write", "ok", "\ud800"));
        rejected("limit", call("write", "ok", "字".repeat(350000)));
        rejected("limit", call("writeBytes", "ok", new byte[(1 << 20) + 1]));
        success("previous", call("read", "ok"));
        success(new String[]{"ok"}, call("list", ""));
    }

    @Test public void nestedAndFinalLinksCannotEscape() throws Exception {
        Path outside = temp.newFolder("outside").toPath();
        Path target = Files.writeString(outside.resolve("secret"), "private");
        Files.createDirectory(root);
        Path nested = root.resolve("nested"), file = root.resolve("file");
        try {
            try {
                Files.createSymbolicLink(nested, outside);
                Files.createSymbolicLink(file, target);
            } catch (IOException | UnsupportedOperationException | SecurityException denied) {
                assumeNoException(denied);
            }
            for (String name : List.of("nested/secret", "file")) {
                rejected("path", call("read", name));
                rejected("path", call("write", name, "changed"));
                rejected("path", call("delete", name));
            }
            assertEquals("private", Files.readString(target));
        } finally {
            Files.deleteIfExists(nested);
            Files.deleteIfExists(file);
        }
    }

    @Test public void concurrentPagesShareQuotaAndReplacingDoesNotDoubleCharge() throws Exception {
        Files.createDirectory(root);
        for (int i=0; i<15; i++) {
            try (var file = new RandomAccessFile(root.resolve("block" + i).toFile(), "rw")) {
                file.setLength(1 << 20);
            }
        }
        var first = new Reply();
        var second = new Reply();
        try (var other = new AppFiles(root.toFile())) {
            files.register("appfile.writeBytes", new Object[]{"first", new byte[1 << 20]}, first);
            other.register("appfile.write", new Object[]{"second", "!"}, second);
            success(true, first.result());
            rejected("limit", second.result());
        }
        success(true, call("write", "first", "small"));
        success(true, call("write", "second", "!"));
    }

    @Test public void cancellationAndPageCloseDropWorkWithoutBlockingOtherPages() throws Exception {
        success(true, call("write", "file", "old"));
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var running = new Reply() {
            @Override public boolean isActive() {
                entered.countDown();
                try { return resume.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            }
        };
        var queued = new Reply();
        var persisted = new Reply();
        byte[] bytes = {42};
        try (var page = new AppFiles(root.toFile())) {
            try {
                Runnable cancel = page.register("appfile.write", new Object[]{"file", "cancelled"}, running);
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                page.register("appfile.delete", new Object[]{"file"}, queued);
                files.register("appfile.writeBytes", new Object[]{"copy", bytes}, persisted);
                bytes[0] = 1;
                cancel.run();
                page.close();
            } finally { resume.countDown(); }
            success(true, persisted.result());
            success(new byte[]{42}, call("readBytes", "copy"));
            success("old", call("read", "file"));
            assertTrue(running.values.isEmpty());
            assertTrue(queued.values.isEmpty());
        }
    }
}
