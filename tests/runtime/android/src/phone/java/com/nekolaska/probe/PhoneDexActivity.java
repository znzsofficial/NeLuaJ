package com.nekolaska.probe;

import android.app.Activity;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import dalvik.system.InMemoryDexClassLoader;
import org.luajvm.vm.LuaPlatform;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import com.nekolaska.compiler.MixedPack;
import com.nekolaska.compiler.DexCancellation;
import org.luajvm.core.LuaError;
import com.nekolaska.modules.ModuleBundle;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Isolated phone variant only. No external input or persistent executable files. */
public final class PhoneDexActivity extends Activity {
    private final AtomicBoolean stopped = new AtomicBoolean();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(() -> {
            try {
                verify();
                LargeProjectProbe.run(stopped::get);
            } catch (Throwable error) {
                Log.e("NeLuaProbe", "PHONE_D8_FAIL", error);
            } finally {
                runOnUiThread(this::finish);
            }
        }, "NeLua-phone-D8").start();
    }

    @Override protected void onDestroy() {
        stopped.set(true);
        super.onDestroy();
    }

    private void verify() throws Exception {
        var sources = new LinkedHashMap<String, byte[]>();
        sources.put("counter.lua", ("local n=37\nreturn function(step)\n n=n+step\n return n end")
                .getBytes(StandardCharsets.UTF_8));
        sources.put("step.lua", "return 3".getBytes(StandardCharsets.UTF_8));
        sources.put("main.lua", ("local f=require('counter') local a=f(2) " +
                "return a*100+f(require('step'))").getBytes(StandardCharsets.UTF_8));
        var paths = Arrays.asList("counter.lua", "step.lua");
        // A cancelled D8 command must not poison the next compile.
        DexCancellation.verify();
        long start = SystemClock.elapsedRealtime();
        var result = MixedPack.compile(sources, paths, stopped::get);
        long millis = SystemClock.elapsedRealtime() - start;
        byte[] dex = result.dex();
        var loader = new InMemoryDexClassLoader(ByteBuffer.wrap(dex), getClassLoader());
        var bundle = ModuleBundle.packaged(path ->
                new ByteArrayInputStream(result.assets().get("assets/" + path)), loader);
        if (result.assets().containsKey("assets/counter.luac") || result.assets().containsKey("assets/step.luac"))
            throw new AssertionError("Unexpected VM fallback");
        var globals = LuaPlatform.bareGlobals();
        try {
            globals.runGuarded(() -> bundle.install(globals));
            if (globals.execute("return require 'main'").arg1().tolong() != 3942)
                throw new AssertionError("Mixed module result");
            try {
                globals.execute("local f=require('counter') return f(nil)");
                throw new AssertionError("Expected arithmetic error");
            } catch (LuaError failure) {
                if (!failure.getMessage().startsWith("counter.lua:3:")) throw failure;
                Log.i("NeLuaProbe", "D8_SOURCE_OK counter.lua:3");
            }
        } finally {
            globals.close();
        }
        try {
            MixedPack.compile(sources, paths, () -> true);
            throw new AssertionError("Ignored cancellation");
        } catch (CancellationException expected) {
            Log.i("NeLuaProbe", "PHONE_D8_OK closure=39,42 preCancelled=true modules=2 vm=1 dexBytes="
                    + dex.length + " compileMs=" + millis);
        }
    }
}
