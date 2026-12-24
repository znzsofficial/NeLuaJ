package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.lib.BaseLib;
import org.luajvm.vm.LuaPlatform;
import static org.junit.Assert.*;

public class DirectVmIteratorTest {
    private static final String NAME = "iter.lua";

    private static Varargs run(LuaCompiler.Result result, int closes) {
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                new BaseLib().installIterators(g);
                var guard = new LuaTable();
                guard.set("count", LuaInteger.valueOf(0L));
                guard.setmetatable(g.execute("return {__close=function(t) t.count=t.count+1 end}").arg1());
                g.set("ui", guard);
            });
            var bytes = ((LuaCompiler.Compiled) result).bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@" + NAME, "b", g).arg1();
            var values = g.invoke(fn, LuaValue.NONE);
            assertEquals(closes, g.get("ui").get("count").tolong());
            return values;
        } finally { g.close(); }
    }

    private static void compare(String code, int closes) {
        var expected = run(LuaCompiler.compile(NAME, code, Dialect.APPLICATION), closes);
        var actual = run(DirectVmBackend.compile(NAME, code), closes);
        assertEquals(code, expected.narg(), actual.narg());
        for (int i = 1; i <= actual.narg(); i++) assertEquals(code, expected.arg(i), actual.arg(i));
    }

    @Test public void iteratorsAdjustInputAndResultLists() {
        compare("""
                local total = 0
                for k,v in ipairs({1,2,3}) do
                    if k == 2 then continue end
                    for _,n in pairs({a=2,b=3}) do total += n*v end
                end
                for _,v in next, {key=7} do total += v end
                return total
                """, 0);
        compare("""
                local function iter(limit,i)
                    if i < limit then return i+1, i*10, nil, 42 end
                end
                local function init() return 3,0,ui end
                local seen = {}
                for i,v,x,y,z in iter,init() do
                    seen[i]=function() return i,v,x,y,z end
                    if i == 1 then continue end
                    v = v+1
                    if i == 3 then break end
                end
                return ui.count,seen[1](),seen[2](),seen[3]()
                """, 1);
    }

    @Test public void closeOnceOnExhaustionBreakAndReturn() {
        var prefix = "local function iter(s,i) if i<s then return i+1 end end ";
        compare(prefix + "for i in iter,0,0,ui do return i end return ui.count", 1);
        compare(prefix + "for i in iter,2,0,ui do continue end return ui.count", 1);
        compare(prefix + "for i in iter,2,0,ui do break end return ui.count", 1);
        compare(prefix + "for i in iter,2,0,ui do for j in iter,3,0,ui do return i,j,nil end end", 2);
        var invalid = DirectVmBackend.compile(NAME, prefix + "for i in iter,0,0,42 do end");
        assertThrows(LuaError.class, () -> run(invalid, 0));
    }
}
