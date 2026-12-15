import com.nekolaska.editor.LuaLocalLowering;
import com.nekolaska.editor.RuntimeSamples;
import org.luaj.lib.jse.JsePlatform;
import org.luajvm.LuaStandard;
import org.luajvm.core.LuaFunction;
import org.luajvm.vm.LuaCall;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Fixed fixtures only. No project paths, external scripts or automatic engine fallback. */
public final class RuntimeProbe {
    public static final class Target {
        public String pick(int value) { return "int " + value; }
        public String pick(long value) { return "long " + value; }
    }
    private enum Engine { LEGACY, CORE }
    private enum Stage { LOAD, RUN, OK }
    private record Outcome(Stage stage, String detail) {}

    private static Outcome run(Engine engine, String id, String source) {
        var input = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
        var name = "@" + id + ".lua";
        var values = new StringJoiner(",");
        var stage = Stage.LOAD;
        try {
            if (engine == Engine.LEGACY) {
                var g = JsePlatform.standardGlobals();
                var fn = g.load(input, name, "t", g);
                stage = Stage.RUN;
                var out = fn.invoke();
                for (int i = 1; i <= out.narg(); i++) {
                    var v = out.arg(i);
                    values.add(v.typename() + "=" + v.tojstring().replace("\u0001", "\\u0001"));
                }
            } else {
                var g = LuaStandard.standardGlobalsWithJava();
                try {
                    var fn = g.load(input, name, "t", g).arg(1);
                    if (!(fn instanceof LuaFunction)) throw new AssertionError("Expected function");
                    stage = Stage.RUN;
                    var out = LuaCall.callLua(fn);
                    for (int i = 1; i <= out.narg(); i++) {
                        var v = out.arg(i);
                        values.add(v.typeName() + "=" + v.toJavaString());
                    }
                } finally {
                    g.close();
                }
            }
            return new Outcome(Stage.OK, values.toString());
        } catch (org.luaj.LuaError | org.luajvm.core.LuaError e) {
            return new Outcome(stage, e.toString().lines().findFirst().orElseThrow());
        }
    }

    private static void check(boolean ok, String id) {
        if (!ok) throw new AssertionError(id);
    }

    private static void standard(String id, String source, String expected) {
        for (var engine : Engine.values()) {
            var result = run(engine, id, source);
            System.out.println(id + " " + engine + " " + result);
            check(result.equals(new Outcome(Stage.OK, expected)), id);
        }
    }

    private static void extension(String id, String source, String expected) {
        var lowered = LuaLocalLowering.INSTANCE.lower(source);
        System.out.println(id + " frontend=" + lowered.getStatus());
        check(lowered.getCode() != null, id);
        var old = run(Engine.LEGACY, id, source);
        var raw = run(Engine.CORE, id, source);
        var generated = run(Engine.CORE, id, lowered.getCode());
        System.out.println(id + " legacy=" + old + " raw=" + raw + " generated=" + generated);
        check(raw.stage == Stage.LOAD, id);
        if (expected != null) {
            check(old.equals(new Outcome(Stage.OK, expected)) && old.equals(generated), id);
        } else {
            check(old.stage == Stage.RUN && generated.stage == Stage.RUN, id);
            var line = Pattern.compile(Pattern.quote(id + ".lua") + ":(\\d+):").matcher(generated.detail);
            check(line.find() && Integer.valueOf(3).equals(lowered.originalLine(Integer.parseInt(line.group(1)))), id);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("without-cache")) {
            bridge(true);
            return;
        }
        System.out.println("legacy=" + org.luaj.Globals.class.getProtectionDomain().getCodeSource());
        System.out.println("bridge=" + JsePlatform.class.getProtectionDomain().getCodeSource());
        standard("shadow", "local x = 4 local x = x + 1 return x", "number=5");
        standard("nil", "return 1, nil, 3, nil", "number=1,nil=nil,number=3,nil=nil");
        standard("order", "local s='' local function f(n) s=s..n return n end local x=f(1)+f(2) return x,s",
                "number=3,string=12");
        extension("add", "local x = 2 x += 3 * 4 return x", "number=14");
        extension("matrix", "local seed=1\n" + RuntimeSamples.ADD + "\nreturn seed", "number=3");
        extension("scope", "local x = 1 do local x = 4 x += 2 end return x", "number=1");
        extension("fault", "-- 中文😃\r\nlocal x = nil\r\nx += 1", null);
        standard("async", Files.readString(Path.of("tests/runtime/async.lua")), "boolean=true");
        bridge(false);
    }

    private static void bridge(boolean withoutCache) {
        System.out.println("bypass overload cache=" + withoutCache);
        var setup = "local b=luajava.newInstance('java.lang.StringBuilder'); ";
        for (var engine : Engine.values()) {
            if (withoutCache && engine == Engine.LEGACY) continue;
            var syntax = run(engine, "bridge", setup +
                    "local m=b.append; return pcall(function() b.append('d') end), " +
                    "pcall(function() b:append('c') end), pcall(function() m('m') end), b.toString()");
            System.out.println(engine + " dot,colon,detached,content=" + syntax);
            check(syntax.stage == Stage.OK && syntax.detail.endsWith(engine == Engine.CORE ? "=dcm" : "=dm"), "bridge");
            for (var calls : new String[]{"", "b.append(1); "}) {
                var code = calls + "b.append(4294967297); return b.toString()";
                var result = run(engine, "overload", setup + code);
                System.out.println(engine + " " + code + " " + result);
                check(result.stage == Stage.OK, code);
            }
            var target = "local t=luajava.newInstance('RuntimeProbe$Target'); ";
            for (var code : new String[]{"return t.pick(4294967297)", "return t.pick(1),t.pick(4294967297)"}) {
                var result = run(engine, "target", target + code);
                System.out.println(engine + " " + code + " " + result);
                boolean truncated = engine == Engine.CORE && !withoutCache && code.contains("pick(1)");
                check(result.stage == Stage.OK && result.detail.endsWith(truncated ? "int 1" : "long 4294967297"), code);
                if (truncated) System.out.println("BLOCKER: warm overload truncates long to int");
            }
        }
    }
}
