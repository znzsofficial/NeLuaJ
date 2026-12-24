package com.nekolaska.host;

import org.junit.After;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaValue;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class ApplicationBaseTest {
    private final Globals g = LuaTaskHost.newState();
    @After public void close() { g.close(); }

    @Test public void repeatCountsBytesAndRejectsOversizedResultsOnBothCallPaths() {
        var values = g.execute("""
                local direct = ('中'):rep(2, string.char(0))
                local ok, text = pcall(string.rep, 'a', 3, '-')
                local huge = pcall(string.rep, 'x', 9223372036854775807)
                local tooBig = pcall(function() return string.rep('中', 349526) end)
                return #direct, string.byte(direct, 4), ok, text, huge, tooBig,
                    string.rep('q', -1), string.rep('', 3, ','), #string.rep('x',1048576)
                """);
        assertEquals(7, values.arg(1).tolong());
        assertEquals(0, values.arg(2).tolong());
        assertTrue(values.arg(3).toboolean());
        assertEquals("a-a-a", values.arg(4).toJavaString());
        assertSame(LuaValue.FALSE, values.arg(5));
        assertSame(LuaValue.FALSE, values.arg(6));
        assertEquals("", values.arg(7).toJavaString());
        assertEquals(",,", values.arg(8).toJavaString());
        assertEquals(1048576, values.arg(9).tolong());
    }

    @Test public void protectionPreservesLuaObjectIdentityAndDoesNotHideHostControlFlow() {
        var values = g.execute("""
                local issue = {}
                local ok, result = pcall(function() error(issue) end)
                local success, detail = xpcall(function(v) error(v) end,
                    function(cause) return cause == issue and 'handled' end, issue)
                return ok, rawequal(result, issue), success, detail
                """);
        assertSame(LuaValue.FALSE, values.arg(1));
        assertSame(LuaValue.TRUE, values.arg(2));
        assertSame(LuaValue.FALSE, values.arg(3));
        assertEquals("handled", values.arg(4).toJavaString());
        for (String call : new String[]{"pcall(work)", "xpcall(work, function() end)"}) {
            var state = LuaTaskHost.newState();
            try {
                state.running.setInstructionProbe(() -> { throw new OwnerLuaPage.LimitExceeded(); });
                assertThrows(OwnerLuaPage.LimitExceeded.class, () -> state.execute(
                        "local function work() local n=0 for i=1,5000 do n=n+i end end return " + call));
            } finally { state.close(); }
        }
    }

    @Test public void onlyExplicitNilRemovesFieldsOrMetatables() {
        for (String invalid : new String[]{"rawset(t, 'n')", "rawget(t)", "rawequal(nil)",
                "setmetatable(t)", "getmetatable()", "xpcall(function() end, nil)"}) {
            var result = g.execute("local t = {n = 1} local ok = pcall(function() " + invalid + " end) return ok,t.n");
            assertSame(invalid, LuaValue.FALSE, result.arg(1));
            assertEquals(1, result.arg(2).tolong());
        }
        assertTrue(g.execute("local t = {n=2} rawset(t,'n',nil) return rawget(t,'n') == nil").arg1().toboolean());
    }

    @Test public void neitherJavaDispatchTablesNorRestrictedDebuggerCapabilitiesLeak() {
        g.runGuarded(() -> g.set("hostObject", Coercion.toLua(g, new StringBuilder())));
        assertTrue(g.execute("""
                return getmetatable(hostObject) == nil and load == nil and debug == nil and
                    io == nil and package == nil and string.dump == nil
                """).arg1().toboolean());
        var isolated = LuaPlatform.bareGlobals();
        try {
            isolated.runGuarded(() -> ApplicationLibraries.install(isolated));
            assertTrue(isolated.execute("""
                    return pcall == nil and xpcall == nil and rawset == nil and setmetatable == nil and
                        getmetatable == nil and string.rep == nil
                    """).arg1().toboolean());
        } finally { isolated.close(); }
    }
}
