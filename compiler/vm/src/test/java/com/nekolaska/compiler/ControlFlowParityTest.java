package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.util.Arrays;
import java.util.List;

import static com.nekolaska.compiler.BackendParity.DIRECT;
import static org.junit.Assert.*;

/** Exercise interacting control-flow edges, keeping the source VM as the oracle. */
public class ControlFlowParityTest {
    private static final BackendParity.Target DYNAMIC =
            (g, name, source) -> new DynamicClassTest.Loader().run(g, source);

    private static Varargs integers(LightTask.Event event) {
        assertTrue(event instanceof LightTask.Failed error ? error.getMessage() : "Expected completion",
                event instanceof LightTask.Done);
        var values = ((LightTask.Done) event).getValues();
        var result = new LuaValue[values.size()];
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            result[i] = value == null ? LuaValue.NIL : LuaValue.valueOf(((Long) value).longValue());
        }
        return LuaValue.varargsOf(result);
    }

    @Test(timeout = 10000) public void nestedTransfersAndShadowedInductionVariables() {
        BackendParity.compare("transfers.lua", """
                --!nelua
                local i, sum = 99, 0
                for i=1,5 do
                    if i==2 then continue elseif i==5 then break end
                    local j=0
                    while j<4 do
                        j += 1
                        if j==2 then continue end
                        if j==4 then break end
                        do
                            local i=i*10+j
                            repeat
                                local done=i%2==0
                                i += 1
                                if not done then continue end
                                sum += i
                            until done
                        end
                    end
                    sum += i
                end
                return i,sum
                """, DIRECT, DYNAMIC, (g, name, source) -> integers(LightTask.compile(source).start()));
    }

    @Test(timeout = 10000) public void closuresEscapingBreakAndContinuePreserveVarargArity() {
        BackendParity.compare("escape.lua", """
                --!nelua
                local function make(base)
                    local saved={}
                    local n=0
                    while n<4 do
                        n += 1
                        local base=base+n
                        saved[n]=function(delta,...)
                            if delta>0 then base += delta end
                            return base,...
                        end
                        if n==1 then continue end
                        if n==3 then break end
                        base += 10
                    end
                    return saved
                end
                local f=make(40)
                return f[1](2), f[2](0), f[1](0), f[3](1,nil,false,nil)
                """, DIRECT, DYNAMIC);
    }

    @Test(timeout = 10000) public void nestedAwaitResumesOnTheCorrectLoopEdge() {
        BackendParity.compareWithHost("resume.lua", """
                --!nelua
                local function read(n) return await('read',n) end
                local total=0
                for i=1,4 do
                    if i==2 then continue end
                    local n=0
                    repeat
                        n += 1
                        local done=n==3
                        if n==2 then continue end
                        total += read(i*10+n)
                        if i==3 then break end
                    until done
                end
                return total,read(5)
                """, g -> g.execute("function await(op,n) return n*2,nil end"),
                DIRECT, (g, name, source) -> {
                    var task = LightTask.compile(source);
                    var event = task.start();
                    for (long value : new long[]{11,13,31,41,43,5}) {
                        assertTrue(event instanceof LightTask.Waiting);
                        var request = (LightTask.Waiting) event;
                        assertEquals("read", request.getOperation());
                        assertEquals(List.of(value), request.getArguments());
                        event = task.resume(request, Arrays.asList(value * 2, null));
                    }
                    return integers(event);
                });
    }
}
