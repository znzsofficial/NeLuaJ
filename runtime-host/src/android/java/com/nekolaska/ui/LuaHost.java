package com.nekolaska.ui;

import android.app.Application;
import android.content.SharedPreferences;
import com.nekolaska.host.LuaTaskHost;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Process-scoped application services. The IDE retains its own Application class.
 * Only the application context and weak session handles survive the last Activity. */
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
    // Only the IO queue touches this registry. Live pages own the strong references.
    private final Map<String, WeakReference<LuaProject>> runs = new HashMap<>();

    private LuaHost(Application app) {
        this.app = app;
        io.allowCoreThreadTimeOut(true);
    }

    final Future<?> prepare(Callable<Map<String,byte[]>> snapshot, String session,
                            Consumer<LuaProject> ready, Consumer<Throwable> failed) {
        return io.submit(() -> {
            try {
                LuaProject project;
                if (snapshot != null) {
                    runs.values().removeIf(ref -> ref.get() == null);
                    project = LuaProject.editor(app, snapshot.call());
                    runs.put(project.session, new WeakReference<>(project));
                } else if (session != null) {
                    WeakReference<LuaProject> ref = runs.get(session);
                    project = ref == null ? null : ref.get();
                    if (project == null) throw new IOException("Runner session expired");
                } else {
                    if (!(app instanceof LuaApplication)) throw new IOException("Missing embedded session");
                    if (packaged == null) packaged = LuaProject.packaged(app);
                    project = packaged;
                }
                ready.accept(project);
            } catch (Exception e) { failed.accept(e); }
        });
    }

    private Object[] store(LuaProject project, String op, Object[] args) throws IOException {
        boolean put = op.equals("store.put");
        if (args.length != (put ? 2 : 1) || !(args[0] instanceof String key)
                || key.isEmpty() || key.length() > 256) throw new IllegalArgumentException();
        SharedPreferences prefs;
        if (project != null && project.preferences != null) {
            String prefix = app instanceof LuaApplication ? "" : "nelua-embedded-";
            prefs = app.getSharedPreferences(prefix + project.preferences, Application.MODE_PRIVATE);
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
        else if (args[1] instanceof String text && text.length() <= 65536) edit.putString(key, text);
        else return new Object[]{null, "type"};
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
