package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaValue;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class MixedNumericLeafTest {
    private static final String SCORE = """
            local function score(points: Int, rate: Float)
                local adjusted = points + 1
                return adjusted * rate
            end
            """;

    private static void compare(String source) {
        BackendParity.compareWithHost("score.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)), BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }

    private static void assertVariants(String source, String suffix, String descriptor, int operation) {
        var reader = new ClassReader(PhoneClassCompiler.compile("score.lua", source).bytecode());
        var variants = new HashSet<String>();
        var callers = new HashSet<String>();
        var operations = new HashSet<Integer>();
        String mixed = "fn0$" + suffix;
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc,
                                                       String generic, String[] exceptions) {
                if (name.startsWith("fn0$")) {
                    assertTrue((access & ACC_STATIC) != 0);
                    variants.add(name + desc);
                }
                return new MethodVisitor(ASM9) {
                    @Override public void visitInsn(int opcode) {
                        if (name.equals(mixed)) operations.add(opcode);
                    }

                    @Override public void visitMethodInsn(int opcode, String owner, String target,
                                                           String type, boolean itf) {
                        if (opcode == INVOKESTATIC && reader.getClassName().equals(owner)
                                && mixed.equals(target) && descriptor.equals(type)) callers.add(name);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertEquals(Set.of("fn0$J(JJ)J", "fn0$D(DD)D", mixed + descriptor), variants);
        assertTrue(operations.contains(operation));
        assertTrue(callers.toString(), callers.containsAll(Set.of("fn0", "run", "callOnStack")));
    }

    @Test public void integerSubexpressionWrapsBeforePromotionAndPreservesNegativeZero() {
        String source = SCORE + """
                local function pass(...) return ... end
                return score(7, 1.25), score(0x7fffffffffffffff, 0.5),
                       score(-1, -0.5), score(4, pass(2)), score(pass(1.5), 2.5)
                """;
        assertVariants(source, "JD", "(JD)D", DMUL);
        compare(source);
    }

    @Test public void floatFirstDoesNotForceAnIntegerResultThroughDouble() {
        String source = """
                local function advance(rate: Float, points: Int)
                    local scaled = rate * 2
                    return points + 1
                end
                return advance(0.5, 0x20000000000000), advance(1.5, 0x7fffffffffffffff)
                """;
        assertVariants(source, "DJ", "(DJ)J", LADD);
        compare(source);
    }

    @Test public void stackAcceptsOnlyTheDeclaredMixedOrderAndLeavesMissesUntouched() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = new DynamicClassTest.Loader().run(g, SCORE + "return score").arg1().checkfunction();
            g.runGuarded(() -> {
                var points = LuaValue.valueOf(7);
                var rate = LuaValue.valueOf(0.5);
                assertEquals(LuaValue.valueOf(4.0), fn.call(LuaValue.varargsOf(points, rate)).arg1());
                assertEquals(LuaValue.valueOf(10.5), fn.call(LuaValue.varargsOf(rate, points)).arg1());
                var thread = g.running;
                int base = thread.top;
                int top = base + 3;
                try {
                    thread.stack[base] = fn;
                    thread.stack[base + 1] = rate;
                    thread.stack[base + 2] = points;
                    thread.stack[top] = LuaValue.FALSE;
                    thread.top = top;
                    assertEquals(-1, fn.callOnStack(thread, base, 2));
                    assertEquals(top, thread.top);
                    assertSame(fn, thread.stack[base]);
                    assertSame(rate, thread.stack[base + 1]);
                    assertSame(points, thread.stack[base + 2]);
                    assertSame(LuaValue.FALSE, thread.stack[top]);

                    thread.stack[base + 1] = points;
                    thread.stack[base + 2] = rate;
                    assertEquals(1, fn.callOnStack(thread, base, 2));
                    assertEquals(top + 1, thread.top);
                    assertEquals(LuaValue.valueOf(4.0).getClass(), thread.stack[top].getClass());
                    assertEquals(LuaValue.valueOf(4.0), thread.stack[top]);
                } finally {
                    java.util.Arrays.fill(thread.stack, base, top + 1, LuaValue.NIL);
                    thread.top = base;
                }
            });
        } finally { g.close(); }
    }

    @Test public void dynamicMissesPreserveStringsMetamethodsAndOpenArguments() {
        compare(SCORE + """
                local calls = 0
                local item = setmetatable({}, {__add=function(t,n)
                    calls = calls + 1
                    return 20+n, 99
                end})
                local function pair() return 7, 0.5, 99 end
                local function pass(...) return ... end
                local value = score(pass(item), 0.5)
                local ok=pcall(function() return score(pass('7'), 0.5) end)
                assert(not ok and calls==1 and value==10.5)
                return value, calls, ok, score(pass(0.5, 7)), score(pair())
                """);
    }

    @Test public void argumentsRunOnceInOrderAndRebindingAffectsOnlyLaterCalls() {
        compare(SCORE + """
                local trace = 0
                local function tick(n, value)
                    trace = trace * 10 + n
                    if n == 1 then score = function(...) return ... end end
                    return value, 99
                end
                local first = score(tick(1, 7), (tick(2, 0.5)))
                local a,b,c = score(tick(3, 8), tick(4, 1.5))
                return first, trace, a, b, c
                """);
    }

    @Test public void nestedCallsCarryMixedResultTagsThroughIntegerAndFloatingPrefixes() {
        compare(SCORE + """
                local function advance(rate:Float, n:Int) return n+1 end
                local function inc(n) return n+1 end
                local function scale(n:Int, weight:Float) return n*weight end
                local function combine(a:Int,b:Float,c:Int,d:Float)
                    local count=a+c
                    return count*b-d
                end
                return scale(3,score(2,0.5)),advance(0.5,inc(3)),
                       inc(advance(0.5,2)),combine(0x7fffffffffffffff,0.25,1,0.5)
                """);
    }

    @Test public void onlyExactExplicitMixedParametersAddAMethod() {
        for (String args : new String[]{"x,y", "x:Int,y:Number", "x:Float,y:Int?", "x:Int,y:Integer"}) {
            var reader = new ClassReader(PhoneClassCompiler.compile("score.lua",
                    "return function(" + args + ") return x*y end").bytecode());
            var methods = new HashSet<String>();
            reader.accept(new ClassVisitor(ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                           String generic, String[] exceptions) {
                    if (name.startsWith("fn0$")) methods.add(name);
                    return null;
                }
            }, ClassReader.SKIP_CODE);
            assertEquals(args, Set.of("fn0$J", "fn0$D"), methods);
        }
    }

    @Test public void fullStackDispatchBudgetStillLoadsWithFourArgumentMixedMethods() {
        String source = "local scores={" +
                "function(a:Int,b:Float,c:Int,d:Float) return a*b+c*d end,".repeat(129) +
                "} return scores[128](2,1.5,4,0.5),scores[129](4,1.25,1,0.25)";
        compare(source);
    }
}
