package com.nekolaska.probe;

import android.os.Debug;
import org.luajvm.bind.JavaObject;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import java.util.Arrays;

/** Fixed workload for the public Java binding ABI in a disposable Debug APK process. */
public final class JavaCalls {
    private static final int N = 1024;
    private static final int TRIALS = 21;
    private static final int WARMUP = 8;
    private static final String[] CASES = {"wrap", "wrap_bind", "fixed", "overload", "setter"};

    public static final class Target {
        int calls, wide, value;
        public int sum(int a, int b) { calls++; return a + b; }
        public int pick(int n) { calls++; return n; }
        public int pick(long n) { calls++; wide++; return n == 4294967297L ? 2 : -1; }
        public void setAmount(int n) { value += pick(n); }
        public void setAmount(long n) { value += pick(n); }
    }

    private final Globals g;
    private final Target target = new Target();
    private final JavaObject[] wrappers = new JavaObject[N];
    private final LuaValue key = LuaValue.valueOf("sum");
    private final LuaValue scratch = LuaValue.valueOf("scratch");
    private final LuaValue iterations = LuaValue.valueOf(N / 2);
    private final LuaFunction[] loops;

    private JavaCalls(Globals state) {
        g = state;
        g.set("target", new JavaObject(target));
        var functions = g.execute("""
                local t = target
                return function(n)
                    local s = 0
                    for i=1,n do s = s + t.sum(1,2) + t:sum(3,4) end
                    return s
                end, function(n)
                    local s = 0
                    for i=1,n do s = s + t.pick(1) + t:pick(4294967297) end
                    return s
                end, function(n)
                    for i=1,n do t.amount = 1 t.amount = 4294967297 end
                    return n
                end
                """);
        loops = new LuaFunction[]{functions.arg1().checkfunction(), functions.arg(2).checkfunction(),
                functions.arg(3).checkfunction()};
    }

    private static long allocated() {
        String value = Debug.getRuntimeStat("art.gc.bytes-allocated");
        if (value == null) throw new AssertionError("Missing ART allocation counter");
        return Long.parseLong(value);
    }

    private long batch(int index, boolean countBytes) {
        target.calls = target.wide = target.value = 0;
        int result = 0;
        long before = countBytes ? allocated() : System.nanoTime();
        if (index < 2) {
            for (int i = 0; i < N; i++) {
                JavaObject obj = new JavaObject(target);
                wrappers[i] = obj;
                if (index == 1) {
                    // Bind ownership before resolving, so class metadata is shared per state.
                    g.set(scratch, obj);
                    obj.getJavaMethod(key);
                }
            }
        } else {
            result = g.invoke(loops[index - 2], iterations).arg1().toint();
        }
        long elapsed = (countBytes ? allocated() : System.nanoTime()) - before;
        if (elapsed < 0) throw new AssertionError("Non-monotonic counter");
        if (index < 2) {
            for (int i = 0; i < N; i++) {
                JavaObject obj = wrappers[i];
                if (obj.checkuserdata() != target || i > 0 && obj == wrappers[i-1])
                    throw new AssertionError("Wrapper identity");
                if (index == 1 && !obj.getJavaMethod(key).isfunction())
                    throw new AssertionError("Missing bound method");
            }
            Arrays.fill(wrappers, null);
            if (index == 1) g.set(scratch, LuaValue.NIL);
        } else if (target.calls != N || target.wide != (index == 2 ? 0 : N / 2) ||
                result != (index == 2 ? 5 * N : index == 3 ? 3 * N / 2 : N / 2) ||
                target.value != (index == 4 ? 3 * N / 2 : 0)) {
            throw new AssertionError(CASES[index] + " calls=" + target.calls + " wide=" + target.wide +
                    " result=" + result + " value=" + target.value);
        }
        return elapsed;
    }

    private void measure(boolean reverse) {
        long[][] ns = new long[CASES.length][TRIALS];
        long[][] bytes = new long[CASES.length][TRIALS];
        for (int round = 0; round < WARMUP + TRIALS; round++) {
            for (int j = 0; j < CASES.length; j++) {
                int index = (round + j) % CASES.length;
                if (reverse) index = CASES.length - 1 - index;
                long duration = batch(index, false);
                long allocated = batch(index, true);
                if (round < WARMUP) continue;
                ns[index][round - WARMUP] = duration;
                bytes[index][round - WARMUP] = allocated;
            }
        }
        for (int i = 0; i < CASES.length; i++) {
            Arrays.sort(ns[i]);
            Arrays.sort(bytes[i]);
            System.out.println("JAVA_CALLS case=" + CASES[i] + " ops_per_batch=" + N + " trials=" + TRIALS +
                    " ns_per_op_p50=" + ns[i][10] / (double) N + " ns_per_op_p95=" + ns[i][19] / (double) N +
                    " allocated_bytes_per_op_p50=" + bytes[i][10] / (double) N +
                    " allocated_bytes_per_op_p95=" + bytes[i][19] / (double) N);
        }
    }

    public static void main(String[] args) {
        boolean reverse = args.length > 1 && "reverse".equals(args[1]);
        var state = LuaPlatform.bareGlobals();
        try {
            state.runGuarded(() -> new JavaCalls(state).measure(reverse));
        } finally { state.close(); }
        System.out.println("JAVA_CALLS PASS reverse=" + reverse);
    }
}
