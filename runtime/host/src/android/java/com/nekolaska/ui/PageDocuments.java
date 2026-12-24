package com.nekolaska.ui;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.CancellationSignal;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.layout.ImageAsset;
import java.io.*;
import java.nio.charset.CharacterCodingException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Never share a provider read queue with project loading or preferences. */
final class PageDocuments implements AutoCloseable {
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8));
    static { IO.allowCoreThreadTimeOut(true); }
    // A provider can block on flush or cancellation. Do not block the UI on destroy
    // or enqueue cleanup behind the very writes it is meant to interrupt.
    private static final ThreadPoolExecutor ABORT = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.DiscardPolicy());
    private final ContentResolver resolver;
    final DocumentAccess access = new DocumentAccess();
    private DocumentExport export;
    private boolean closed;

    PageDocuments(ContentResolver resolver) { this.resolver = resolver; }

    private final class Read {
        final CancellationSignal signal = new CancellationSignal();
        final AtomicReference<InputStream> open = new AtomicReference<>();

        void cancel() {
            try { signal.cancel(); } catch (RuntimeException ignored) {}
            InputStream input = open.getAndSet(null);
            if (input != null) try { input.close(); } catch (IOException | RuntimeException ignored) {}
        }

        <T> T load(long id, Reader<T> reader) throws IOException {
            var grant = access.begin(id, this::cancel);
            boolean current;
            T result;
            try {
                result = reader.read(start(grant.uri));
            } finally {
                open.set(null);
                current = grant.finish();
            }
            if (!current || signal.isCanceled()) throw new SecurityException("Document no longer selected");
            return result;
        }

        private InputStream start(String value) throws IOException {
            signal.throwIfCanceled();
            var fd = resolver.openAssetFileDescriptor(Uri.parse(value), "r", signal);
            if (fd == null) throw new FileNotFoundException();
            try {
                InputStream input = fd.createInputStream();
                open.set(input);
                signal.throwIfCanceled();
                return input;
            } catch (IOException | RuntimeException e) {
                fd.close();
                throw e;
            }
        }
    }

    private interface Reader<T> { T read(InputStream input) throws IOException; }

    byte[] image(long id) throws IOException {
        return new Read().load(id, input -> ProjectText.readLimited(input, ImageAsset.MAX_BYTES));
    }

    Runnable text(String uri, LuaTaskHost.Reply reply) {
        long id = access.id(uri);
        if (id == 0) {
            reply.success(null, "unselected");
            return null;
        }
        Read read = new Read();
        try {
            Future<?> task = IO.submit(() -> {
                try {
                    String text = read.load(id, DocumentAccess::text);
                    reply.success(text);
                }
                catch (CharacterCodingException invalid) { reply.success(null, "encoding"); }
                catch (SecurityException denied) { reply.success(null, "denied"); }
                catch (IOException | RuntimeException error) { reply.success(null, "unavailable"); }
            });
            return () -> {
                task.cancel(true);
                if (task instanceof Runnable runnable) IO.remove(runnable);
                read.cancel();
            };
        } catch (RejectedExecutionException busy) {
            reply.success(null, "busy");
            return null;
        }
    }

    synchronized boolean reserve(DocumentExport request) {
        if (closed || export != null) return false;
        export = request;
        return true;
    }

    void release(DocumentExport request) {
        synchronized (this) { if (export == request) export = null; }
        request.cancel();
    }

    void write(String uri, LuaTaskHost.Reply reply) {
        DocumentExport request;
        synchronized (this) { request = export; }
        if (request == null) return;
        var signal = new CancellationSignal();
        var stream = new AtomicReference<OutputStream>();
        var task = new FutureTask<Void>(() -> {
            try {
                request.write(() -> {
                    signal.throwIfCanceled();
                    var fd = resolver.openAssetFileDescriptor(Uri.parse(uri), "wt", signal);
                    if (fd == null) throw new FileNotFoundException();
                    try {
                        var output = fd.createOutputStream();
                        stream.set(output);
                        return output;
                    } catch (IOException | RuntimeException failure) {
                        fd.close();
                        throw failure;
                    }
                });
            } finally { stream.set(null); }
        }, null);
        if (!request.start(reply, () -> {
            task.cancel(true);
            IO.remove(task);
            ABORT.execute(() -> {
                try { signal.cancel(); } catch (RuntimeException ignored) {}
                OutputStream out = stream.getAndSet(null);
                if (out != null) try { out.close(); } catch (IOException | RuntimeException ignored) {}
            });
        })) return;
        try { IO.execute(task); }
        catch (RejectedExecutionException busy) { reply.success(null, "busy"); }
    }

    @Override public void close() {
        DocumentExport pending;
        synchronized (this) {
            closed = true;
            pending = export;
            export = null;
        }
        if (pending != null) pending.cancel();
        access.close();
    }
}
