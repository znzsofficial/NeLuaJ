package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.LuaDebug;
import org.luajvm.core.Prototype;
import org.luajvm.vm.LuaChunk;

import static org.junit.Assert.*;

public class DirectDebugTest {
    private static int first(Prototype p, int line) {
        for (int pc = 0; pc < p.sizecode; pc++)
            if (LuaDebug.getFuncLinePub(p, pc) == line) return pc;
        throw new AssertionError("No instruction on line " + line);
    }

    private static void locals(Prototype p, int line, String... names) {
        int pc = first(p, line);
        for (int i = 0; i < names.length; i++)
            assertEquals("line " + line + ", register " + i, names[i], LuaDebug.getLocalName(p, i + 1, pc));
        assertNull(LuaDebug.getLocalName(p, names.length + 1, pc));
    }

    private static void sameInstructions(Prototype debug, Prototype regular) {
        assertArrayEquals(regular.code, debug.code);
        assertArrayEquals(regular.lineinfo, debug.lineinfo);
        assertEquals(regular.maxstacksize, debug.maxstacksize);
        assertEquals(0, regular.sizelocvars);
        assertEquals(regular.sizep, debug.sizep);
        for (int i = 0; i < regular.sizep; i++) sameInstructions(debug.p[i], regular.p[i]);
    }

    @Test public void fullSourceNamesAndLocalLifetimesSurviveDumpOnlyInDebug() {
        String path = "modules/" + "name".repeat(18) + ".lua";
        String source = """
                -- 😃
                local bias: Int = 3
                local function add(n)
                    local x = n + bias
                    do
                        local x = x * 2
                        print(x)
                    end
                    local finalValue = x
                    return finalValue
                end
                return add(1)
                """.replace("\n", "\r\n");
        var top = LuaChunk.undump(DirectBytecode.compileDebug(path, source));
        var fn = top.p[0];
        assertEquals("@" + path, fn.source.toJavaString());
        assertEquals("bias", fn.upvalues[1].name.toJavaString());
        locals(top, 3, "bias");
        locals(top, 12, "bias", "add");
        locals(fn, 4, "n");
        locals(fn, 6, "n", "x");
        locals(fn, 7, "n", "x", "x");
        locals(fn, 9, "n", "x");
        locals(fn, 10, "n", "x", "finalValue");
        var input = (CompilerInput.Locals) Preparation.prepare(source, Dialect.APPLICATION).getInput();
        var ordinary = LuaChunk.undump(DirectBytecode.INSTANCE.emit(path, input));
        sameInstructions(top, ordinary);
        assertTrue(ordinary.p[0].upvalues[1].name.toJavaString().startsWith("local@"));
    }

    @Test public void hiddenControlRegistersDoNotShiftUserSlots() {
        var fn = LuaChunk.undump(DirectBytecode.compileDebug("main.lua", """
                local t = {}
                function t:run(values)
                    for i=1,3 do
                        local x = values[i]
                        print(x)
                    end
                    for k,v in pairs(values) do
                        print(k,v)
                    end
                    return self
                end
                return t
                """)).p[0];
        locals(fn, 5, "self", "values", "(internal)", "(internal)", "i", "x");
        locals(fn, 8, "self", "values", "(internal)", "(internal)", "(internal)", "k", "v");
        locals(fn, 10, "self", "values");
    }

    @Test public void aliasAndImportNamesComeFromOriginalBindings() {
        var proto = LuaChunk.undump(DirectBytecode.compileDebug("main.lua", """
                import "java.util.Date"
                import "java.util.ArrayList" as Items
                return Date, Items
                """));
        locals(proto, 3, "Date", "Items");
        var error = assertThrows(DirectBytecode.Rejected.class,
                () -> DirectBytecode.compileDebug("main.lua", "local x=1\nreturn missing"));
        assertEquals(2, error.getLine());
    }
}
