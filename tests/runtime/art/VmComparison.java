package com.nekolaska.probe;

import com.nekolaska.compiler.PhoneBuild;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.StringJoiner;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One scene per process. Paired mode compares two bytecode images on one runtime. */
public final class VmComparison {
    private static final int WARM = 12, SAMPLES = 21;
    private static final String LOOP = "return function(n) local s=0 for i=1,n do s=s+";
    private static final String END = " end return s end";

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        String scene = args[1];
        if (scene.equals("rebuild")) {
            rebuild(root);
            return;
        }
        String source;
        LuaValue arg = LuaValue.valueOf(500);
        LuaValue expected = LuaValue.valueOf(125250);
        int calls = 128;
        switch (scene) {
            case "counter" -> {
                source = LOOP + "1" + END;
                expected = LuaValue.valueOf(500);
            }
            case "sum" -> source = LOOP + "i" + END;
            case "branch" -> {
                source = "return function(n) local s=0 for i=1,n do " +
                        "if i < 251 then s=s+i else s=s+1 end end return s end";
                expected = LuaValue.valueOf(31625);
            }
            case "call" -> {
                source = "local function inc(x) return x+1 end " + LOOP + "inc(i)" + END;
                expected = LuaValue.valueOf(125750);
                calls = 24;
            }
            case "field" -> {
                source = "return function(n) local t={s=0} for i=1,n do t.s=t.s+i end return t.s end";
                calls = 24;
            }
            case "lookup" -> {
                source = new String(Files.readAllBytes(new File(root, "lookup_status.lua").toPath()), UTF_8);
                arg = LuaValue.valueOf("network");
                expected = LuaValue.valueOf("网络连接失败");
                calls = 4096;
            }
            default -> throw new IllegalArgumentException(scene);
        }
        byte[] bytes = source.getBytes(UTF_8);
        var input = Map.of("main.lua", bytes);
        long start = System.nanoTime();
        var image = PhoneBuild.compile(root, input, ModuleSelection.VM, () -> false);
        long built = System.nanoTime();
        if (image.dex() != null || !image.assets().containsKey("assets/main.luac")
                || !"main.lua\n".equals(new String(image.assets().get("assets/modules.list"), UTF_8)))
            throw new AssertionError("Not a pure VM image: " + image.report());

        var current = new Trial(args.length == 2 ? "solo" : "B", image.assets().get("assets/main.luac"), image.codeSha256(), built-start);
        String hash = digest(bytes);
        if (args.length == 4 && args[2].equals("export")) {
            try (var out = new DataOutputStream(Files.newOutputStream(root.toPath().resolve(new File(args[3]).toPath()), StandardOpenOption.CREATE_NEW))) {
                out.writeUTF(hash);
                out.writeUTF(current.code);
                out.writeLong(current.build);
                out.writeUTF(digest(current.chunk));
                out.writeInt(current.chunk.length);
                out.write(current.chunk);
            }
            System.out.println("EXPORT scene=" + scene + " source=" + hash + " code=" + current.code);
            return;
        }

