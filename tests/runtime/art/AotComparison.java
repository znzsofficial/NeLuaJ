package com.nekolaska.probe;

import com.nekolaska.compiler.PhoneBuild;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.runtime.PageJavaContext;
import dalvik.system.InMemoryDexClassLoader;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.function.Supplier;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Disposable ART process. Each plan owns its state and uses the same frozen sources. */
public final class AotComparison {
    private static final int N = 21;
    private static final String INC = "local function inc(x) return x+1 end ";
    private static final String SUM = "return function(n) local s=0 for i=1,n do s=s+inc(i) end return s end";
    private static final String LOAD = "return require('logic')";
    private enum Plan {
        VM, LEAF, GROUP, AUTO, CLASS, BOUND_VM, BOUND_CLASS, TYPED_VM, TYPED_CLASS;

        boolean vmOnly() { return this == VM || this == BOUND_VM || this == TYPED_VM; }
        boolean explicitClass() { return this == CLASS || this == BOUND_CLASS || this == TYPED_CLASS; }
    }

    // Keep all indexing in Lua so older APKs can run these exact same sources.
    private static String arrayLoop(String boxed, String expression) {
        return String.format(Locale.ROOT, """
                local arrayType=java.bind("java.lang.%s").TYPE
                return function(n)
                    local values=arrayType[n]
                    for i=0,n-1 do values[i]=%s end
                    local total=0
                    for i=0,n-1 do total=total+values[i] end
                    return total
                end
                """, boxed, expression);
    }

    private static String arrayList(boolean bound) {
        String receiver = bound ? "" : "list.";
        return String.format(Locale.ROOT, """
                return function(n)
                    local list=java.new('java.util.ArrayList','()')
                    %s
                    local total=0
                    for i=1,n do
                        if not %sadd(i) then return -1 end
                        total=total+%ssize()+%sget(i-1)
                    end
                    return total
                end
                """, bound ? "local add,size,get=list.add,list.size,list.get" : "",
                        receiver, receiver, receiver);
    }

    private static String inventory(PhoneBuild.Image image, Plan plan) {
        String index = new String(image.assets().get("assets/modules.list"), UTF_8);
        StringJoiner rows = new StringJoiner(",");
        for (String row : index.split("\n")) {
            int tab = row.indexOf('\t');
            String path = tab < 0 ? row : row.substring(0, tab);
            boolean partial = tab >= 0 && row.startsWith("+", tab + 1);
            if ((tab < 0 || partial) != image.assets().containsKey("assets/" + path + "c"))
                throw new AssertionError("VM asset mismatch: " + row);
            if (plan.vmOnly() && tab >= 0)
                throw new AssertionError("Expected VM: " + row);
            if (plan.explicitClass()) {
                if (partial || (tab >= 0) != path.equals("logic.lua"))
                    throw new AssertionError("Only logic.lua should be Class: " + row);
            }
            if ((plan == Plan.LEAF || plan == Plan.GROUP) && !(partial && path.equals("main.lua")))
                throw new AssertionError("Expected a main companion: " + row);
            rows.add(path + "=" + (tab < 0 ? "VM" : partial ? "PARTIAL" : "CLASS"));
        }
        return rows.toString();
    }

