package com.nekolaska.probe;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;
import com.nekolaska.async.TaskScope;
import com.nekolaska.host.HostProbe;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.host.LuaPage;
import com.nekolaska.light.LightPageTasks;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.host.ScreenTasks;
import org.luajvm.core.LuaThread;
import org.luajvm.bind.TrustedJava;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Disposable test application. Only fixed loopback requests and packaged code. */
public final class ProbeActivity extends Activity {
    private static final String TAG = "NeLuaProbe";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScreenTasks tasks = new ScreenTasks(1, 1, this::failed);
    private final AtomicInteger released = new AtomicInteger();
    private final AtomicReference<LuaTaskHost.Reply> held = new AtomicReference<>();
    private TextView status;
    private boolean destroyed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        status = new TextView(this);
        status.setPadding(48, 96, 48, 48);
        status.setTextSize(18);
        status.setText("NeLua\n\nRunning VM and DEX checks…");
        setContentView(status);
        if (state != null && state.getBoolean("probe")) {
            status.setText("NeLua\n\nScreen recreated. Checking the new task scope…");
            startCheck(false);
            return;
        }
        boolean network = getIntent().getBooleanExtra("network", false);
        var memory = getSystemService(android.app.ActivityManager.class);
        Log.i(TAG, "RAM_PROFILE lowRam=" + memory.isLowRamDevice() + " heapMiB=" + memory.getMemoryClass());
        new Thread(() -> {
            try {
                if (LuaThread.coroutineThreadsIsVirtual()) throw new AssertionError("Missing platform SPI");
                GeneratedCases.run();
                BackendProbe.run();
                LightMetrics.run();
                checkAndroidApi();
                HostProbe.run();
                com.nekolaska.host.LightPageProbe.run();
                Log.i(TAG, "LIGHT_PAGE_OK");
                PageMetrics.run();
                checkAwaitTrace();
                if (network) NetworkPageProbe.run();
                PressureProbe.run();
                Log.i(TAG, "VM_DEX_AND_HOST_OK");
                main.post(() -> { if (!destroyed) startCheck(true); });
            } catch (Throwable failure) {
                main.post(() -> { if (!destroyed) failed(failure); });
            }
        }, "NeLua-checks").start();
    }

    private void checkAwaitTrace() throws Exception {
        var done = new CompletableFuture<TaskScope.Result<Object[]>>();
        var fetch = LightTask.compile("local function fetch()\n return await('fetch')\nend\nreturn fetch()", "fetch.lua");
        var tasks = new LightPageTasks(java.util.Collections.singletonMap("fetch", fetch), 5000);
        try (var host = new LuaPage(1, 0, done::completeExceptionally, g -> {}, (key, reply) -> {
            main.post(() -> reply.failure(new IllegalStateException("offline")));
            return null;
        }, () -> {}, tasks)) {
            host.launch("view.lua", """
                    local f=__nl_async(function()
                        local value=__nl_await(Task.request("light","fetch"))
                        return value
                    end)
                    local result=__nl_await(f())
                    return result
                    """, 5000, done::complete);
            var result = done.get(7, TimeUnit.SECONDS);
            String message = result.error == null ? "" : result.error.getMessage();
            if (!message.startsWith("fetch.lua:2: offline") || !message.contains("fetch.lua:4") || !message.contains("view.lua:2") ||
                    !message.contains("view.lua:5")) throw new AssertionError(message);
            Log.i(TAG, "AWAIT_TRACE_OK fetch.lua:2 fetch.lua:4 view.lua:2 view.lua:5");
        }
    }

    private void checkAndroidApi() throws Exception {
        var modules = new ModuleBundle(path -> { throw new AssertionError(path); });
        var runtime = new LuaRuntime(modules, getClassLoader());
        var done = new CompletableFuture<TaskScope.Result<Object[]>>();
        try (var page = runtime.newPage(1, 0, done::completeExceptionally, TrustedJava::install,
                (key, reply) -> { throw new IllegalArgumentException(key); })) {
            page.launch("api.lua", """
                    local Color = java.bind('android.graphics.Color')
                    local p = java.new('android.graphics.Point', '(int,int)', 3, 7)
                    java.call(p, 'offset(int,int)', 5, 4)
                    p.y = p.y + 2
                    return p.x, p.y, java.call(Color, 'parseColor(java.lang.String)', '#112233')
                    """, 5000, done::complete);
            var result = done.get(7, TimeUnit.SECONDS);
            if (result.error != null) throw new IllegalStateException(result.error);
            if (!Arrays.equals(result.value, new Object[]{8L, 13L, (long)0xff112233}))
                throw new AssertionError(Arrays.toString(result.value));
            Log.i(TAG, "JAVA_ANDROID_OK");
        }
    }

    private void startCheck(boolean first) {
        tasks.launch("values.lua", "local a=await('now') return a+await('later'),nil,false,nil",
                5000, (key, reply) -> {
                    if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("UI registration");
                    if ("now".equals(key)) {
                        reply.success(40);
                        return released::incrementAndGet;
                    }
                    Runnable send = () -> reply.success(2);
                    main.postDelayed(send, 20);
                    return () -> {
                        main.removeCallbacks(send);
                        released.incrementAndGet();
                    };
                }, result -> {
                    if (Looper.myLooper() != Looper.getMainLooper() || released.get() != 2 ||
                            result.status != TaskScope.Status.SUCCESS ||
                            !Arrays.equals(result.value, new Object[]{42L, null, false, null})) {
                        failed(new AssertionError("Incorrect screen delivery " + result.error));
                        return;
                    }
                    if (first) testDestroy();
                    else {
                        status.setText("NeLua\n\nVM and DEX agree on six cases.\nNew screen received 42, nil, false, nil.");
                        Log.i(TAG, "NEW_SCREEN_OK");
                    }
                });
    }

    private void testDestroy() {
        tasks.launch("held.lua", "return await('held')", 0, (key, reply) -> {
            held.set(reply);
            main.post(() -> { if (!destroyed) recreate(); });
            return released::incrementAndGet;
        }, ignored -> failed(new AssertionError("Late delivery")));
        tasks.launch("queued.lua", "return await('never')", 0, (key, reply) -> {
            Log.e(TAG, "FAIL queued registration escaped");
            return null;
        }, ignored -> failed(new AssertionError("Queued delivery")));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("probe", held.get() != null);
    }

    @Override protected void onDestroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        var late = held.getAndSet(null);
        var counter = released;
        tasks.close(() -> {
            if (late == null) return;
            late.success("stale");
            if (counter.get() == 3) Log.i(TAG, "OLD_SCREEN_RELEASED");
            else Log.e(TAG, "FAIL old screen cleanup " + counter.get());
        });
        super.onDestroy();
    }

    private void failed(Throwable error) {
        Log.e(TAG, "FAIL", error);
        status.setText("NeLua\n\n" + error);
    }
}
