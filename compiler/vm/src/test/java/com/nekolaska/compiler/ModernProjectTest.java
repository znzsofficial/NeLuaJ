package com.nekolaska.compiler;

import java.util.Map;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import static org.junit.Assert.*;

public class ModernProjectTest {
    @Test public void compiledNullSafetyIsLazyAndPreservesFalse() {
        String source = """
                --!nelua
                local hits: number = 0
                local function read(value: table?)
                    hits += 1
                    return value
                end
                local a = read({x=false})?.x ?? read(nil)
                local b = read(nil)?.x ?? 42
                return a, b, hits
                """;
        var result = ApplicationCompiler.compile(Map.of("main.lua", source));
        assertTrue(result.diagnostics().toString(), result.ok());
        var g = LuaPlatform.bareGlobals();
        try {
            var bytes = result.artifacts().get("main.lua").bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@main.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(3, out.narg());
            assertTrue(out.arg1().isboolean());
            assertFalse(out.arg1().toboolean());
            assertEquals(42, out.arg(2).tolong());
            assertEquals(2, out.arg(3).tolong());
        } finally { g.close(); }
    }

    @Test public void originalCoordinatesAfterGeneratedClosures() {
        String source = "--!nelua\nlocal t: table? = nil\nlocal v = t?.x ?? 1\nawait('tick')\nreturn v";
        var result = ApplicationCompiler.compile(Map.of("main.lua", source));
        assertTrue(result.diagnostics().toString(), result.ok());
        var site = result.reports().getFirst().suspensions().getFirst();
        var frame = result.reports().getFirst().frames().getFirst();
        assertEquals(-1, frame.functionOffset());
        assertEquals(java.util.List.of(site.offset()), frame.offsets());
        assertEquals(1, frame.capacity());
        assertEquals(source.indexOf("await"), site.offset());
        assertTrue(site.locals().contains(source.indexOf("v =")));
        var plain = source.substring(source.indexOf('\n') + 1);
        var unmarked = ApplicationCompiler.compile(Map.of("main.lua", plain));
        assertTrue(unmarked.diagnostics().toString(), unmarked.ok());
        assertEquals(plain.indexOf("await"), unmarked.reports().getFirst().suspensions().getFirst().offset());
    }

    @Test public void mismatchedDeclarationRejectsWholeSnapshot() {
        var result = ApplicationCompiler.compile(Map.of("main.lua", "return 1",
                "other.lua", "--!nelua\r\n---@type number\r\nlocal n: string = 42"));
        assertFalse(result.ok());
        assertTrue(result.artifacts().isEmpty());
        assertEquals("NELUA", result.diagnostics().getFirst().status());
        assertEquals(3, result.diagnostics().getFirst().originalLine().intValue());
    }
}
