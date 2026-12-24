package org.luajvm.bind;

import com.nekolaska.runtime.PageJavaContext;
import com.sun.management.ThreadMXBean;
import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaValue;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Desktop only. NELUA_MEASURE_BRIDGE=1; no timing assertions. */
public class NativeBridgeBenchmark {
    private static final int WARMUP = 5, SAMPLES = 11, N = 4096;

    public interface Tap { void onClick(Button view); }

    public static final class Button {
        private static int constructed;
        private int ids, labels, bindings;
        private CharSequence text;
        private Tap tap;

        public Button() { constructed++; }
        public void setText(int id) { ids += id; }
        public void setText(CharSequence value) { labels++; text = value; }
        public CharSequence getText() { return text; }
        public void setOnClickListener(Tap listener) { bindings++; tap = listener; }

        private void verify(int numbers, int strings) {
            assertEquals(42 * numbers, ids);
            assertEquals(strings, labels);
            if (strings > 0) assertEquals("hello", text);
            ids = labels = 0;
            text = null;
        }
    }

    @Test public void measureBridge() {
        assumeTrue("1".equals(System.getenv("NELUA_MEASURE_BRIDGE")));
        var g = LuaStandard.standardGlobals();
        var button = new Button();
        try (var page = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            page.install(g);
            var view = (JavaObject) Coercion.toLua(g, button);
            g.set("view", view);
            g.set("Button", JavaClass.forClass(g, Button.class));
            System.out.printf("bridge java=%s warmup=%d samples=%d%n", System.getProperty("java.version"),
                    WARMUP, SAMPLES);
            g.runGuarded(() -> stages(view, button));
            loops(g, button);
            listeners(g, button);
        } finally { g.close(); }
    }

