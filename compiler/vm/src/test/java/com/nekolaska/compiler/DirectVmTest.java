package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Status;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaClosure;
import org.luajvm.compiler.Opcodes;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class DirectVmTest {
    private static final String NAME = "direct.lua";

    private static LuaCompiler.Compiled compiled(LuaCompiler.Result result) {
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var chunk = (LuaCompiler.Compiled) result;
        assertEquals(NAME, chunk.name());
        return chunk;
    }

    // Each artifact must load independently, without the compiler's Globals or a text loader.
    private static Varargs execute(LuaCompiler.Compiled chunk) {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = (LuaFunction) g.loadBytes(chunk.bytecode(), "@" + chunk.name(), "b", g).arg1();
            return g.invoke(fn, LuaValue.NONE);
        } finally {
            g.close();
        }
    }

    private static void compare(String source) {
        BackendParity.compare(NAME, source, BackendParity.DIRECT);
    }

    private static int tailCalls(String source) {
        var chunk = compiled(DirectVmBackend.compile(NAME, source));
        var g = LuaPlatform.bareGlobals();
        try {
            var root = (LuaClosure) g.loadBytes(chunk.bytecode(), "@" + NAME, "b", g).arg1();
            int count = 0;
            for (int op : root.p.code) if (Opcodes.GET_OPCODE(op) == Opcodes.OP_TAILCALL) count++;
            return count;
        } finally { g.close(); }
    }

    @Test public void tailCallsReuseFramesOnlyWhenNoCleanupOrAdjustmentRemains() {
        String head = "local function f(...) return ... end ";
        assertEquals(1, tailCalls(head + "return f(1,nil)"));
        assertEquals(1, tailCalls("local t={} function t:m() end return t:m()"));
        assertEquals(0, tailCalls(head + "return (f())"));
        assertEquals(0, tailCalls(head + "return 1,f()"));
        assertEquals(0, tailCalls(head + "for k in f do return f() end"));
        assertEquals(0, tailCalls("--!nelua\n" + head + "defer f() return f()"));
        compare("local function f(n,...) if n==0 then return ... end return f(n-1,...) end return f(4096,1,nil,3,nil)");
        compare("local function f(x) local function read() return x end return read() end return f(17)");
    }

    @Test public void integerBoundariesAndAdjustmentsSurviveBinaryRoundTrip() {
        compare("local x = 9223372036854775807 local y = 0x8000000000000000 " +
                "return y, x + 1, y - 1, x * 2, 0xffffffffffffffff, 0x7fffFFFF, nil");
        compare("local a,b,c=1,2 a,b=b,a local d,e,f=a+b,b*a-1 return a,b,c,d,e,f,nil");
        compare("local a,b=1,2 a,a=3,4 b,a=b return a,b,false,nil");
        compare("local x=7 do local x=x+1 if x==8 then return x,nil,true,nil end end return x");
        compare("local x");
        compare("return");
    }

    @Test public void comparisonsProduceValuesAndBranchesRespectLuaTruthiness() {
        compare("local a,b=3,4 return a<b,a<=b,a>b,a>=b,a==b,a~=b,b<=b,b>=b,a==a");
        compare("local x return x==nil,false~=x,0==false,true==true");
        compare("if nil then return 1 elseif false then return 2 elseif 0 then return 3 else return 4 end");
        compare("local x=3 if x>4 then x=4 elseif x==3 then x=x*2 else x=0 end return x");
    }

    @Test(timeout = 10000) public void nestedLoopTransfersUseTheInnermostTarget() {
        compare("""
                local i, n = 0, 0
                while i < 5 do
                    i += 1
                    if i == 2 then continue end
                    local j = 0
                    while true do
                        j += 1
                        if j == 1 then continue end
                        if j > 3 then break end
                        n = n + i * j
                    end
                    if n >= 40 then break end
                end
                return i, n
                """);
    }

    @Test(timeout = 10000) public void numericForAndRepeatRestoreTheRegisterPrefix() {
        compare("local n=0 for i=7,1,-2 do if i==5 then continue end n+=i end return n");
        compare("local i=5 for i=i,2 do return i end local v=i+1 return i,v");
        compare("local n=0 for i=1,3 do for j=2,4 do n+=i*j if j==3 then break end end end return n");
        compare("local n=0 repeat n+=1 local done=n==3 if n>1 then continue end until done return n");
        compare("local n=0 for i=0.5,2,0.5 do n=n+i end return n");
    }

    @Test public void expressionsUseLuaOperatorsAndDoNotRunSkippedBranches() {
        compare("return '中' .. '文', #('a' .. 'b'), 3.5*2, 2^3, 5/2, -7//3, -7%3");
        compare("return ~1,1<<63,-1>>63,3&5,3|5,3~5,not nil,0 and 7,false or 2");
        compare("--!nelua\nlocal x=false return x ?? (nil+1), nil ?? 42, if 0 then false else 1//0");
        compare("--!nelua\nreturn when 2 case 1 then 1//0 case 2,3 then 42 default nil end");
    }

    @Test public void mixedTableWritesKeepTheOriginalReceiverAndKey() {
        compare("""
                local key = 1
                local t = {10, 20, tag = 3, [4] = 40}
                local old = t
                key, t[key], t.tag = 2, t.tag, t[key]
                t, t[key], t.tag = {tag = 7}, t.tag, t[4]
                return key, old[1], old[2], old.tag, t.tag, t[1]
                """);
        compare("local t={n=0} t.n,t['n']=3,4 return t.n");
        compare("local t={} local k={} t[k]=false return t[k], t==k, t==t");
    }

    @Test public void bareArrowParameterIsLocalAndCanBeForwardedToAnotherClosure() {
        compare("--!nelua\nlocal x=50 local make=x => y => x+y local add=make(7) return add(3),x");
    }

    @Test public void recursiveClosuresShareCellsAcrossReturnsAndShadowing() {
        compare("local function fact(n) if n<=1 then return 1 end return n*fact(n-1) end return fact(6)");
        compare("""
                local function make(n)
                    local function read() return n end
                    local function factory()
                        return function(step) n = n + step return n end
                    end
                    return read, factory()
                end
                local read, add = make(5)
                local other, inc = make(40)
                add(2)
                return read(), inc(1), add(4), read(), other()
                """);
        compare("local x=7 local f do local x=x+1 f=function() return x end end local y=90 return f(),x,y");
    }

    @Test(timeout = 10000) public void loopClosuresCloseOnFallthroughContinueAndBreak() {
        compare("""
                local out = {}
                for i = 1, 5 do
                    local x = i * 10
                    out[i] = function() return x + i end
                    if i == 2 then continue end
                    if i == 4 then break end
                end
                local reuse = 900
                return out[1](), out[2](), out[3](), out[4](), reuse
                """);
        compare("""
                local out, i = {}, 0
                while i < 3 do
                    i += 1
                    local x = i
                    out[i] = function() x += 1 return x end
                end
                return out[1](), out[2](), out[3](), out[1]()
                """);
    }

    @Test public void methodLookupPrecedesArgumentsAndEvaluatesTheReceiverOnce() {
        compare("""
                local t = {n = 0}
                function t:add(x, ...) self.n = self.n + x return self.n, ... end
                local function receiver() t.n = t.n + 1 return t end
                local function args() t.add = nil return 7, false, nil end
                return receiver():add(args())
                """);
    }

    @Test public void varargsAndCallsAdjustToFixedOpenAndDiscardedResults() {
        compare("""
                local function pack(a, ...) return a, (...), ... end
                local function values() return 1, nil, false, 4, nil end
                local a,b,c,d,e,f = values()
                return a,b,c,d,e,f,(values()),pack(9,values())
                """);
        compare("local function empty() end local a,b=empty() return a,b,(empty()),empty()");
        compare("local function id(...) return ... end return id()");
        compare("""
                local function list(...) return {11, flag = true, ...} end
                local t = list(22, nil, 44)
                return t.flag,t[1],t[2],t[3],t[4]
                """);
        compare("local function f() return 2,3 end local t={f(),(f()),f()} return t[1],t[2],t[3],t[4]");
    }

    @Test public void nestedDestructuringUsesOneSourceAndTheOuterScope() {
        compare("""
                --!nelua
                local n,x=0,8
                local function fetch(id)
                    n+=1
                    return {user={id=id,location={4,{name='ok'}}},active=false}
                end
                local {user={id=x,location=[a,{name=title}]},active} = fetch(x)
                return n,x,a,title,active
                """);
    }

    @Test public void safeCallsAndCompoundKeysEvaluateOnlyRequiredExpressions() {
        compare("""
                --!nelua
                local n=0
                local t={x=4, f=function(x) return x,false end}
                local function key() n+=1 return 'x' end
                t[key()] += 3
                local absent=nil
                local a,b=absent?.f(key())
                local c,d=t?.f(t.x)
                return n,a,b,c,d,absent?.x,t?.x
                """);
    }

    @Test public void largeTableUsesExtendedOffsetsAndAnOpenTail() {
        compare("local function tail() return 7,8 end local t={" + "1,".repeat(1100) +
                "tail()} return #t,t[1024],t[1100],t[1101],t[1102]");
    }

    @Test public void runtimeErrorRetainsItsOriginalLineAcrossLongDebugLineDeltas() {
        String source = "-- 中文😃\r\nlocal x = nil" + "\r\n".repeat(150) + "return x + 1";
        var chunk = compiled(DirectVmBackend.compile(NAME, source));
        assertEquals(Integer.valueOf(152), chunk.originalLine(152));
        assertNull(chunk.originalLine(153));
        var failure = assertThrows(LuaError.class, () -> execute(chunk));
        assertTrue(failure.getMessage(), failure.getMessage().contains(NAME + ":152:"));
    }

    @Test public void invalidAndOversizedInputsRetainTheirFailureStage() {
        var invalid = (LuaCompiler.Failure) DirectVmBackend.compile(NAME, "return missing");
        assertEquals(LuaCompiler.Stage.FRONTEND, invalid.stage());
        var limit = (LuaCompiler.Failure) DirectVmBackend.compile(NAME, " ".repeat(131073));
        assertEquals(Status.LIMIT, limit.status());
        var wide = (LuaCompiler.Failure) DirectVmBackend.compile(NAME, "return " + "1,".repeat(255) + "1");
        assertEquals(LuaCompiler.Stage.TARGET, wide.stage());
    }
}