    private static final class Trial implements AutoCloseable {
        final Globals state;
        private PageJavaContext context;
        final LuaFunction function;
        final String digest;
        final long[] times = new long[N];
        Trial(File root, String name, Map<String,byte[]> input, Plan plan, boolean owner) throws Exception {
            long start = System.nanoTime();
            var image = switch (plan) {
                case VM, BOUND_VM, TYPED_VM, AUTO -> PhoneBuild.compile(root, input,
                        ModuleSelection.forPage(owner, plan != Plan.AUTO, List.of()), () -> false);
                case CLASS, BOUND_CLASS, TYPED_CLASS -> PhoneBuild.compile(root, input,
                        ModuleSelection.forPage(false, true, List.of("logic.lua")), () -> false);
                case LEAF, GROUP -> PhoneBuild.compileComparison(root, input,
                        plan == Plan.LEAF ? "leaf" : "group", () -> false);
            };
            long built = System.nanoTime();
            String modules = inventory(image, plan);
            digest = image.codeSha256();
            // Keep state creation and inventory checks outside the historic load interval.
            state = LuaPlatform.bareGlobals();
            try {
                long loading = System.nanoTime();
                var loader = AotComparison.class.getClassLoader();
                if (image.dex() != null) loader = new InMemoryDexClassLoader(ByteBuffer.wrap(image.dex()), loader);
                if (name.equals("arraylist") || name.startsWith("array-")) {
                    context = new PageJavaContext(loader, event -> { throw new AssertionError("Unexpected callback"); });
                    state.runGuarded(() -> { context.install(state); TrustedJava.install(state); });
                }
                ModuleBundle.packaged(path -> new ByteArrayInputStream(image.assets().get("assets/" + path)), loader).install(state);
                long installed = System.nanoTime();
                function = state.invoke(state.get("require").checkfunction(), LuaValue.valueOf("main")).arg1().checkfunction();
                long loaded = System.nanoTime();
                boolean closure = function instanceof LuaClosure;
                if (plan.explicitClass() &&
                        (closure || function.getClass().getClassLoader() != loader))
                    throw new AssertionError("Expected generated Java caller: " + function.getClass());
                if ((plan == Plan.LEAF && !closure) || (plan == Plan.GROUP &&
                        (closure || function.getClass().getClassLoader() != loader)))
                    throw new AssertionError("Unexpected loop backend: " + plan + " " + function.getClass());
                System.out.println(name + " " + plan + " build_us=" + (built-start)/1000 +
                        " load_us=" + (loaded-loading)/1000 + " require_us=" + (loaded-installed)/1000 +
                        " dex_bytes=" + (image.dex() == null ? 0 : image.dex().length) +
                        " modules=" + modules + " export=" + function.getClass().getName() +
                        " " + image.report().replace('\n',' '));
            } catch (Exception | Error failure) {
                close();
                throw failure;
            }
        }
        LuaValue batch(int round, int repetitions, Varargs arg) {
            long start = System.nanoTime();
            LuaValue value = null;
            for (int i=0; i<repetitions; i++) value = state.invoke(function, arg).arg1();
            if (round >= 0) times[round] = (System.nanoTime()-start)/repetitions;
            return value;
        }
        public void close() {
            try { if (context != null) state.runGuarded(context::close); }
            finally { state.close(); }
        }
    }

    private static void compare(File root, String name, String main, String logic,
                                boolean owner, int repetitions, LuaValue arg, String expected,
                                boolean reverse, Plan... plans) throws Exception {
        compare(root, name, main, logic, owner, repetitions, () -> arg, expected, reverse, plans);
    }

