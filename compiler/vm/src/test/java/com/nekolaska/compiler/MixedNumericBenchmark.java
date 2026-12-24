package com.nekolaska.compiler;

import com.sun.management.ThreadMXBean;
import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Set NELUA_MIXED_BENCH=1 (constant) or weight (parameter), then run :compiler:test --tests '*MixedNumericBenchmark' --rerun --info. */
public class MixedNumericBenchmark {
    private static final int COUNT = 20_000, WARMUP = 8, SAMPLES = 9;
    private static final String TYPED = """
            local function score(points: Int, weight: Float)
                return points * weight + 0.5
            end
            return function(n)
                local total = 0.0
                for i = 1, n do
                    total = total + score(i, 1.25)
                end
                return total
            end
            """;

    private static final String WEIGHT = """
            local function score(points: Int, weight: Float) return points*weight+0.5 end
            return function(n, weight: Float)
                local total=0.0
                for i=1,n do total+=score(i,weight) end
                return total
            end
            """;

    @Test public void compareWeightedScores() {
        String mode = System.getenv("NELUA_MIXED_BENCH");
        boolean weight = "weight".equals(mode);
        assumeTrue("1".equals(mode) || weight);
        String label = weight ? "MixedNumeric weight" : "MixedNumeric";
        var typed = weight ? WEIGHT : TYPED;
        var plain = typed.replace(": Int", "").replace(": Float", "");
        var g = LuaPlatform.bareGlobals();
        try {
            BackendParity.Target generated = (globals, name, source) ->
                    new DynamicClassTest.Loader().run(globals, source);
            var cases = new Trial[] {
                    new Trial("Class typed", g, generated, typed),
                    new Trial("Class plain", g, generated, plain),
                    new Trial("VM typed", g, BackendParity.DIRECT, typed),
                    new Trial("VM plain", g, BackendParity.DIRECT, plain)
            };
            var count = LuaInteger.valueOf(COUNT);
            Varargs args = weight ? Varargs.of(count, LuaFloat.valueOf(1.25)) : count;
            for (var trial : cases) trial.check(g.invoke(trial.fn, args));

            var bean = ManagementFactory.getThreadMXBean();
            ThreadMXBean meter = bean instanceof ThreadMXBean mx && mx.isThreadAllocatedMemorySupported()
                    && mx.isThreadAllocatedMemoryEnabled() ? mx : null;
            for (int round = 0; round < WARMUP + SAMPLES; round++) {
                for (int i = 0; i < cases.length; i++) {
                    var trial = cases[(round + i) % cases.length];
                    long before = meter == null ? -1 : meter.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    var result = g.invoke(trial.fn, args);
                    long elapsed = System.nanoTime() - start;
                    long after = meter == null ? -1 : meter.getCurrentThreadAllocatedBytes();
                    trial.check(result);
                    if (round >= WARMUP) {
                        trial.nanos[round - WARMUP] = elapsed;
                        trial.bytes[round - WARMUP] = before < 0 || after < before ? -1 : after - before;
                    }
                }
            }
            System.out.printf("%s scores=%d warmup=%d samples=%d (medians)%n", label, COUNT, WARMUP, SAMPLES);
            for (var trial : cases) trial.report(label);
        } finally { g.close(); }
    }

    private static final class Trial {
        final String name;
        final LuaFunction fn;
        final long[] nanos = new long[SAMPLES], bytes = new long[SAMPLES];

        Trial(String name, Globals g, BackendParity.Target target, String source) {
            this.name = name;
            fn = target.run(g, "mixed.lua", source).arg1().checkfunction();
        }

        void check(Varargs result) {
            assertEquals(name, 1, result.narg());
            assertTrue(name, result.arg1() instanceof LuaFloat);
            // The weight and offset are exact binary fractions.
            assertEquals(name, 1.25 * COUNT * (COUNT + 1) / 2 + 0.5 * COUNT, result.arg1().todouble(), 0.0);
        }

        void report(String label) {
            Arrays.sort(nanos);
            Arrays.sort(bytes);
            long ns = nanos[SAMPLES / 2];
            String allocated = bytes[0] < 0 ? "n/a" : String.format(Locale.ROOT, "%.2f", bytes[SAMPLES / 2] / (double) COUNT);
            System.out.printf(Locale.ROOT, "%s %-11s %8.3f ms  %8.2f ns/score  %s B/score%n",
                    label, name, ns / 1e6, ns / (double) COUNT, allocated);
        }
    }
}
