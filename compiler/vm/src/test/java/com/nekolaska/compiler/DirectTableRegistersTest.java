package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaClosure;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

public class DirectTableRegistersTest {
    @Test public void directReadsUseReceiverAndKeyRegistersWithoutMoves() {
        var source = "local t={x=42,7} local k=1 return t.x,t[1],t[k],t?.x";
        var compiled = (LuaCompiler.Compiled) DirectVmBackend.compile("fields.lua", source);
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = (LuaClosure) g.loadBytes(compiled.bytecode(), "@fields.lua", "b", g).arg1();
            int reads = 0;
            for (int insn : fn.p.code) {
                int op = GET_OPCODE(insn);
                assertNotEquals(OP_MOVE, op);
                if (op == OP_GETTABLE || op == OP_GETFIELD || op == OP_GETI) {
                    assertEquals(0, GETARG_B(insn));
                    if (op == OP_GETTABLE) assertEquals(1, GETARG_C(insn));
                    reads++;
                }
            }
            assertEquals(4, reads);
            var values = g.invoke(fn, LuaValue.NONE);
            assertEquals(42L, values.arg1().tolong());
            assertEquals(7L, values.arg(2).tolong());
            assertEquals(7L, values.arg(3).tolong());
            assertEquals(42L, values.arg(4).tolong());
        } finally { g.close(); }
    }

    @Test public void nestedCallsFreezeOnlyEarlierOperands() {
        String source = """
            local t,k={a=1,b=2},'a'
            local function swap() t={a=3,b=4} return k end
            local first=t[swap()]
            local function current() k='b' return t end
            local second=current()[k]
            local n=nil
            return first,second,t[k],n?.x,current()?.a
            """;
        // The source compiler can defer reading t until after swap. The direct
        // backend snapshots the receiver before evaluating the computed key.
        var g = LuaPlatform.bareGlobals();
        try {
            var result = BackendParity.DIRECT.run(g, "aliases.lua", source);
            assertEquals(5, result.narg());
            assertEquals(1, result.arg1().tolong());
            assertEquals(4, result.arg(2).tolong());
            assertEquals(4, result.arg(3).tolong());
            assertTrue(result.arg(4).isnil());
            assertEquals(3, result.arg(5).tolong());
        } finally { g.close(); }
        BackendParity.compare("aliases.lua", source.replace("local first=t[swap()]",
                "local before=t local first=before[swap()]"), BackendParity.DIRECT);
    }

    @Test public void indexHookCanReplaceBothOperandsBeforeReturning() {
        BackendParity.compareWithHost("reentry.lua", """
            local t,k=java,'missing'
            t.replace=function() t={next=5} k='next' end
            return t[k],t[k],t.next
            """, g -> g.runGuarded(() -> {
                var table = new LuaTable();
                table.setmetatable(g.execute("return {__index=function(t,k) t.replace() return k end}").arg1());
                g.set("java", table);
            }), BackendParity.DIRECT);
    }
}
