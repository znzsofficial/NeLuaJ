package com.nekolaska.probe;

import com.nekolaska.compiler.PhoneBuild;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.modules.ModuleBundle;
import dalvik.system.InMemoryDexClassLoader;
import org.luajvm.core.*;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

import static java.nio.charset.StandardCharsets.UTF_8;

/** ART-only comparison. Supply classifier.lua and model.bin in the test directory.
 * model.bin is big-endian: int hidden, int samples, then row-major doubles for
 * B_I_H, W_I_H, B_H_O, W_H_O and samples x 784 inputs. No model is packaged. */
public final class InferenceComparison {
    private static final int WIDTH = 784, OUTPUTS = 10, WARM = 13;

    private static LuaTable vector(ByteBuffer source, int width) {
        LuaTable values = new LuaTable(width, 0);
        for (int i = 1; i <= width; i++) {
            double value = source.getDouble();
            if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite model or input");
            values.rawset(i, LuaFloat.valueOf(value));
        }
        return values;
    }

    private static LuaTable matrix(ByteBuffer source, int rows, int columns) {
        LuaTable result = new LuaTable(rows, 0);
        for (int i = 1; i <= rows; i++) result.rawset(i, vector(source, columns));
        return result;
    }

    private static final class Trial implements AutoCloseable {
        final Globals g = LuaPlatform.bareGlobals();
        final LuaFunction predict;
        final LuaTable[] inputs;
        final long[] nanos;

        Trial(File root, Map<String, byte[]> sources, String plan, ByteBuffer data,
              int hidden, int samples, int iterations) throws Exception {
            try {
                long start = System.nanoTime();
                var selection = switch (plan) {
                    case "AUTO" -> ModuleSelection.forPage(false, false, List.of());
                    case "CLASS" -> ModuleSelection.forPage(false, true, List.of("logic.lua"));
                    default -> ModuleSelection.VM;
                };
                var image = PhoneBuild.compile(root, sources, selection, () -> false);
                long built = System.nanoTime();
                String index = new String(image.assets().get("assets/modules.list"), UTF_8);
                boolean logicClass = index.startsWith("logic.lua\tChunk_") || index.contains("\nlogic.lua\tChunk_");
                boolean partial = index.startsWith("logic.lua\t+Chunk_") || index.contains("\nlogic.lua\t+Chunk_");
                boolean compiled = image.dex() != null;
                if (plan.equals("CLASS") && !logicClass || plan.equals("VM") && compiled
                        || compiled != (logicClass || partial)
                        || !image.assets().containsKey("assets/main.luac")
                        || logicClass == image.assets().containsKey("assets/logic.luac"))
                    throw new AssertionError(image.report());
                long loading = System.nanoTime();
                ClassLoader loader = InferenceComparison.class.getClassLoader();
                if (compiled) loader = new InMemoryDexClassLoader(ByteBuffer.wrap(image.dex()), loader);
                g.runGuarded(() -> ApplicationLibraries.install(g));
                ModuleBundle.packaged(path -> new ByteArrayInputStream(image.assets().get("assets/" + path)), loader).install(g);
                LuaFunction factory = g.invoke(g.get("require").checkfunction(), LuaValue.valueOf("main")).arg1().checkfunction();
                long loaded = System.nanoTime();
                inputs = new LuaTable[samples];
                LuaTable model = g.withExecutionLock(() -> {
                    LuaTable weights = new LuaTable(0, 4);
                    weights.rawset("B_I_H", matrix(data, hidden, 1));
                    weights.rawset("W_I_H", matrix(data, hidden, WIDTH));
                    weights.rawset("B_H_O", matrix(data, OUTPUTS, 1));
                    weights.rawset("W_H_O", matrix(data, OUTPUTS, hidden));
                    for (int i=0; i<samples; i++) inputs[i] = vector(data, WIDTH);
                    return weights;
                });
                predict = g.invoke(factory, model).arg1().checkfunction();
                boolean generated = compiled && predict.getClass().getClassLoader() == loader;
                if ((!partial && generated != logicClass) || (!generated && !(predict instanceof LuaClosure)))
                    throw new AssertionError("Wrong prediction backend: " + predict.getClass());
                long ready = System.nanoTime();
                nanos = new long[iterations];
                if (plan.equals("AUTO"))
                    System.out.println("INFERENCE AUTO module=" + (logicClass ? "CLASS" : partial ? "PARTIAL" : "VM")
                            + " predict=" + predict.getClass().getName() + " hit=" + generated
                            + " " + image.report().replace('\n', ' '));
                System.out.println("INFERENCE plan=" + plan
                        + " build_us=" + (built-start)/1000 + " load_us=" + (loaded-loading)/1000
                        + " setup_us=" + (ready-loaded)/1000
                        + " dex_bytes=" + (compiled ? image.dex().length : 0) + " code=" + image.codeSha256());
            } catch (Exception | Error failure) {
                g.close();
                throw failure;
            }
        }