    private static void compare(File root, String name, String main, String logic,
                                boolean owner, int repetitions, Supplier<Varargs> arguments, String expected,
                                boolean reverse, Plan... plans) throws Exception {
        var input = new TreeMap<String,byte[]>();
        input.put("main.lua", main.getBytes(UTF_8));
        if (logic != null) input.put("logic.lua", logic.getBytes(UTF_8));
        var trials = new EnumMap<Plan,Trial>(Plan.class);
        var inputs = new EnumMap<Plan,Varargs>(Plan.class);
        boolean scoring = name.equals("mixed") || name.equals("weight");
        try {
            for (int i=0; i<plans.length; i++) {
                Plan plan = plans[reverse ? plans.length-1-i : i];
                if (name.equals("arraylist"))
                    input.put("logic.lua", arrayList(plan == Plan.BOUND_VM || plan == Plan.BOUND_CLASS).getBytes(UTF_8));
                if (scoring) {
                    boolean typed = plan == Plan.TYPED_VM || plan == Plan.TYPED_CLASS;
                    input.put("logic.lua", (typed ? logic : logic.replace(": Int", "").replace(": Float", "")).getBytes(UTF_8));
                }
                var trial = new Trial(root, name, input, plan, owner);
                trials.put(plan, trial);
                inputs.put(plan, trial.state.withExecutionLock(arguments::get));
            }
            for (int round=-12; round<N; round++) {
                LuaValue first = null;
                for (int i=0; i<plans.length; i++) {
                    int position = Math.floorMod(round+i, plans.length);
                    Plan plan = plans[reverse ? plans.length-1-position : position];
                    var result = trials.get(plan).batch(round,repetitions,inputs.get(plan));
                    if (scoring && !(result instanceof LuaFloat)) throw new AssertionError("Expected a float: " + plan);
                    if (first == null) first = result;
                    if (!expected.equals(result.toJavaString()) || !first.raweq(result))
                        throw new AssertionError(name + " " + plan + " expected " + expected + " got " + result);
                }
            }
            var summary = new StringBuilder(name + " ns/call p50,p95");
            for (Plan plan : plans) {
                var times = trials.get(plan).times;
                Arrays.sort(times);
                summary.append(" ").append(plan).append("=").append(times[10]).append(",").append(times[19]);
            }
            Plan target = trials.containsKey(Plan.AUTO) ? Plan.AUTO : Plan.CLASS;
            System.out.println(summary + " ratio=" + (double)trials.get(Plan.VM).times[10]/trials.get(target).times[10]);
            if (trials.containsKey(Plan.GROUP)) {
                var shadow = PhoneBuild.compileComparison(root, input, "shadow", () -> false);
                if (!shadow.codeSha256().equals(trials.get(Plan.AUTO).digest))
                    throw new AssertionError("Shadow changed AUTO user code: " + shadow.report());
                System.out.println(name + " SHADOW same_digest=true " + shadow.report().replace('\n',' '));
            }
        } finally {
            for (Trial trial : trials.values()) trial.close();
        }
    }

    // Compare plain layout data after measurement. Don't retain a Lua value from a closed state.
    private static Object snapshot(LuaValue value) {
        if (value instanceof LuaTable table) {
            var copy = new HashMap<Object,Object>();
            for (var key : table.keys()) copy.put(snapshot(key), snapshot(table.rawget(key)));
            return copy;
        }
        if (value instanceof LuaInteger integer) return integer.tolong();
        if (value instanceof LuaNumber number) return number.todouble();
        if (value instanceof LuaString text) return text.toJavaString();
        if (value instanceof LuaBoolean flag) return flag.toboolean();
        throw new AssertionError("Non-literal layout value " + value.getClass());
    }

    private static final class LayoutTrial {
        final ModuleBundle bundle;
        final Plan plan;
        final long[] first = new long[N], cached = new long[N];
        LayoutTrial(File root, Map<String,byte[]> sources, Plan plan) throws Exception {
            this.plan = plan;
            long start = System.nanoTime();
            var selection = plan == Plan.VM ? ModuleSelection.VM
                    : ModuleSelection.forPage(false, true, List.of("logic.lua"));
            var image = PhoneBuild.compile(root, sources, selection, () -> false);
            long built = System.nanoTime();
            String modules = inventory(image, plan);
            if ((plan == Plan.CLASS) != (image.dex() != null)) throw new AssertionError(image.report());
            long loading = System.nanoTime();
            ClassLoader loader = AotComparison.class.getClassLoader();
            if (image.dex() != null) loader = new InMemoryDexClassLoader(ByteBuffer.wrap(image.dex()), loader);
            bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(image.assets().get("assets/" + path)), loader);
            long loaded = System.nanoTime();
            System.out.println("layout plan=" + plan + " build_us=" + (built-start)/1000
                    + " load_us=" + (loaded-loading)/1000 + " dex_bytes=" + (image.dex() == null ? 0 : image.dex().length)
                    + " modules=" + modules + " code=" + image.codeSha256());
        }

