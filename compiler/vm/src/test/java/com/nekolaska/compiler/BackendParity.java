package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;
import java.util.function.Consumer;

import static org.junit.Assert.*;

/** Compare primitive tuples under fresh, independent states. A Class backend
 * can supply an additional Target without depending on the VM chunk loader. */
final class BackendParity {
    private BackendParity() {}

    interface Target { Varargs run(Globals globals, String name, String source); }

    static final Target DIRECT = (g, name, code) -> invoke(g, DirectVmBackend.compile(name, code));
    private static final Target SOURCE = (g, name, code) ->
            invoke(g, LuaCompiler.compile(name, code, Dialect.APPLICATION));

    private static Varargs invoke(Globals g, LuaCompiler.Result result) {
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var chunk = (LuaCompiler.Compiled) result;
        var fn = (LuaFunction) g.loadBytes(chunk.bytecode(), "@" + chunk.name(), "b", g).arg1();
        return g.invoke(fn, LuaValue.NONE);
    }

    private static Varargs evaluate(Target target, String name, String source, Consumer<Globals> setup) {
        var g = LuaPlatform.bareGlobals();
        try {
            setup.accept(g);
            return target.run(g, name, source);
        }
        finally { g.close(); }
    }

    static void compare(String name, String source, Target... targets) {
        compareWithHost(name, source, g -> {}, targets);
    }

    static void compareWithHost(String name, String source, Consumer<Globals> setup, Target... targets) {
        var expected = evaluate(SOURCE, name, source, setup);
        for (var target : targets) compareTuple(source, expected, evaluate(target, name, source, setup));
    }

    private static void compareTuple(String source, Varargs expected, Varargs actual) {
        assertEquals(source, expected.narg(), actual.narg());
        for (int i = 1; i <= expected.narg(); i++) {
            var left = expected.arg(i);
            var right = actual.arg(i);
            assertEquals(source, left.getClass(), right.getClass());
            if (left instanceof LuaFloat)
                assertEquals(source, Double.doubleToLongBits(left.todouble()), Double.doubleToLongBits(right.todouble()));
            else assertEquals(source, left, right);
        }
    }
}
