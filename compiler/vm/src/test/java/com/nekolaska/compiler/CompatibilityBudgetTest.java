package com.nekolaska.compiler;

import com.nekolaska.compiler.LuaCompiler.Stage;
import com.nekolaska.editor.LuaLocalLowering;
import com.nekolaska.editor.LuaLocalLowering.Status;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaPlatform;

import static com.nekolaska.editor.LuaLocalLowering.Dialect.APPLICATION;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class CompatibilityBudgetTest {
    private static final String NAME = "budget.lua";
    private static final String NORMAL = "local x: Int? = nil\r\nreturn x ?? 7, nil\r\n--";
    private static final String NEAR = padded(131060);
    private static final String OVER = padded(131073);

    private static String padded(int bytes) {
        return NORMAL + "a".repeat(bytes - NORMAL.getBytes(UTF_8).length);
    }

    @Test public void bindingUsesOnlyTheOriginalInputBudget() {
        for (String source : new String[]{NORMAL, NEAR, OVER}) {
            var expected = source.equals(OVER) ? Status.LIMIT : Status.OK;
            var prepared = Preparation.prepare(source, APPLICATION);
            assertEquals(expected, prepared.getStatus());
            if (expected == Status.OK) {
                assertTrue(prepared.getInput() instanceof CompilerInput.Locals);
                assertEquals(source, prepared.getInput().getSource());
            } else assertNull(prepared.getInput());
            var checked = LuaLocalLowering.INSTANCE.check(source, APPLICATION, null);
            assertEquals(expected, checked.getStatus());
            assertNull(checked.getCode());
        }
    }

    @Test public void directVmRunsBothLegalInputs() {
        for (String source : new String[]{NORMAL, NEAR}) {
            var g = LuaPlatform.bareGlobals();
            try { assertTuple(BackendParity.DIRECT.run(g, NAME, source)); }
            finally { g.close(); }
        }
        assertLimit(Stage.FRONTEND, DirectVmBackend.compile(NAME, OVER));
    }

    @Test public void dynamicClassRunsBothLegalInputs() {
        for (String source : new String[]{NORMAL, NEAR}) {
            var g = LuaPlatform.bareGlobals();
            try { assertTuple(new DynamicClassTest.Loader().run(g, source)); }
            finally { g.close(); }
        }
        assertLimit(Stage.FRONTEND, JvmClassBackend.compileDynamic(NAME, OVER));
    }

    @Test public void loweringChecksTheExpandedTextBudget() {
        var normal = LuaLocalLowering.INSTANCE.lower(NORMAL, APPLICATION);
        assertEquals(Status.OK, normal.getStatus());
        assertFalse(normal.getCode().contains("??"));
        assertEquals(Integer.valueOf(2), normal.originalLine(2));
        for (String source : new String[]{NEAR, OVER}) {
            var lowered = LuaLocalLowering.INSTANCE.lower(source, APPLICATION);
            assertEquals(Status.LIMIT, lowered.getStatus());
            assertNull(lowered.getCode());
        }
    }

    @Test public void compatibilityCompilerDistinguishesOutputAndInputLimits() {
        var result = LuaCompiler.compile(NAME, NORMAL, APPLICATION);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var chunk = (LuaCompiler.Compiled) result;
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = (LuaFunction) g.loadBytes(chunk.bytecode(), "@" + NAME, "b", g).arg1();
            assertTuple(g.invoke(fn, LuaValue.NONE));
        } finally { g.close(); }
        assertLimit(Stage.TARGET, LuaCompiler.compile(NAME, NEAR, APPLICATION));
        assertLimit(Stage.FRONTEND, LuaCompiler.compile(NAME, OVER, APPLICATION));
    }

    private static void assertTuple(Varargs values) {
        assertEquals(2, values.narg());
        assertEquals(LuaValue.valueOf(7), values.arg1());
        assertTrue(values.arg(2).isnil());
    }

    private static void assertLimit(Stage stage, LuaCompiler.Result result) {
        assertTrue(result.toString(), result instanceof LuaCompiler.Failure);
        var failure = (LuaCompiler.Failure) result;
        assertEquals(stage, failure.stage());
        assertEquals(Status.LIMIT, failure.status());
        assertNull(failure.generatedLine());
        assertNull(failure.originalLine());
    }
}
