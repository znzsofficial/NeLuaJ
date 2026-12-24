package com.nekolaska.probe;

import android.os.SystemClock;
import android.util.Log;
import com.nekolaska.compiler.MixedPack;
import com.nekolaska.language.ApplicationModules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** One full source-budget pass, cheap preflight failures and a tiny recovery build.
 * Padding is Lua commentary, so this measures source volume, not maximum IR density. */
public final class LargeProjectProbe {
    private static final int CLASS_MODULES = 16;
    private static final int CLASS_SOURCE = 512 * 1024;

    private LargeProjectProbe() {}

    public static void run() throws Exception {
        run(() -> false);
    }

    public static void run(BooleanSupplier stopped) throws Exception {
        String stats = exerciseLimits(stopped);
        // The large snapshot and result are now out of scope. No forced GC or second large build.
        var small = new LinkedHashMap<String, byte[]>();
        small.put("main.lua", "return require('answer')".getBytes(StandardCharsets.UTF_8));
        small.put("answer.lua", "return 42".getBytes(StandardCharsets.UTF_8));
        var retry = MixedPack.compile(small, Collections.singletonList("answer.lua"), stopped);
        checkOutput(retry, small.size(), 1);
        Log.i("NeLuaProbe", "LARGE_PROJECT_OK " + stats + " rejected=4 recovery=true");
    }

    private static byte[] padded(String source, int bytes) {
        byte[] code = (source + "\n--").getBytes(StandardCharsets.UTF_8);
        if (code.length > bytes) throw new AssertionError("Fixture exceeds module budget");
        byte[] result = Arrays.copyOf(code, bytes);
        Arrays.fill(result, code.length, result.length, (byte) 'x');
        return result;
    }

    private static long usedHeap() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static String exerciseLimits(BooleanSupplier stopped) throws Exception {
        var sources = new LinkedHashMap<String, byte[]>();
        var paths = new ArrayList<String>();
        for (int i = 0; i < CLASS_MODULES; i++) {
            String path = "calc/c" + i + ".lua";
            paths.add(path);
            sources.put(path, padded("local n=" + i + "\nreturn function(x) return x+n end",
                    CLASS_SOURCE / CLASS_MODULES));
        }
        int vm = ApplicationModules.MAX_MODULES - CLASS_MODULES;
        int remaining = ApplicationModules.MAX_BYTES - CLASS_SOURCE;
        var main = new StringBuilder("local n=0\n");
        for (int i = 0; i < vm - 1; i++) {
            int size = remaining / (vm - i);
            remaining -= size;
            String name = "part" + i;
            String text = "local add=require('calc.c" + (i % CLASS_MODULES) + "')\nreturn add(" + i + ")";
            sources.put(name + ".lua", padded(text, size));
            main.append("n=n+require('").append(name).append("')\n");
        }
        sources.put("main.lua", padded(main.append("return n").toString(), remaining));

        // The existing cancellation hook also runs on D8 workers. Do not add a sampling thread.
        long before = usedHeap();
        long pss = android.os.Debug.getPss();
        var high = new AtomicLong(before);
        long start = SystemClock.elapsedRealtime();
        var result = MixedPack.compile(sources, paths, () -> {
            high.accumulateAndGet(usedHeap(), Math::max);
            return stopped.getAsBoolean();
        });
        long millis = SystemClock.elapsedRealtime() - start;
        long after = usedHeap();
        Log.i("NeLuaProbe", "PROJECT_PSS_KIB before=" + pss + " compiled=" + android.os.Debug.getPss());
        checkOutput(result, sources.size(), paths.size());

        // Cross exactly one bound per case. A comment can grow or shrink by one byte.
        var extra = new ArrayList<>(paths);
        extra.add("part0.lua");
        byte[] first = sources.put("part0.lua", new byte[0]);
        reject(sources, extra, stopped, "16");
        sources.put("part0.lua", first);
        sources.put("extra.lua", new byte[0]);
        reject(sources, paths, stopped, "Too many modules");
        sources.remove("extra.lua");
        sources.put("main.lua", padded(main.toString(), remaining + 1));
        reject(sources, paths, stopped, "oversized source");
        sources.put("main.lua", padded(main.toString(), remaining - 1));
        sources.put(paths.get(0), padded("return function(x) return x end", CLASS_SOURCE / CLASS_MODULES + 1));
        reject(sources, paths, stopped, "512 KiB");

        return "modules=" + sources.size() + " jvm=" + paths.size() + " sourceBytes=" + ApplicationModules.MAX_BYTES
                + " jvmSourceBytes=" + CLASS_SOURCE + " dexBytes=" + result.dex().length + " compileMs=" + millis
                + " heapBeforeBytes=" + before + " heapAfterBytes=" + after
                + " sampledHeapMaxBytes=" + Math.max(after, high.get());
    }

    private static void reject(Map<String, byte[]> sources, List<String> paths,
                               BooleanSupplier stopped, String reason) throws Exception {
        try {
            MixedPack.compile(sources, paths, stopped);
            throw new AssertionError("Accepted over-limit input: " + reason);
        } catch (IllegalArgumentException | IOException failure) {
            if (failure.getMessage() == null || !failure.getMessage().contains(reason)) throw failure;
        }
    }

    private static void checkOutput(MixedPack.Result result, int modules, int classes) {
        var assets = result.assets();
        String index = new String(assets.get("assets/modules.list"), StandardCharsets.US_ASCII);
        String[] rows = index.split("\n");
        int compiled = 0;
        for (String row : rows) {
            int tab = row.indexOf('\t');
            String path = tab < 0 ? row : row.substring(0, tab);
            if (tab >= 0) compiled++;
            if (assets.containsKey("assets/" + path + "c") != (tab < 0)) throw new AssertionError(row);
        }
        if (rows.length != modules || compiled != classes || result.dex().length == 0)
            throw new AssertionError("Unexpected mixed project output");
    }
}
