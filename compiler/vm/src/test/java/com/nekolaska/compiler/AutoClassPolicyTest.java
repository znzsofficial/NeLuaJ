package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaUserdata;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class AutoClassPolicyTest {
    private static CompilerInput.Locals bind(String source) {
        var input = Preparation.prepare(source, Dialect.APPLICATION).getInput();
        assertTrue(source, input instanceof CompilerInput.Locals);
        return (CompilerInput.Locals) input;
    }

    @Test public void selectedFunctionsEmitFromTheSameBoundTree() {
        for (String source : new String[] {
                "return function(n) if n > 4 then return n * 4 end return 0 end",
                "return function(name) if name == '' then return 'required' end return 'ok' end",
                "local function check(n) local score = n * 4 + 1 - 2 " +
                        "if score <= -1 then return false, '重试' else return true, nil end end return check"
        }) {
            var input = bind(source);
            assertNull(AutoClassPolicy.rejection(input));
            assertTrue(PhoneClassCompiler.emit("check.lua", input).bytecode().length > 0);
        }
    }

    @Test public void evenUnreachableSuspensionsHaveLocations() {
        String prefix = "return function(f)\r\n if false then\r\n  ";
        String suffix = "\n end return true end";
        String reason = AutoClassPolicy.rejection(bind(prefix + "return await('tick')" + suffix));
        assertNotNull(reason);
        assertTrue(reason, reason.contains("第 3 行") && reason.contains("挂起"));
    }

    @Test public void unverifiedSemanticsStayOnVm() {
        for (String source : new String[] {
                "--!nelua\nlocal async function f() return 1 end return f",
                "return function() return ui end",
                "return function() return '" + "字".repeat(8000) + "' end",
                "return function() return " + "1,".repeat(128) + "1 end",
                "return function() return activity end",
                "return function(n) defer print(n) return n end"
        }) assertNotNull(source, AutoClassPolicy.rejection(bind(source)));
    }

    @Test public void loopsClosuresTablesAndMultipleReturnsEligibleForClass() {
        for (String source : new String[] {
                "return function(t) for k,v in pairs(t) do return v end end",
                "return function() return require('other') end",
                "return function() return string.rep('x', 4) end",
                "local function make(n) return function() n+=1 return n end end return make(2)",
                "return function(n) local t={a=1} for i=1,n do t.a+=i end return t.a end",
                "return function(s) local n=0 while n<#s do n+=1 end return n,s end",
                "return function(...) return ... end",
                "return function(a,b) if a==b then return true,nil else return false,'retry' end end",
                "local x=1 return function() return x end"
        }) assertNull(source, AutoClassPolicy.rejection(bind(source)));
    }

    @Test public void selectionIgnoresSourceKeywords() {
        assertNull(AutoClassPolicy.rejection(bind("-- await()\nreturn function() return 'require()' end")));
    }

    @Test public void tableKeysAndFunctionLimitsMatchTheEmitterBeforeSelection() {
        for (String source : new String[] {
                "return {[1]='first', 'second'}",
                "return {'first', [1]='second'}",
                "local f=async function() end return f"
        }) assertNotNull(source, AutoClassPolicy.rejection(bind(source)));
        String fields = "function() end,".repeat(ClassCapabilities.MAX_FUNCTIONS);
        assertNull(AutoClassPolicy.rejection(bind("return {" + fields + "}")));
        assertNotNull(AutoClassPolicy.rejection(bind("return {" + fields + "function() end}")));

        String source = "local key='id' return {[key]=1, id=2}";
        assertNull(AutoClassPolicy.rejection(bind(source)));
        var g = LuaPlatform.bareGlobals();
        try {
            assertEquals(2, new DynamicClassTest.Loader().run(g, source).arg1().get("id").tolong());
        } finally { g.close(); }
    }

    @Test public void nestedNumericKernelCanCompileOffOwnerOnly() {
        String source = """
                return function(config)
                    local scale = config.scale
                    local function adjust(x) return math.abs(x) * scale end
                    local function transform(rows)
                        local out = {}
                        for i=1,#rows do
                            out[i] = {}
                            for j=1,#rows[i] do
                                out[i][j] = adjust(rows[i][j])
                            end
                        end
                        return out
                    end
                    return transform
                end
                """;
        var input = bind(source);
        assertNull(AutoClassPolicy.rejection(input));
        assertNotNull(AutoClassPolicy.ownerRejection(input));
        var g = LuaPlatform.standardGlobals();
        try {
            var factory = new DynamicClassTest.Loader().run(g, source).arg1().checkfunction();
            var config = g.execute("return {scale=3}").arg1();
            var transform = g.invoke(factory, config).arg1().checkfunction();
            var rows = g.execute("return {{1}, {-2, -4}}").arg1();
            assertEquals(12, g.invoke(transform, rows).arg1().get(2).get(2).tolong());
        } finally { g.close(); }
    }

    @Test public void ownerValidatorComparesOnlyAgainstBoundedScalars() {
        String validator = """
                return function(name)
                    local empty = name == ""
                    if empty then return "Required" end
                    return "Accepted"
                end
                """;
        assertNull(AutoClassPolicy.ownerRejection(bind(validator)));
        assertNull(AutoClassPolicy.ownerRejection(bind("local function valid(x) return nil ~= x end return valid")));
        var g = LuaPlatform.bareGlobals();
        try {
            var check = new DynamicClassTest.Loader().run(g, validator).arg1().checkfunction();
            g.runGuarded(() -> {
                assertEquals("Required", g.invoke(check, LuaValue.valueOf("")).arg1().checkJavaString());
                var table = new LuaTable();
                table.setmetatable(g.execute("return {__eq=function() error('unexpected') end}").arg1());
                var userdata = new LuaUserdata(new Object() {
                    @Override public boolean equals(Object other) { throw new AssertionError("Java equality"); }
                });
                for (var input : new LuaValue[]{table, userdata, LuaValue.valueOf("x".repeat(100_000))})
                    assertEquals("Accepted", g.invoke(check, input).arg1().checkJavaString());
            });
        } finally { g.close(); }
    }

    @Test public void ownerRejectsUnboundedWorkAndUnknownOperandsEvenInDeadBranches() {
        for (String body : new String[]{
                "return a == b", "return a ~= a", "return a < 1", "return a + 1", "return -a",
                "if false then return a * 4 end return 0", "return a", "local alias=a return alias == ''",
                "return not a", "return a == '" + "字".repeat(22) + "'",
                "return 1,2,3,4,5", "local j,k,l,m,n return true", "if false then " + "local x=0 ".repeat(32) + "end"
        }) {
            var input = bind("return function(a,b) " + body + " end");
            assertNull(body, AutoClassPolicy.rejection(input));
            assertNotNull(body, AutoClassPolicy.ownerRejection(input));
        }
        assertNotNull(AutoClassPolicy.ownerRejection(bind("return function(a,b,c,d,e) return true end")));
        assertNotNull(AutoClassPolicy.ownerRejection(bind("return function(f) return f() end")));
        assertNotNull(AutoClassPolicy.ownerRejection(bind("return function() return await('tick') end")));
    }
}