        Trial[] trials = {current};
        if (args.length != 2) {
            if ((args.length != 4 && args.length != 5) || !args[2].equals("paired") ||
                    (args.length == 5 && !args[4].equals("reverse"))) throw new IllegalArgumentException(Arrays.toString(args));
            Trial old = readBaseline(root.toPath().resolve(new File(args[3]).toPath()), hash);
            trials = args.length == 5 ? new Trial[]{current, old} : new Trial[]{old, current};
        }
        try {
            for (Trial trial : trials) trial.load(arg, expected);
            // Alternate AB and BA, including warmup. Neither plan runs a whole benchmark first.
            for (int batch = -WARM; batch < SAMPLES; batch++) {
                for (int i=0; i<trials.length; i++)
                    trials[(i + (batch & 1)) % trials.length].batch(batch, calls, arg, expected);
            }
            for (Trial trial : trials) trial.report(scene, hash, calls, expected);
        } finally {
            for (Trial trial : trials) if (trial.state != null) trial.state.close();
        }
    }

    // Read only the benchmark's own export, never arbitrary project files.
    private static Trial readBaseline(Path path, String source) throws Exception {
        try (var in = new DataInputStream(Files.newInputStream(path))) {
            if (!source.equals(in.readUTF())) throw new AssertionError("Different benchmark sources");
            String code = in.readUTF();
            long build = in.readLong();
            String expected = in.readUTF();
            int size = in.readInt();
            if (size <= 0 || size > 128 * 1024) throw new AssertionError("Invalid bytecode size");
            byte[] chunk = new byte[size];
            in.readFully(chunk);
            if (in.read() != -1 || !expected.equals(digest(chunk))) throw new AssertionError("Damaged baseline");
            return new Trial("A", chunk, code, build);
        }
    }

    private static final class Trial {
        final String variant, code;
        final byte[] chunk;
        final long build;
        final long[] times = new long[SAMPLES];
        Globals state;
        LuaFunction function;
        long load, cold;

        Trial(String variant, byte[] chunk, String code, long build) {
            this.variant = variant;
            this.chunk = chunk;
            this.code = code;
            this.build = build;
        }

        void load(LuaValue arg, LuaValue expected) throws Exception {
            var assets = Map.of("main.luac", chunk, "modules.list", "main.lua\n".getBytes(UTF_8));
            state = LuaPlatform.bareGlobals();
            long loading = System.nanoTime();
            ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get(path)),
                    VmComparison.class.getClassLoader()).install(state);
            function = state.invoke(state.get("require").checkfunction(), LuaValue.valueOf("main")).arg1().checkfunction();
            load = System.nanoTime() - loading;
            if (!(function instanceof LuaClosure)) throw new AssertionError(function.getClass());
            long first = System.nanoTime();
            var result = state.invoke(function, arg);
            cold = System.nanoTime() - first;
            check(result, expected);
        }

        void batch(int batch, int calls, LuaValue arg, LuaValue expected) {
            Varargs result = null;
            long before = System.nanoTime();
            for (int i=0; i<calls; i++) result = state.invoke(function, arg);
            long elapsed = System.nanoTime() - before;
            check(result, expected);
            if (batch >= 0) times[batch] = elapsed / calls;
        }

        void report(String scene, String source, int calls, LuaValue expected) throws Exception {
            StringJoiner raw = new StringJoiner(",");
            for (long value : times) raw.add(Long.toString(value));
            Arrays.sort(times);
            System.out.println("VM scene=" + scene + " source=" + source + " code=" + code +
                    " variant=" + variant + " chunk=" + digest(chunk) + " bytes=" + chunk.length
                    + " build_us=" + build/1000 + " load_us=" + load/1000 + " cold_ns=" + cold
                    + " warm=" + WARM + " batches=" + SAMPLES + " calls=" + calls
                    + " p50_ns=" + times[10] + " p95_ns=" + times[19] + " result=" + expected.toJavaString()
                    + " raw_ns=" + raw);
        }
    }

    /** Same public API in both APKs. Keep compiler timings away from VM hot loops. */
    private static void rebuild(File root) throws Exception {
        var state = LuaPlatform.bareGlobals();
        try {
            String alias = "local a,b=3,5 local function bump() a=a+1 return a end " +
                    "local n=a+bump() a,b=b+1,a-1 return n,a,b,bump(),a";
            var image = PhoneBuild.compile(root, Map.of("main.lua", alias.getBytes(UTF_8)),
                    ModuleSelection.VM, () -> false);
            var fn = state.loadBytes(image.assets().get("assets/main.luac"), "@main.lua", "b", state).arg1().checkfunction();
            var values = state.invoke(fn, LuaValue.NONE);
            System.out.println("CACHE capture=" + values.arg1().tolong());
            long[] expected = {7,6,3,7,7};
            if (values.narg() != expected.length) throw new AssertionError("capture tuple");
            for (int i=0; i<expected.length; i++)
                if (values.arg(i+1).tolong() != expected[i]) throw new AssertionError("capture result " + i);
        } finally { state.close(); }
        var sources = new java.util.TreeMap<String, byte[]>();
        var main = new StringBuilder();
        for (int i = 0; i < 24; i++) {
            main.append("local m").append(i).append("=require('m").append(i).append("')\n");
            sources.put("m" + i + ".lua", ("return " + i).getBytes(UTF_8));
        }
        sources.put("main.lua", main.append("return m0").toString().getBytes(UTF_8));
        byte[] original = sources.get("m0.lua");
        String first = null;
        for (String step : new String[]{"initial", "unchanged", "asset", "edit", "undo"}) {
            switch (step) {
                case "asset" -> sources.put("nelua.json", "{}".getBytes(UTF_8));
                case "edit" -> sources.put("m0.lua", "return 42".getBytes(UTF_8));
                case "undo" -> sources.put("m0.lua", original);
            }
            long start = System.nanoTime();
            var image = PhoneBuild.compile(root, sources, ModuleSelection.VM, () -> false);
            long micros = (System.nanoTime() - start) / 1000;
            if (first == null) first = image.codeSha256();
            if (first.equals(image.codeSha256()) == step.equals("edit") || image.dex() != null)
                throw new AssertionError(step);
            if (sources.containsKey("nelua.json") && !Arrays.equals(sources.get("nelua.json"),
                    image.assets().get("assets/nelua.json"))) throw new AssertionError("stale asset");
            System.out.println("CACHE step=" + step + " build_us=" + micros + " " + image.report().replace('\n', ' '));
        }
        sources.remove("m0.lua");
        try {
            PhoneBuild.compile(root, sources, ModuleSelection.VM, () -> false);
            throw new AssertionError("deleted dependency was reused");
        } catch (java.io.IOException missing) {
            if (!missing.getMessage().contains("Missing module m0")) throw missing;
            System.out.println("CACHE deleted=refused");
        }
    }

    private static void check(Varargs result, LuaValue expected) {
        if (result.narg() != 1 || expected.getClass() != result.arg1().getClass() || !expected.raweq(result.arg1()))
            throw new AssertionError("Expected " + expected + ", got " + result);
    }

    private static String digest(byte[] source) throws Exception {
        StringBuilder out = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(source))
            out.append(Integer.toHexString(0x100 | (b & 255)), 1, 3);
        return out.toString();
    }
}
