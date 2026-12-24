package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;
import org.luajvm.vm.NumericFor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class FloatingReductionTest {
    private static final String SCORE = """
            local function score(points: Int, weight: Float)
                local adjusted = points + 1
                return adjusted * weight
            end
            """;

    private static void compare(String source) {
        BackendParity.compareWithHost("scores.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)), BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }

    private static void assertDirectAdd(String source) {
        var reader = new ClassReader(PhoneClassCompiler.compile("scores.lua", source).bytecode()) {
            int instruction;

            @Override protected void readBytecodeInstructionOffset(int offset) {
                instruction++;
            }
        };
        var visitor = new ClassVisitor(ASM9) {
            boolean found;

            @Override public MethodVisitor visitMethod(int access, String name, String desc,
                                                       String signature, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    boolean integerIndex;
                    int nextAdd = -1;

                    @Override public void visitMethodInsn(int opcode, String owner, String target,
                                                           String type, boolean itf) {
                        if (owner.equals("org/luajvm/vm/NumericFor")) {
                            integerIndex = target.equals("integerValue") && type.equals("()J");
                        }
                        if (integerIndex && opcode == INVOKESTATIC && owner.equals(reader.getClassName())
                                && type.equals("(JD)D")) nextAdd = reader.instruction + 1;
                    }

                    @Override public void visitInsn(int opcode) {
                        if (opcode == DADD && reader.instruction == nextAdd) found = true;
                    }
                };
            }
        };
        reader.accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertTrue("Expected NumericFor.integerValue then (JD)D immediately followed by DADD:\n" + source,
                visitor.found);
    }

    @Test public void weightedScoreFlowsStraightIntoBothFormsOfAddition() {
        for (String update : List.of("s=s+score(i,1.25)", "s+=score(i,1.25)")) {
            String source = """
                    local function score(points: Int, weight: Float)
                        return points * weight + 0.5
                    end
                    local function sum(n)
                        local s=0.0
                        for i=1,n do %s end
                        return s
                    end
                    return sum(500),sum(0),sum(3.5)
                    """.formatted(update);
            assertDirectAdd(source);
            compare(source);
        }
    }

    @Test public void integerTemporariesWrapBeforeWideningAndEachAdditionRounds() {
        for (String loop : List.of(
                "local s=0.25 for i=0x7ffffffffffffffe,0x7fffffffffffffff do s=s+score(i,1.25) end return s",
                // At 2^53, adding 5 and then 6.25 advances by 10; grouping them advances by 12.
                "local s=9007199254740992.0 for i=3,4 do s+=score(i,1.25) end return s",
                "local s=0.5 for i=0x7fffffffffffffff,0x7fffffffffffffff do s+=score(i+1,1.25) end return s",
                "local s=0.5 for i=5,-1,-2 do local n=i*2+1 s=s+score(n,1.25) end return s")) {
            assertDirectAdd(SCORE + loop);
            compare(SCORE + loop);
        }
    }

    @Test public void negativeZeroSurvivesANonemptyLoop() {
        String source = """
                local function score(points: Int, weight: Float) return points * (-weight) end
                local s=-0.0
                for i=0,0 do s+=score(i,1.25) end
                return s,1/s
                """;
        assertDirectAdd(source);
        compare(source);
    }

    @Test public void divisionAndNestedMixedArithmeticKeepOperandOrder() {
        String source = """
                local function score(points: Int, weight: Float)
                    local adjusted=points*3-1
                    local scaled=adjusted/weight
                    return weight-(scaled+points)
                end
                local s=0.125
                for i=1,17 do s=s+score(i,1.25) end
                return s
                """;
        assertDirectAdd(source);
        compare(source);
        compare(SCORE + """
                local s=0.125
                for i=1,8 do
                    local n=i*3-2
                    local part=score(n,1.25)/3
                    s=s+(part-score(i,0.5))*2
                end
                return s
                """);
        compare(SCORE + """
                local s=0.25
                for i=1,4 do s+=score(i+1,score(i,1.25)) end
                return s
                """);
    }

    @Test public void missedGuardsNeverReplayHeaderOrBody() {
        compare(SCORE + """
                local trace,calls=0,0
                local function header(k,v)
                    trace=trace*10+k
                    if k==2 then
                        score=function(p,w) calls=calls+1 return p-w,99 end
                    end
                    return v
                end
                local s=0.5
                for i=header(1,1),header(2,3),header(3,1) do s=s+score(i,1.25) end
                assert(trace==123 and calls==3)
                return s,trace,calls
                """);
        compare(SCORE + """
                local calls=0
                local function step() calls=calls+1 return 0.5 end
                local s=0.25
                for i=1,3,step() do s+=score(i,1.25) end
                assert(calls==1)
                return s,calls
                """);
    }

    @Test public void dynamicAccumulatorsAndMetamethodsUseLuaAddition() {
        compare(SCORE + """
                local calls=0
                local item=setmetatable({}, {__add=function(t,n)
                    calls=calls+1
                    return n*2,99
                end})
                local function sum(seed)
                    local s=seed
                    for i=1,3 do s=s+score(i,1.25) end
                    return s
                end
                local value=sum(item)
                local ok=pcall(sum,'bad')
                assert(calls==1 and not ok)
                return value,calls,ok,sum(1),sum(1.0)
                """);
    }

    @Test public void capturedValuesAndReboundFunctionsRemainObservable() {
        compare(SCORE + """
                local s=0.5
                local function read() return s end
                for i=1,3 do s+=score(i,1.25) end
                return read(),s
                """);
        compare(SCORE + """
                local function sum()
                    local s=0.25
                    for i=1,3 do s=s+score(i,1.25) end
                    return s
                end
                local first=sum()
                local calls=0
                score=function(p,w)
                    calls=calls+1
                    score=function(x,y) calls=calls+10 return x+y,99 end
                    return p-w,42
                end
                local second=sum()
                assert(calls==21)
                return first,second,calls
                """);
    }

    @Test public void instructionObserversAndHooksDisableHoisting() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var thread = g.running;
                var loop = NumericFor.start(LuaValue.ONE, LuaValue.valueOf(5), LuaValue.ONE);
                assertTrue(loop.canReduce(g));
                int saved = thread.hookmask;
                try {
                    thread.hookmask = 1;
                    assertFalse(loop.canReduce(g));
                    thread.hookmask = 0;
                    thread.setInstructionProbe(() -> {});
                    assertFalse(loop.canReduce(g));
                    assertEquals(1, loop.integerValue());
                } finally {
                    thread.hookmask = saved;
                    thread.setInstructionProbe(null);
                }
            });
        } finally { g.close(); }
    }

    @Test(timeout = 10000) public void cancellationInterruptsTheFoldAndRunsCleanupExactlyOnce() {
        var g = LuaPlatform.bareGlobals();
        try {
            var function = new DynamicClassTest.Loader().run(g, SCORE + """
                    return function(state)
                        defer do state.closed=state.closed+1 end
                        local s=0.0
                        for i=1,8192 do s+=score(i,1.25) end
                        state.result=s
                    end
                    """).arg1().checkfunction();
            var state = g.execute("return {closed=0}").arg1();
            var thread = g.withExecutionLock(() -> new LuaThread(g, function));
            var polls = new java.util.concurrent.atomic.AtomicInteger();
            thread.setCancellationProbe(() -> StackWalker.getInstance().walk(frames -> frames.anyMatch(f ->
                    f.getClassName().equals(NumericFor.class.getName()))) && polls.incrementAndGet() == 2);
            thread.lua_resume(state);
            assertEquals(2, polls.get());
            assertEquals("dead", thread.auxstatus());
            assertEquals(1, state.get("closed").tolong());
            assertTrue(state.get("result").isnil());
        } finally { g.close(); }
    }
}
