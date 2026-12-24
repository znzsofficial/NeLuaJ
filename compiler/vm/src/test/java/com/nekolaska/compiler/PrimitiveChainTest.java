package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaTable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class PrimitiveChainTest {
    private static final String HEADER = """
            local function inc(x) return x+1 end
            local function scale(x) return x*2 end
            """;
    private static final BackendParity.Target CLASS =
            (g, name, source) -> new DynamicClassTest.Loader().run(g, source);

    @Test public void oneGuardAndOneBoxPerPrimitivePath() {
        var reader = new ClassReader(PhoneClassCompiler.compile("chain.lua",
                HEADER + "local i=9 return scale(inc(i))").bytecode());
        var events = new ArrayList<String>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String method, String descriptor,
                                                       String generic, String[] exceptions) {
                if (!method.equals("run") || !descriptor.contains("Varargs;)")) return null;
                return new MethodVisitor(ASM9) {
                    @Override public void visitTypeInsn(int opcode, String type) {
                        if (opcode == INSTANCEOF && type.endsWith("/LuaInteger")) events.add("guard-long");
                        if (opcode == INSTANCEOF && type.endsWith("/LuaFloat")) events.add("guard-double");
                    }
                    @Override public void visitInsn(int opcode) {
                        if (opcode == LADD || opcode == DADD) events.add("inc");
                        if (opcode == LMUL || opcode == DMUL) events.add("scale");
                    }
                    @Override public void visitMethodInsn(int opcode, String owner, String method,
                                                          String descriptor, boolean itf) {
                        if (!events.isEmpty() && method.equals("valueOf")) events.add("box");
                        if (owner.equals(reader.getClassName()) && opcode == INVOKESTATIC &&
                                (descriptor.equals("(J)J") || descriptor.equals("(D)D"))) events.add("not-inlined");
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertEquals(List.of("guard-long", "inc", "scale", "box",
                "guard-double", "inc", "scale", "box"), events);
    }

    @Test public void guardedChainsPreserveRebindingArgumentEffectsAndVarargs() {
        for (String body : List.of(
                "return scale(inc(41)), scale(inc(0.25)), scale(inc(0x7fffffffffffffff))",
                "local function plus(x) local y=x+1 return y end return scale(plus(inc(7)))",
                "local function flip(x) return not x end return flip(flip(true)), flip(flip(0)), flip(flip(nil))",
                "local function pass(...) return scale(inc(...)) end return pass(3,5,nil)",
                "return scale(inc(inc(inc(inc(inc(1))))))",
                """
                local trace=0
                local function mutate()
                    trace=trace+1
                    scale=function(...) return ... end
                    inc=function(x,y) return x,y,nil end
                    return 6,7,nil
                end
                local first=scale(inc(mutate()))
                local a,b=scale((inc(mutate())))
                return first,a,b,trace,scale(inc(mutate()))
                """,
                """
                local calls=0
                local function change()
                    calls=calls+1
                    return 4,7,nil
                end
                inc=function(...) return ... end
                scale=function(...) return ... end
                local a,b,c=scale(inc(change()))
                return calls,a,b,c
                """)) {
            BackendParity.compare("chain.lua", HEADER + body, BackendParity.DIRECT, CLASS);
        }
    }

    private static final String PAIR = """
            local function mean(a,b) return (a+b)/2 end
            local function delta(a,b) return a-b end
            """;

    @Test public void promotedResultFeedsNextPrimitiveMethodBeforeBoxing() {
        String text = PAIR + "return delta(10.5,mean(2,3))";
        var reader = new ClassReader(PhoneClassCompiler.compile("chain.lua", text).bytecode());
        var trace = new ArrayList<String>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int flags, String name, String descriptor,
                                                       String generic, String[] exceptions) {
                if (!name.equals("run") || !descriptor.contains("Varargs;)")) return null;
                return new MethodVisitor(ASM9) {
                    @Override public void visitMethodInsn(int op, String owner, String method,
                                                          String desc, boolean itf) {
                        if (owner.equals(reader.getClassName()) && op == INVOKESTATIC) trace.add(desc);
                        if (!trace.isEmpty() && method.equals("valueOf")) trace.add("box");
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertEquals(List.of("(JJ)D", "(DD)D", "box", "(DD)D", "(DD)D", "box"), trace);
    }

    @Test public void multiArgumentChainsGuardEveryPrefixBeforeExecutingAnyLeaf() {
        for (String body : List.of(
                "return delta(10.5,mean(2,3)), delta(10,mean(2,3)), delta(2.5,mean(1,2.0))",
                "return delta(1.0,mean(0x7fffffffffffffff,1)), mean(0x8000000000000000,-1)",
                "return scale(mean(1,2)), delta(1.0,scale(mean(1,2))), mean(2,delta(3,4))",
                "local function pair() return 3,99 end return delta(9.0,mean(2,pair()))",
                """
                local calls=0
                local function tick(x)
                    calls=calls*10+x
                    if x==1 then mean=function(a,b) return a+b,9,nil end end
                    if x==2 then delta=function(...) return ... end end
                    return x,7,nil
                end
                local first=delta(tick(1),mean(tick(2),tick(3)))
                local a,b,c,d=delta(tick(4),mean(tick(5),tick(6)))
                return first,calls,a,b,c,d
                """,
                """
                local n=0
                local function tick() n=n+1 return 5,7,nil end
                mean=function(...) return ... end
                delta=function(...) return ... end
                local a,b,c,d,e=delta(1,mean(2,tick()))
                return n,a,b,c,d,e
                """)) {
            BackendParity.compare("pair.lua", HEADER + PAIR + body, BackendParity.DIRECT, CLASS);
        }
    }

    @Test public void metamethodMissRunsExactlyOnce() {
        String source = HEADER + "local n=scale(inc(java)) return n,java.calls";
        BackendParity.compareWithHost("chain.lua", source, g -> g.runGuarded(() -> {
            var table = new LuaTable();
            table.setmetatable(g.execute("return {__add=function(t,x) t.calls=(t.calls or 0)+1 return 20+x,99 end}").arg1());
            g.set("java", table);
        }), BackendParity.DIRECT, CLASS);
    }
}
