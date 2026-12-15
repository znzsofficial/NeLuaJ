package com.nekolaska.probe;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.luajvm.LuaStandard;
import org.luajvm.core.*;

/** Fixed workload for a disposable ART process, with no project or Activity. */
public final class ArtProbe {
    private static LuaFunction load(Globals g, String text) {
        return (LuaFunction) g.loadBytes(text.getBytes(StandardCharsets.UTF_8), "@probe.lua", "t", g).arg1();
    }

    private static int workers() {
        int count = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if ("LuaCoroutine".equals(t.getName()) && t.isAlive()) count++;
        }
        return count;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void workload() {
        var g = LuaStandard.standardGlobalsWithJava();
        try {
            var fn = load(g, "local b=luajava.newInstance('java.lang.StringBuilder') " +
                    "b.append(1) b.append(4294967297) return b.toString(),nil");
            var result = g.invoke(fn, LuaValue.NONE);
            check(result.narg() == 2 && result.isnil(2) &&
                    "14294967297".equals(result.arg1().toJavaString()), "overloads");
            String source = "local t={n=0} local function add(x) t.n=t.n+x end " +
                    "for i=1,1000 do add(i) end return t.n";
            long[] compile = new long[31], run = new long[31];
            for (int i = -10; i < run.length; i++) {
                long start = System.nanoTime();
                var loop = load(g, source);
                long loaded = System.nanoTime();
                var out = g.invoke(loop, LuaValue.NONE);
                long done = System.nanoTime();
                check("500500".equals(out.arg1().toJavaString()), "closure");
                if (i >= 0) {
                    compile[i] = loaded - start;
                    run[i] = done - loaded;
                }
            }
            Arrays.sort(compile);
            Arrays.sort(run);
            System.out.println("overloads=OK samples=31 compile_ns_p50/p95=" + compile[15] + "/" +
                    compile[29] + " run_ns_p50/p95=" + run[15] + "/" + run[29]);
        } finally {
            g.close();
        }
    }

    public static void main(String[] args) throws Exception {
        check(!LuaThread.coroutineThreadsIsVirtual(), "missing Android thread SPI");
        workload();
        for (int n : new int[]{1, 8, 32}) {
            var g = LuaStandard.standardGlobals();
            long start;
            try {
                var fn = load(g, "held={} for i=1," + n + " do " +
                        "local co=coroutine.create(function() coroutine.yield(42) end) " +
                        "local ok,v=coroutine.resume(co) assert(ok and v==42) held[i]=co end");
                g.invoke(fn, LuaValue.NONE);
                int count = workers();
                System.out.println("held=" + n + " workers=" + count);
                check(count == n, "platform worker count");
                start = System.nanoTime();
            } finally {
                g.close();
            }
            while (workers() != 0 && System.nanoTime() - start < 2_000_000_000L) Thread.sleep(2);
            check(workers() == 0, "workers after close");
            System.out.println("remaining=0 close_observed_us=" + (System.nanoTime() - start) / 1000);
        }
        System.out.println("ART_OK");
    }
}
