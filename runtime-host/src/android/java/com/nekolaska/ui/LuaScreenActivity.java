package com.nekolaska.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;
import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaPage;
import java.util.HashMap;
import java.util.concurrent.Callable;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.http.HttpRequests;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.TrustedJava;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/** One Lua state per Activity. Only host-defined routes and scalar payloads cross screens. */
public class LuaScreenActivity extends Activity implements LuaTaskHost.Operations {
    private static final String VALUE = "com.nekolaska.ui.value";
    private static final int CHILD = 1031;
    private LuaUi ui;
    private LuaHost app;
    private LuaProject project;
    private int depth;
    private Future<?> loading;
    private LuaPage page;
    private LuaTaskHost workers;
    private HttpRequests http;
    private Map<String, Class<? extends LuaScreenActivity>> targets;
    private LuaTaskHost.Reply pending;
    private Object restored;
    private Object input;

    protected Callable<Map<String,byte[]>> snapshot() { return null; }
    protected String module() { return "main"; }
    protected boolean trustedJava() { return false; }
    protected Map<String,String> endpoints() { return Collections.emptyMap(); }
    protected Map<String,Class<? extends LuaScreenActivity>> routes() { return Collections.emptyMap(); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        app = LuaHost.of(getApplication());
        ui = new LuaUi(this, this::error);
        targets = routes();
        if (this instanceof ProjectPageActivity) depth = getIntent().getIntExtra("depth", 0);
        // Never unpack extras supplied to the exported launcher.
        if (getCallingActivity() != null && getPackageName().equals(getCallingActivity().getPackageName()))
            input = payload(getIntent());
    }

    @Override protected void onResume() {
        super.onResume();
        if (loading != null || isFinishing()) return;
        String entry = module();
        String session = this instanceof ProjectPageActivity ? getIntent().getStringExtra("session") : null;
        try {
            loading = app.prepare(snapshot(), session, loaded -> ui.post(() -> {
                project = loaded;
                Map<String,String> urls = new HashMap<>(loaded.endpoints);
                urls.putAll(endpoints());
                http = new HttpRequests(urls);
                // A screen owns one independent CPU lane. Its executors start on
                // demand. Do not capture this Activity in worker callbacks.
                workers = loaded.runtime.newWorkers(1, 8,
                        failure -> Log.e("NeLuaScreen", "Worker cleanup failed", failure));
                boolean javaEnabled = trustedJava() || loaded.trustedJava;
                page = loaded.runtime.newPage(3, 8, this::error, g -> {
                    g.set("ui", Coercion.toLua(g, ui));
                    if (javaEnabled) TrustedJava.install(g);
                }, this);
                page.startModule(entry, 10000, result -> {
                    if (result.status != TaskScope.Status.SUCCESS)
                        error(result.error != null ? result.error : new IllegalStateException(result.status.name()));
                    else ui.post(() -> onReady(result.value));
                });
            }), this::error);
        } catch (RejectedExecutionException busy) { error(busy); }
    }

    @Override public final Runnable register(String key, Object[] args, LuaTaskHost.Reply reply) {
        switch (key) {
            case "worker":
                return workers.registerWorker(args, reply);
            case "http.get":
                if (args.length == 1 && args[0] instanceof String name) return http.register(name, reply);
                break;
            case "http.cancel":
                if (args.length == 1 && args[0] instanceof String name) {
                    reply.success(http.cancel(name));
                    return null;
                }
                break;
            case "page.input":
                if (args.length != 0) break;
                reply.success(input);
                return null;
            case "page.restored":
                if (args.length != 0) break;
                ui.post(() -> { Object value = restored; restored = null; reply.success(value); });
                return null;
            case "page.open":
                if (args.length < 1 || args.length > 2 || !(args[0] instanceof String route)) break;
                Object value = args.length == 2 ? args[1] : null;
                if (!valid(value)) break;
                ui.post(() -> open(route, value, reply));
                return () -> ui.post(() -> { if (pending == reply) pending = null; });
            case "page.finish":
                if (args.length != 1 || !valid(args[0])) break;
                ui.post(() -> {
                    if (isFinishing()) return;
                    setResult(RESULT_OK, put(new Intent(), args[0]));
                    reply.success(true);
                    finish();
                });
                return null;
            default:
                return app.register(project, key, args, reply);
        }
        reply.success(null, "arguments");
        return null;
    }

    private static boolean valid(Object value) {
        return value == null || value instanceof Long || value instanceof Boolean || value instanceof Double
                || (value instanceof String text && text.length() <= 8192);
    }

    private static Intent put(Intent intent, Object value) {
        if (value instanceof Long n) intent.putExtra(VALUE, n.longValue());
        else if (value instanceof Double d) intent.putExtra(VALUE, d.doubleValue());
        else if (value instanceof Boolean flag) intent.putExtra(VALUE, flag.booleanValue());
        else if (value instanceof String text) intent.putExtra(VALUE, text);
        return intent;
    }

    private static Object payload(Intent intent) {
        if (intent == null || !intent.hasExtra(VALUE)) return null;
        Object value = intent.getExtras().get(VALUE);
        return valid(value) ? value : null;
    }

    private void open(String route, Object value, LuaTaskHost.Reply reply) {
        Class<? extends LuaScreenActivity> target = targets.get(route);
        String child = project.pages.get(route);
        if (target == null && child != null) target = ProjectPageActivity.class;
        if (target == null || pending != null || isFinishing() || depth >= 16) {
            reply.success(null, target == null ? "unknown" : "busy");
            return;
        }
        pending = reply;
        Intent intent = put(new Intent(this, target), value);
        if (target == ProjectPageActivity.class) {
            intent.putExtra("module", child);
            intent.putExtra("session", project.session);
            intent.putExtra("depth", depth + 1);
        }
        try { startActivityForResult(intent, CHILD); }
        catch (RuntimeException e) {
            pending = null;
            reply.success(null, "unavailable");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CHILD) return;
        Object value = result == RESULT_OK ? payload(data) : null;
        LuaTaskHost.Reply waiting = pending;
        pending = null;
        if (result == ProjectPageActivity.FAILED) {
            if (waiting != null) waiting.success(null, "failed");
            error(new IllegalStateException(data == null ? "Page failed" : data.getStringExtra("error")));
        } else if (waiting == null) restored = value;
        else if (result == RESULT_OK) waiting.success(value);
        else waiting.success(null, "cancelled");
    }

    /** An entry returning scalars without a mounted view is useful for IDE smoke tests. */
    protected void onReady(Object[] values) {
        android.view.ViewGroup content = findViewById(android.R.id.content);
        if (content.getChildCount() != 0) return;
        android.widget.TextView output = new android.widget.TextView(this);
        output.setTextSize(18);
        output.setPadding(40, 80, 40, 40);
        output.setText(values == null || values.length == 0 ? "NeLua" : java.util.Arrays.toString(values));
        setContentView(output);
    }

    protected void error(Throwable problem) {
        Log.e("NeLuaScreen", "Page failed", problem);
        ui.post(() -> Toast.makeText(this, "操作失败，请重试", Toast.LENGTH_SHORT).show());
    }

    @Override protected void onDestroy() {
        pending = null;
        ui.close();
        if (loading != null) loading.cancel(false);
        if (page != null) page.close(() -> Log.i("NeLuaScreen", "Page released"));
        if (workers != null) workers.close();
        if (http != null) http.close();
        super.onDestroy();
    }
}