        void run(int iteration, int sample, double[] scores) {
            long start = System.nanoTime();
            Varargs result = g.invoke(predict, inputs[sample]);
            long elapsed = System.nanoTime() - start;
            if (iteration >= 0) nanos[iteration] = elapsed;
            g.runGuarded(() -> {
                if (result.narg() != 1) throw new AssertionError("Expected one matrix");
                LuaTable rows = result.arg1().checktable();
                if (rows.rawlen() != OUTPUTS) throw new AssertionError("Expected ten rows");
                for (int i=0; i<OUTPUTS; i++) {
                    var row = rows.rawget(i+1).checktable();
                    var value = row.rawget(1);
                    if (row.rawlen() != 1 || !(value instanceof LuaNumber) || !Double.isFinite(value.todouble()))
                        throw new AssertionError("Bad score at sample=" + sample + " row=" + (i+1));
                    scores[i] = value.todouble();
                }
            });
        }

        long report(String name) {
            String raw = Arrays.toString(nanos);
            Arrays.sort(nanos);
            long median = nanos[nanos.length/2];
            System.out.println("INFERENCE plan=" + name + " p50_ns=" + median
                    + " p95_ns=" + nanos[(95*nanos.length+99)/100-1] + " raw_ns=" + raw);
            return median;
        }

        @Override public void close() { g.close(); }
    }

    private static String csv(double[] values) {
        var out = new StringJoiner(",");
        for (double value : values) out.add(Double.toString(value));
        return out.toString();
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("InferenceComparison <root> [forward|reverse] [auto]");
        var options = new java.util.ArrayList<>(Arrays.asList(args).subList(1, args.length));
        boolean reverse = options.remove("reverse");
        if (!reverse) options.remove("forward");
        boolean auto = options.remove("auto");
        if (!options.isEmpty()) throw new IllegalArgumentException(options.toString());
        String target = auto ? "AUTO" : "CLASS";
        String scoreKey = auto ? " auto=" : " class=";
        File root = new File(args[0]);
        var source = new File(root, "classifier.lua").toPath();
        var file = new File(root, "model.bin").toPath();
        if (Files.size(source) > 128*1024 || Files.size(file) < 8 || Files.size(file) > 8*1024*1024)
            throw new IOException("Invalid fixture size");
        var sources = Map.of("main.lua", "return require('logic')".getBytes(UTF_8), "logic.lua", Files.readAllBytes(source));
        ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(file));
        int hidden = data.getInt(), samples = data.getInt();
        if (hidden < 1 || hidden > 1024 || samples < 1 || samples > 256 ||
                data.remaining() != 8 * (hidden * (1 + WIDTH + OUTPUTS) + OUTPUTS + samples * WIDTH))
            throw new IOException("Invalid model dimensions or length");
        // Equal representation for every input, including small test sets.
        int count = ((39 + samples - 1) / samples) * samples;
        System.out.println("INFERENCE hidden=" + hidden + " samples=" + samples + " warm=" + WARM + " count=" + count);
        try (var first = new Trial(root, sources, reverse ? target : "VM", data.duplicate(), hidden, samples, count);
             var second = new Trial(root, sources, reverse ? "VM" : target, data.duplicate(), hidden, samples, count)) {
            Trial vm = reverse ? second : first, dex = reverse ? first : second;
            double[] a = new double[OUTPUTS], b = new double[OUTPUTS];
            String[] rows = new String[samples];
            double maxError = 0;
            for (int i=-WARM; i<count; i++) {
                int sample = Math.floorMod(i, samples);
                if (((i & 1) == 0) != reverse) {
                    vm.run(i, sample, a);
                    dex.run(i, sample, b);
                } else {
                    dex.run(i, sample, b);
                    vm.run(i, sample, a);
                }
                for (int j=0; j<OUTPUTS; j++) {
                    double delta = Math.abs(a[j] - b[j]);
                    maxError = Math.max(maxError, delta);
                    if (delta > 1e-12 * Math.max(1, Math.max(Math.abs(a[j]), Math.abs(b[j]))))
                        throw new AssertionError("Mismatch sample=" + sample + " row=" + (j+1)
                                + " vm=" + a[j] + scoreKey + b[j]);
                }
                if (i >= 0 && i < samples) rows[sample] = "SCORES sample=" + sample + " vm=" + csv(a) + scoreKey + csv(b);
            }
            for (String row : rows) System.out.println(row);
            long vmMedian = vm.report("VM"), classMedian = dex.report(target);
            System.out.println("INFERENCE PASS max_abs_error=" + maxError + " ratio=" + (double)vmMedian/classMedian);
        }
    }
}
