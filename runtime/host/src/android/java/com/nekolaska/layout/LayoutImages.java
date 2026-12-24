package com.nekolaska.layout;

import android.graphics.Bitmap;
import com.nekolaska.config.ProjectBitmap;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import java.io.IOException;
import java.util.concurrent.*;

/** One immutable render. Bind and close on the main thread; decode one image at a time. */
public final class LayoutImages implements AutoCloseable {
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ImageBindings<ImageView, Bitmap> targets = new ImageBindings<>();
    private ImageAsset.Source source;
    private Cache cache;
    private FutureTask<Void> job;
    private volatile boolean closed;

    public void bind(ImageView view, String path) {
        if (closed) return;
        display(view, targets.bind(view, path, view instanceof PhotoView));
        schedule();
    }

    void bindTheme(java.util.Map<ImageView,String> changes) {
        if (closed || changes.isEmpty()) return;
        targets.bindTheme(changes, view -> view instanceof PhotoView, LayoutImages::display);
        schedule();
    }

    private static void display(ImageView view, Bitmap cached) {
        if (cached != null) view.setImageBitmap(cached);
        else view.setImageResource(android.R.drawable.ic_menu_gallery);
    }

    public void start(ImageAsset.Source source) {
        start(source, null);
    }

    /** Main-thread only. Owned by one immutable LuaProject, never by the application singleton. */
    public static final class Cache {
        private final java.util.LinkedHashMap<String,Bitmap> values = new java.util.LinkedHashMap<>(16, .75f, true);
        private int bytes;

        private void put(String key, Bitmap bitmap) {
            var previous = values.put(key, bitmap);
            if (previous != null) bytes -= previous.getAllocationByteCount();
            bytes += bitmap.getAllocationByteCount();
            var iterator = values.values().iterator();
            while (bytes > 4 * 1024 * 1024 || values.size() > 32) {
                bytes -= iterator.next().getAllocationByteCount();
                iterator.remove();
            }
        }
    }

    public void start(ImageAsset.Source source, Cache cache) {
        if (source == null || closed || this.source != null) return;
        this.cache = cache;
        this.source = source;
        schedule();
    }

    // At most one decode plus its delivery per layout. Rapid rebinds only change the next selection.
    private void schedule() {
        ImageAsset.Source input = source;
        if (closed || input == null || job != null) return;
        var entry = targets.next();
        if (entry == null) return;
        String key = cache != null && ImageAsset.valid(entry.path) ? entry.pixels + ":" + entry.path : null;
        Bitmap hit = key == null ? null : cache.values.get(key);
        if (hit != null && !hit.isRecycled()) {
            deliver(entry, hit);
            schedule();
            return;
        }
        try {
            job = new FutureTask<>(() -> {
                Bitmap bitmap = decode(input, entry.path, entry.pixels);
                if (!closed) main.post(() -> {
                    if (closed) return;
                    job = null;
                    if (key != null && bitmap != null && !entry.views.isEmpty()) cache.put(key, bitmap);
                    deliver(entry, bitmap);
                    schedule();
                });
            }, null);
            IO.execute(job);
        } catch (RejectedExecutionException busy) {
            job = null;
            for (var pending = targets.next(); pending != null; pending = targets.next())
                deliver(pending, null);
        }
    }

    private static void deliver(ImageBindings.Entry<ImageView, Bitmap> entry, Bitmap bitmap) {
        entry.pending = false;
        entry.bitmap = bitmap;
        for (ImageView view : entry.views) {
            if (bitmap == null) view.setImageResource(android.R.drawable.ic_dialog_alert);
            else view.setImageBitmap(bitmap);
        }
    }

    private static Bitmap decode(ImageAsset.Source source, String path, int pixels) {
        try {
            return ProjectBitmap.decode(source.read(path), pixels).bitmap;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    @Override public void close() {
        closed = true;
        if (job != null) {
            job.cancel(true);
            IO.remove(job);
        }
        main.removeCallbacksAndMessages(null);
        source = null;
        cache = null;
        targets.clear();
    }
}
