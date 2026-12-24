package com.nekolaska.ui;

import android.app.Application;
import android.content.SharedPreferences;
import com.nekolaska.host.LuaTaskHost;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Process-scoped services. Embedded images are owned by their live pages. */
final class LuaHost {
    private static LuaHost instance;
    private final Application app;

    static synchronized LuaHost of(Application app) {
        if (instance == null) instance = new LuaHost(app);
        return instance;
    }

    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32));
    private LuaProject packaged;
    private final RunSessions<LuaProject> runs;

    private LuaHost(Application app) {
        this.app = app;
        Handler main = new Handler(Looper.getMainLooper());
        runs = new RunSessions<>(expire -> {
            if (!main.postDelayed(expire, 5000)) expire.run();
        }, LuaProject::releaseResources);
        io.allowCoreThreadTimeOut(true);
    }

    /** The queue may already be compiling when the Activity leaves. Publish and
     * close race under this lock, never under the compiler or a UI callback. */
    final class Loading {
        private Future<?> task;
        private String held;
        private volatile boolean closed;

        // Rotation may happen after publication but before the posted startPage callback.
        synchronized String retainedImage() { return closed ? null : held; }

        private synchronized boolean publish(LuaProject project) {
            // No page has seen this image yet. A cancelled compilation must not
            // enter the recreation cache and evict an actual rotating page.
            if (closed) return false;
            runs.start(project.session, project);
            held = project.session;
            return true;
        }

        synchronized void close(boolean changingConfiguration) {
            if (closed) return;
            closed = true;
            if (task != null) task.cancel(false);
            if (task instanceof Runnable queued) io.remove(queued);
            if (held != null) runs.release(held, changingConfiguration);
        }
    }

    final Loading prepare(PageController.SnapshotSource snapshot, PageController.ResourceFactory factory,
                            String storageScope, String session,
                            Consumer<LuaProject> ready, Consumer<Throwable> failed) {
        Loading loading = new Loading();
        if (session != null) {
            // Already in memory. Pin immediately, before a queued build/storage
            // operation can run out the recreation grace period. ready posts to UI.
            try {
                // A recreated root can compile again after cache expiry. Children have no input grant.
                LuaProject project = snapshot == null ? runs.acquire(session) : runs.tryAcquire(session);
                if (project != null) {
                    loading.held = session;
                    ready.accept(project);
                    return loading;
                }
            } catch (Exception failure) {
                loading.close(false);
                failed.accept(failure);
                return loading;
            }
        }
        loading.task = io.submit(() -> {
            try {
                LuaProject project;
                if (snapshot != null) {
                    var image = snapshot.compile(() -> loading.closed);
                    if (loading.closed) return;
                    project = LuaProject.editor(app, image, storageScope, factory);
                    boolean published = false;
                    try {
                        published = loading.publish(project);
                        if (!published) return;
                    } finally {
                        if (!published) project.releaseResources();
                    }
                } else {
                    if (!(app instanceof LuaApplication)) throw new IOException("Missing embedded session");
                    if (packaged == null) packaged = LuaProject.packaged(app);
                    project = packaged;
                }
                if (!loading.closed) ready.accept(project);
            } catch (Exception e) {
                if (!loading.closed) failed.accept(e);
            }
        });
        return loading;
    }

    private Object[] store(LuaProject project, String op, Object[] args) throws IOException {
        boolean put = op.equals("store.put");
        if (args.length != (put ? 2 : 1) || !(args[0] instanceof String key)
                || key.isEmpty() || key.length() > 256) throw new IllegalArgumentException();
        if (put && !(args[1] instanceof Long || args[1] instanceof Boolean ||
                args[1] instanceof String text && text.length() <= 65536)) return new Object[]{null, "type"};
        SharedPreferences prefs;
        if (project != null && project.storage != null) {
            if (project.storage.preferences == null)
                return project.storage.transientRequest(op, key, put ? args[1] : null);
            String prefix = app instanceof LuaApplication ? "" : "nelua-embedded-";
            prefs = app.getSharedPreferences(prefix + project.storage.preferences, Application.MODE_PRIVATE);
        } else if (app instanceof LuaApplication standalone) prefs = standalone.storage();
        else throw new IllegalArgumentException("Missing embedded project");
        if (op.equals("store.get")) {
            Object value = prefs.getAll().get(key);
            if (value == null || value instanceof String || value instanceof Long
                    || value instanceof Integer || value instanceof Boolean) return new Object[]{value};
            return new Object[]{null, "type"};
        }
        SharedPreferences.Editor edit = prefs.edit();
        if (op.equals("store.remove")) edit.remove(key);
        else if (!put) return new Object[]{null, "unknown"};
        else if (args[1] instanceof Long n) edit.putLong(key, n);
        else if (args[1] instanceof Boolean flag) edit.putBoolean(key, flag);
        else edit.putString(key, (String)args[1]);
        if (!edit.commit()) throw new IOException("Preferences write failed");
        return new Object[]{true};
    }

    final Runnable register(LuaProject project, String op, Object[] args, LuaTaskHost.Reply reply) {
        try {
            Future<?> task = io.submit(() -> {
                Object[] result;
                try {
                    if (project != null && op.equals("asset.read")) {
                        if (args.length != 1 || !(args[0] instanceof String path)) throw new IllegalArgumentException();
                        result = new Object[]{project.text.asset(path)};
                    } else if (op.startsWith("store.")) result = store(project, op, args);
                    else if (app instanceof LuaApplication standalone) result = standalone.request(op, args);
                    else result = new Object[]{null, "unknown"};
                }
                catch (IllegalArgumentException e) { result = new Object[]{null, "arguments"}; }
                catch (IOException | RuntimeException e) { result = new Object[]{null, op.equals("asset.read") ? "asset" : "storage"}; }
                reply.success(result);
            });
            return () -> {
                // Only reads are interruptible. Never interrupt a preferences commit.
                task.cancel(project != null && op.equals("asset.read"));
                if (task instanceof Runnable queued) io.remove(queued);
            };
        } catch (RejectedExecutionException busy) {
            reply.success(null, "busy");
            return null;
        }
    }
}