    private static void stages(JavaObject view, Button button) {
        var key = LuaValue.valueOf("setText");
        var type = new JavaClass(Button.class);
        var overload = (JavaMethod.Overload) type.getMethod(key);
        var bound = view.getJavaMethod(key);
        assertNotNull(bound);
        // Keep results observable through the end of each batch; validate off the clock.
        Object[] results = new Object[N];
        // Cold per JavaClass only: leave process-wide method indexes and wrappers intact.
        measure("class.cold.setText", N, () -> {
            for (int i = 0; i < N; i++) results[i] = new JavaClass(Button.class).getMethod(key);
        }, () -> {
            for (Object result : results) {
                assertNotSame(overload, result);
                assertArrayEquals(overload.methods, ((JavaMethod.Overload) result).methods);
            }
        });
        measure("class.hit.setText", N, () -> {
            for (int i = 0; i < N; i++) results[i] = type.getMethod(key);
        }, () -> { for (Object result : results) assertSame(overload, result); });
        measure("receiver.hit.setText", N, () -> {
            for (int i = 0; i < N; i++) results[i] = view.getJavaMethod(key);
        }, () -> { for (Object result : results) assertSame(bound, result); });

        LuaValue[] inputs = {LuaValue.valueOf(42), LuaValue.valueOf("hello")};
        JavaMethod[] chosen = new JavaMethod[2];
        for (int i = 0; i < 2; i++) chosen[i] = ExecutableBinding.select(overload.methods, inputs[i]);
        assertSame(int.class, chosen[0].parameter(0));
        assertSame(CharSequence.class, chosen[1].parameter(0));
        measure("select.mixed", N, () -> {
            for (int i = 0; i < N; i++) results[i] = ExecutableBinding.select(overload.methods, inputs[i & 1]);
        }, () -> { for (int i = 0; i < N; i++) assertSame(chosen[i & 1], results[i]); });
        measure("convert.mixed", N, () -> {
            for (int i = 0; i < N; i++) results[i] = MemberSupport.convertArgs(chosen[i & 1].params, inputs[i & 1]);
        }, () -> {
            for (int i = 0; i < N; i++) {
                Object[] args = (Object[]) results[i];
                assertEquals(1, args.length);
                assertEquals((i & 1) == 0 ? (Object) 42 : "hello", args[0]);
            }
        });
        Object[][] prepared = {(Object[]) results[0], (Object[]) results[1]};
        measure("invoke.prepared.mixed", N, () -> {
            try {
                for (int i = 0; i < N; i++) InvokeSupport.invokeVoid(chosen[i & 1].method, button, prepared[i & 1]);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }, () -> button.verify(N / 2, N / 2));
        var text = LuaValue.valueOf("text");
        measure("property.write.mixed", N, () -> {
            for (int i = 0; i < N; i++) view.set(text, inputs[i & 1]);
        }, () -> button.verify(N / 2, N / 2));
    }

    private static void loops(Globals g, Button button) {
        // Compile once. One VM invocation per batch, one operation per Lua iteration.
        var count = LuaValue.valueOf(N);
        var construct = g.execute("""
                return function(n)
                    local v
                    for i=1,n do v=Button() end
                    return v
                end
                """).arg1().checkfunction();
        LuaValue[] last = new LuaValue[1];
        Button.constructed = 0;
        measure("vm.construct", N, () -> last[0] = g.invoke(construct, count).arg1(), () -> {
            assertTrue(last[0].checkuserdata() instanceof Button);
            assertEquals(N, Button.constructed);
            Button.constructed = 0;
        });
        for (String style : new String[]{"property", "colon"}) {
            String write = style.equals("property") ? "v.text = values[k]" : "v:setText(values[k])";
            var loop = g.execute("""
                    local v, values = view, {42, 'hello'}
                    return function(n)
                        for i=1,n do
                            local k = 1 + (i-1) %% 2
                            %s
                        end
                        return v.text
                    end
                    """.formatted(write)).arg1().checkfunction();
            measure("vm." + style + ".mixed", N, () -> last[0] = g.invoke(loop, count).arg1(), () -> {
                assertEquals(LuaValue.valueOf("hello"), last[0]);
                button.verify(N / 2, N / 2);
            });
        }
    }

    private static void listeners(Globals g, Button button) {
        int pairs = 256;
        var count = LuaValue.valueOf(pairs);
        var attach = g.execute("""
                local function tapped(v) v.text = 42 end
                return function(n)
                    for i=1,n do view.onClick = tapped; view.onClick = nil end
                end
                """).arg1().checkfunction();
        measure("vm.listener.attach+detach", pairs, () -> g.invoke(attach, count), () -> {
            assertNull(button.tap);
            assertEquals(2 * pairs, button.bindings);
            button.bindings = 0;
        });
        g.execute("view.onClick = function(v) v.text = 42 end");
        assertNotNull(button.tap);
        measure("listener.callback+property", N, () -> {
            for (int i = 0; i < N; i++) button.tap.onClick(button);
        }, () -> button.verify(N, 0));
        g.execute("view.onClick = nil");
        assertNull(button.tap);
    }

    private static void measure(String name, int operations, Runnable batch, Runnable verify) {
        ThreadMXBean memory = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean
                && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;
        long[] nanos = new long[SAMPLES], bytes = new long[SAMPLES];
        for (int i = -WARMUP; i < SAMPLES; i++) {
            long before = memory == null ? -1 : memory.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            batch.run();
            long elapsed = System.nanoTime() - start;
            long after = memory == null ? -1 : memory.getCurrentThreadAllocatedBytes();
            verify.run();
            if (i >= 0) {
                nanos[i] = elapsed;
                bytes[i] = before < 0 || after < before ? -1 : after - before;
            }
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        String allocated = bytes[0] < 0 ? "n/a" : String.format(Locale.ROOT, "%.2f", bytes[SAMPLES / 2] / (double) operations);
        System.out.printf(Locale.ROOT, "bridge %s ops=%d p50=%.2f ns/op alloc_p50=%s B/op%n",
                name, operations, nanos[SAMPLES / 2] / (double) operations, allocated);
    }
}