        Object run(int round) {
            var g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                var require = g.get("require").checkfunction();
                var name = LuaValue.valueOf("logic");
                long before = System.nanoTime();
                var value = g.invoke(require, name);
                long constructed = System.nanoTime();
                var repeated = g.invoke(require, name);
                long done = System.nanoTime();
                if (value.narg() != 2 || !"logic.lua".equals(value.arg(2).checkJavaString())
                        || repeated.narg() != 1 || repeated.arg1() != value.arg1())
                    throw new AssertionError("Expected a fresh layout followed by a cached table");
                if (round >= 0) {
                    first[round] = constructed-before;
                    cached[round] = done-constructed;
                }
                return g.withExecutionLock(() -> snapshot(value.arg1().checktable()));
            } finally { g.close(); }
        }

        void report() {
            Arrays.sort(first);
            Arrays.sort(cached);
            System.out.println("layout plan=" + plan + " first_p50_ns=" + first[10] + " first_p95_ns=" + first[19]
                    + " cached_p50_ns=" + cached[10] + " cached_p95_ns=" + cached[19]);
        }
    }

    private static void layout(File root, boolean reverse) throws Exception {
        var sources = Map.of("main.lua", LOAD.getBytes(UTF_8),
                "logic.lua", Files.readAllBytes(new File(root, "layout.lua").toPath()));
        var a = new LayoutTrial(root, sources, reverse ? Plan.CLASS : Plan.VM);
        var b = new LayoutTrial(root, sources, reverse ? Plan.VM : Plan.CLASS);
        for (int i=-12; i<N; i++) {
            var first = ((i & 1) == 0 ? a : b).run(i);
            var second = ((i & 1) == 0 ? b : a).run(i);
            if (!first.equals(second)) throw new AssertionError("Different layout tables");
        }
        a.report();
        b.report();
        System.out.println("layout PASS samples=" + N);
    }

    // Allocate one dense, independent input per Globals before warmup. All floating-point
    // products and partial sums are exactly representable, so no rounding tolerance is needed.
    private static Varargs numericInput(boolean integer, boolean dot) {
        int n = 999;
        var a = new LuaTable(n, 0);
        var b = dot ? new LuaTable(n, 0) : null;
        for (int i=1; i<=n; i++) {
            a.rawset(i, integer ? LuaInteger.valueOf(i) : LuaFloat.valueOf(i / 16.0));
            if (dot) b.rawset(i, LuaFloat.valueOf((1024-i) / 32.0));
        }
        return dot ? Varargs.of(a, b, LuaValue.valueOf(n)) : a;
    }

    private static void numeric(File root, boolean reverse) throws Exception {
        for (int i=0; i<3; i++) {
            int index = reverse ? 2-i : i;
            boolean integer = index == 0, dot = index == 1;
            String name = integer ? "sum" : dot ? "dot" : "squares";
            String term = integer ? "a[i]" : dot ? "a[i]*b[i]" : "a[i]*a[i]";
            String source = "return function(" + (dot ? "a,b,n" : "a") + ") local s=0 for i=1,"
                    + (dot ? "n" : "#a") + " do s=s+" + term + " end return s end";
            String expected = integer ? "499500" : dot ? "348934.5703125" : "1300130.859375";
            compare(root, "numeric-" + name, LOAD, source, false, 12, () -> numericInput(integer, dot),
                    expected, reverse, Plan.VM, Plan.CLASS);
        }
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        if (args.length > 1 && (args[1].equals("mixed") || args[1].equals("weight"))) {
            boolean weight = args[1].equals("weight");
            String score = weight ? """
                    local function score(points: Int, weight: Float) return points*weight+0.5 end
                    return function(n, weight: Float)
                        local total=0.0
                        for i=1,n do total+=score(i,weight) end
                        return total
                    end
                    """ : """
                    local function score(points: Int, weight: Float)
                        return points * weight + 0.5
                    end
                    return function(n)
                        local total = 0.0
                        for i = 1, n do total = total + score(i, 1.25) end
                        return total
                    end
                    """;
            var count = LuaValue.valueOf(500);
            compare(root, args[1], LOAD, score, false, 12,
                    () -> weight ? Varargs.of(count, LuaFloat.valueOf(1.25)) : count, "156812.5",
                    args.length > 2 && args[2].equals("reverse"), Plan.VM, Plan.CLASS, Plan.TYPED_VM, Plan.TYPED_CLASS);
            return;
        }
        if (args.length > 1 && args[1].equals("numeric")) {
            numeric(root, args.length > 2 && args[2].equals("reverse"));
            return;
        }
        if (args.length > 1 && args[1].equals("layout")) {
            layout(root, args.length > 2 && args[2].equals("reverse"));
            return;
        }
        if (args.length > 1 && args[1].equals("arrays")) {
            boolean reverse = args.length > 2 && args[2].equals("reverse");
            for (int i=0; i<2; i++) {
                boolean integer = (i == 0) != reverse;
                compare(root, integer ? "array-int" : "array-double", LOAD,
                        integer ? arrayLoop("Integer", "i*2+1") : arrayLoop("Double", "i+0.5"),
                        false, 4, LuaValue.valueOf(255), integer ? "65025" : "32512.5",
                        reverse, Plan.VM, Plan.CLASS);
            }
            return;
        }
        if (args.length > 1 && args[1].equals("pipeline")) {
            // Two statements keep this out of the independent single-store integer
            // reduction. Measure the call chain even on a loop with boxed locals.
            String chain = INC + "return function(n) local s=0 for i=1,n do "
                    + "local x=inc(inc(inc(inc(i)))) s=s+x end return s end";
            compare(root, "chain", LOAD, chain, false, 6, LuaValue.valueOf(500), "127250",
                    args.length > 2 && args[2].equals("reverse"), Plan.VM, Plan.CLASS);
            // The inner call is open. Its result feeds a typed leaf with a local
            // binding and an integer constant subtree. 2 * sum(i + 1), i = 1..500.
            String pipeline = INC + "local function scale(x) local k=1+1 return k*x end "
                    + "return function(n) local s=0 for i=1,n do s=s+scale(inc(i)) end return s end";
            compare(root, "pipeline", LOAD, pipeline, false, 6, LuaValue.valueOf(500), "251500",
                    args.length > 2 && args[2].equals("reverse"), Plan.VM, Plan.CLASS);
            return;
        }
        if (args.length > 1 && args[1].equals("arraylist")) {
            compare(root, "arraylist", LOAD, null, false, 4, LuaValue.valueOf(100), "10100",
                    args.length > 2 && args[2].equals("reverse"),
                    Plan.VM, Plan.CLASS, Plan.BOUND_VM, Plan.BOUND_CLASS);
            return;
        }
        String lookup = new String(Files.readAllBytes(new File(root,"lookup_status.lua").toPath()),UTF_8);
        boolean reverse = args.length > 1 && args[1].equals("reverse");
        compare(root, "lookup", LOAD, lookup, true, 500, LuaValue.valueOf("network"), "网络连接失败", reverse, Plan.VM, Plan.AUTO);
        compare(root, "leaf", INC+"return inc", null, false, 500, LuaValue.valueOf(40), "41", reverse, Plan.VM, Plan.AUTO);
        compare(root, "vm-loop", INC+SUM, null, false, 6, LuaValue.valueOf(500), "125750", reverse,
                Plan.VM, Plan.LEAF, Plan.GROUP, Plan.AUTO);
        compare(root, "class-loop", LOAD, INC+SUM, false, 6, LuaValue.valueOf(500), "125750", reverse, Plan.VM, Plan.AUTO);
    }
}
