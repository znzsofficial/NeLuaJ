package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.lib.ApplicationLibraries;

public class DynamicClassIteratorTest {
    private static void compare(String source) {
        BackendParity.compareWithHost("iterator.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)), BackendParity.DIRECT,
                (globals, name, code) -> new DynamicClassTest.Loader().run(globals, code));
    }

    @Test(timeout = 10000) public void standardIteratorsRespectContinueAndInnerBreak() {
        compare("""
                local sum,keys=0,0
                for i,v in ipairs({3,false,7}) do
                    if i==2 then continue end
                    for k,n in pairs({a=2,b=5}) do
                        sum+=v*n
                        if k=='b' then keys+=i end
                    end
                    for k,n in next,{only=4} do sum+=n break end
                end
                return sum,keys
                """);
    }

    @Test public void iteratorIdentityIsLocalToEachExecutionEnvironment() {
        for (int i = 0; i < 3; i++) compare("""
                local first = ipairs({})
                assert(first == ipairs({}))
                for index, value in ipairs({17}) do return index, value end
                """);
    }

    @Test public void customPairsKeepsItsOwnIteratorAndState() {
        compare("""
                local t = setmetatable({}, {__pairs = function(self)
                    return next, {x=4, y=5}, nil
                end})
                local n = 0
                for k,v in pairs(t) do n += v end
                assert(n == 9)
                return n
                """);
    }

    @Test(timeout = 10000) public void onlyNilStopsIterationAndShortResultsClearPreviousValues() {
        compare("""
                local calls,headers=0,''
                local function step(state,key)
                    calls+=1
                    assert(calls<=3)
                    if key==0 then return false,state,nil,42,'discard' end
                    if key==false then return 1 end
                    return nil,'stop'
                end
                local function first() headers=headers..'a' return step,99 end
                local function tail() headers=headers..'b' return 8,0,false,99 end
                local seen={}
                for k,v,x,y in first(),tail() do
                    seen[k]=function() return k,v,x,y end
                    if k==false then continue end
                end
                local a,b,c,d=seen[false]()
                return headers,calls,a,b,c,d,seen[1]()
                """);
    }

    @Test(timeout = 10000) public void escapedClosuresShareEachIterationsOwnMutableValue() {
        compare("""
                local function make(offset)
                    local read,add={},{}
                    for i,v in ipairs({10,20,30}) do
                        read[i]=function() return i,v end
                        add[i]=function(n) v+=n end
                        if i==2 then continue end
                        v+=offset
                    end
                    return function(i,n) add[i](n) return read[i]() end
                end
                local f=make(5)
                local a,b=f(2,1)
                local c,d=f(1,2)
                local e,h=f(3,3)
                return a,b,c,d,e,h,f(2,4)
                """);
    }

    private static final String GUARDED = """
            local trace=''
            local function guard(tag)
                return setmetatable({tag=tag},{__close=function(self,err)
                    trace=trace..self.tag
                    if err~=nil then trace=trace..'!' end
                end})
            end
            local function step(limit,i)
                if i<limit then return i+1 end
            end
            local function range(tag,limit) return step,limit,0,guard(tag) end
            """;

    @Test(timeout = 10000) public void exhaustionAndBreakCloseOnlyTheLeavingLoop() {
        compare(GUARDED + """
                for i in range('E',0) do assert(false) end
                for i in range('O',3) do
                    if i==2 then continue end
                    for j in range('I',2) do break end
                    trace=trace..i
                end
                assert(trace=='EI1I3O')
                return trace
                """);
    }

    @Test(timeout = 10000) public void nestedReturnEvaluatesValuesBeforeClosingInReverseOrder() {
        compare(GUARDED + """
                local function run()
                    for i in range('O',2) do
                        for j in range('I',2) do
                            return trace,function() return i,j,nil end
                        end
                    end
                end
                local before,read=run()
                assert(before=='' and trace=='IO')
                return before,trace,read()
                """);
    }

    @Test public void closeErrorReplacesThePendingReturnAndReachesTheOuterGuardOnce() {
        compare(GUARDED + """
                local inner = setmetatable({}, {__close=function()
                    trace=trace..'I'
                    assert(false,'close failed')
                end})
                local function run()
                    for i in range('O',1) do
                        for j in step,1,0,inner do return 42 end
                    end
                end
                local ok=pcall(run)
                assert(not ok and trace=='IO!')
                return ok,trace
                """);
    }

    @Test(timeout = 10000) public void iteratorAndBodyFailuresCloseBothGuardsExactlyOnce() {
        compare(GUARDED + """
                local function run(failInStep)
                    local function inner(s,k)
                        assert(not failInStep,'step')
                        return step(s,k)
                    end
                    for i in range('O',1) do
                        for j in inner,1,0,guard('I') do assert(false,'body') end
                    end
                end
                local a=pcall(run,true)
                assert(not a and trace=='I!O!')
                local b=pcall(run,false)
                assert(not b and trace=='I!O!I!O!')
                return a,b,trace
                """);
    }

    @Test(timeout = 10000) public void invalidFourthValueFailsBeforeFirstCallAndUnwindsOuterLoop() {
        compare(GUARDED + """
                local calls=0
                local function empty() calls+=1 end
                local function run(value)
                    for i in range('O',1) do
                        for j in empty,nil,nil,value do end
                    end
                end
                local a=pcall(run,42)
                local b=pcall(run,{})
                assert(not a and not b and calls==0 and trace=='O!O!')
                run(false)
                run(nil)
                assert(calls==2 and trace=='O!O!OO')
                return a,b,calls,trace
                """);
    }
}
