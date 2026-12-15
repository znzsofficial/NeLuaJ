package com.nekolaska.host;

import android.os.Handler;
import android.os.Looper;
import com.nekolaska.async.TaskScope;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Owned by one screen. Create, launch and close on main. No static Activity or engine. */
public final class ScreenTasks implements AutoCloseable {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LuaTaskHost host;
    private boolean closed;

    public ScreenTasks(int maxActive, int maxQueued, Consumer<Throwable> errors) {
        requireMain();
        host = new LuaTaskHost(maxActive, maxQueued, error -> post(() -> errors.accept(error)));
    }

    /** Registration and release run off main. Only the terminal callback runs on main. */
    public TaskScope.Handle launch(String name, String source, long timeoutMillis,
                                   LuaTaskHost.Requests requests, Consumer<TaskScope.Result<Object[]>> done) {
        requireMain();
        if (closed) throw new RejectedExecutionException("Screen closed");
        return host.launch(name, source, timeoutMillis, requests, result -> post(() -> done.accept(result)));
    }

    private synchronized void post(Runnable callback) {
        if (!closed) ui.post(() -> {
            if (!closed) callback.run();
        });
    }

    @Override public void close() { close(() -> {}); }

    /** Call from onDestroy. Cleanup notification is off main and must not touch the old view. */
    public void close(Runnable afterCleanup) {
        requireMain();
        synchronized (this) {
            if (closed) return;
            closed = true;
            ui.removeCallbacksAndMessages(null);
        }
        host.close(afterCleanup);
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
    }
}
