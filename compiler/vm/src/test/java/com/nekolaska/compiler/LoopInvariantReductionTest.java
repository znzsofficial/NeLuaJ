package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.lib.ApplicationLibraries;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import java.util.IdentityHashMap;
import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class LoopInvariantReductionTest {
    private static final String SCORE = """
            local function score(points: Int, rate: Float) return points*rate end
            """;

    private static void compare(String source) {
        BackendParity.compareWithHost("weight.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)), BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }

    // Each fixture has one numeric for. Count the accumulator too, and exclude
    // the ordinary Lua fallback (which may itself specialize a call to score).
    private static void check(String source, String tags, boolean directScore) {
        var reader = new ClassReader(PhoneClassCompiler.compile("weight.lua", source).bytecode()) {
            int pc;
            @Override protected void readBytecodeInstructionOffset(int offset) { pc++; }
        };
        var visitor = new ClassVisitor(ASM9) {
            int indices, loops;

            @Override public MethodVisitor visitMethod(int access, String name, String desc,
                                                       String signature, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    final IdentityHashMap<Label, Integer> labels = new IdentityHashMap<>();
                    String guards = "", loads = "";
                    int start, lastAccess, index, advance, score, add;
                    boolean reducible;

                    @Override public void visitLabel(Label label) { labels.put(label, reader.pc); }

                    @Override public void visitTypeInsn(int opcode, String type) {
                        if (start == 0 || opcode != INSTANCEOF) return;
                        if (type.equals("org/luajvm/core/LuaFloat")) guards += "D";
                        else if (type.equals("org/luajvm/core/LuaInteger")) guards += "J";
                        else return;
                        lastAccess = reader.pc;
                    }

                    @Override public void visitFieldInsn(int opcode, String owner, String field, String type) {
                        if (start != 0 && opcode == GETFIELD && field.equals("v") &&
                                (owner.equals("org/luajvm/core/LuaFloat") || owner.equals("org/luajvm/core/LuaInteger"))) {
                            loads += type;
                            lastAccess = reader.pc;
                        }
                    }

                    @Override public void visitMethodInsn(int opcode, String owner, String target,
                                                           String type, boolean itf) {
                        if (owner.equals("org/luajvm/vm/NumericFor")) {
                            if (target.equals("start")) start = reader.pc;
                            if (target.equals("canReduce") && start != 0) reducible = true;
                            if (target.equals("integerValue") && type.equals("()J")) {
                                indices++;
                                index = reader.pc;
                            }
                            if (target.equals("advance") && index != 0) advance = reader.pc;
                        } else if (index != 0 && opcode == INVOKESTATIC && owner.equals(reader.getClassName())
                                && type.equals("(JD)D")) score = reader.pc;
                    }

                    @Override public void visitInsn(int opcode) {
                        if (index != 0 && opcode == (tags.startsWith("J") ? LADD : DADD)) add = reader.pc;
                    }

                    @Override public void visitJumpInsn(int opcode, Label target) {
                        if (advance == 0 || opcode != IFNE) return;
                        int head = labels.getOrDefault(target, -1);
                        assertTrue(source, reducible && start < head && head < index && index < add && add < advance);
                        assertTrue("Guard or unbox inside loop:\n" + source, lastAccess <= head);
                        assertArrayEquals(source, tags.chars().sorted().toArray(), guards.chars().sorted().toArray());
                        assertArrayEquals(source, tags.chars().sorted().toArray(), loads.chars().sorted().toArray());
                        if (directScore) assertEquals(source, score + 1, add);
                        loops++;
                        index = advance = 0;
                    }
                };
            }
        };
        reader.accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        int expected = tags.isEmpty() ? 0 : 1;
        assertEquals(source, expected, visitor.indices);
        assertEquals(source, expected, visitor.loops);
        compare(source);
    }

    @Test public void exactParametersAndAliasesFeedTheMixedLeaf() {
        for (boolean alias : List.of(false, true)) {
            check(SCORE + """
                    local function sum(%s: Float)
                        %s
                        local s=0.25
                        for i=1,4 do s+=score(i,weight) end
                        return s
                    end
                    return sum(1.25),sum(-0.5),sum(3.75)
                    """.formatted(alias ? "rate" : "weight", alias ? "local weight=rate" : ""), "DD", true);
        }
    }

    @Test public void literalLocalsAliasesAndReadOnlyCaptures() {
        for (String binding : List.of("local weight=1.25", "local rate=-0.5 local weight=rate")) {
            String loop = "local s=0.5 for i=1,5 do s=s+score(i,weight) end return s\n";
            check(SCORE + binding + "\n" + loop, "DD", true);
            check(SCORE + binding + "\nlocal function sum()\n" + loop + "end return sum()", "DD", true);
        }
        check(SCORE + """
                local function make(weight: Float)
                    return function()
                        local s=0.0
                        for i=1,3 do s+=score(i,weight) end
                        return s
                    end
                end
                local a,b=make(0.5),make(2.25)
                return a(),b(),a()
                """, "DD", true);
    }

    @Test public void repeatedReadsShareOneUnboxPerBinding() {
        check("""
                local function sum(weight: Float, offset: Int)
                    local s=0.125
                    for i=1,5 do
                        local x=i+offset
                        s+=(weight*x-offset)/weight
                    end
                    return s
                end
                return sum(1.25,2),sum(-0.5,0x7fffffffffffffff)
                """, "DDJ", false);
        for (String binding : List.of("", "local weight=3", "local k=3 local weight=k")) {
            check("""
                    local function sum(weight: Int)
                        %s
                        local s=0
                        for i=1,4 do s+=weight*i-weight end
                        return s
                    end
                    local function pass(...) return ... end
                    return sum(0x7fffffffffffffff),sum(2),sum(pass(1.5))
                    """.formatted(binding), "JJ", false);
        }
    }

    @Test public void shadowedWeightAndLoopTemporaryRemainDistinct() {
        check("""
                local function sum(weight: Float)
                    local outer=weight
                    local weight=3
                    local s=0.5
                    for i=1,4 do
                        local weight=weight*i
                        s+=outer*weight
                    end
                    return s
                end
                return sum(1.25),sum(-0.5)
                """, "DDJ", false);
    }

    @Test public void unknownOrReassignedBindingsDoNotQualify() {
        check("""
                local function sum(weight: Float,x)
                    weight=x
                    local s=0.0
                    for i=1,3 do s+=weight*i end
                    return s
                end
                return sum(1.25,2.5),sum(1.25,2)
                """, "", false);
        for (String parameter : List.of("weight", "weight: Number", "weight: Float?")) {
            check("local function sum(" + parameter + ")\n" + """
                    if weight==nil then return 0.0 end
                    local s=0.0
                    for i=1,3 do s+=i*weight end
                    return s end
                    return sum(1.25)
                    """, "", false);
        }
        for (String setup : List.of("local weight=x", "local weight=1.25 weight=x",
                "local weight=box.rate", "local weight=1.25 local function set() weight=x end set()")) {
            check("""
                    local function sum(x)
                        local box={rate=x}
                        %s
                        local s=0.0
                        for i=1,3 do s+=weight*i end
                        return s
                    end
                    return sum(0.5),sum(2)
                    """.formatted(setup), "", false);
        }
        check("""
                local calls=0
                local box=setmetatable({}, {__index=function() calls=calls+1 return calls*0.5 end})
                local s=0.0
                for i=1,3 do s+=box.rate*i end
                assert(calls==3)
                return s,calls
                """, "", false);
    }

    @Test public void mutableCaptureChangesDuringHeaderAndAcrossCalls() {
        check(SCORE + """
                local weight=1.25
                local function header() weight=weight+0.5 return 3 end
                local function sum()
                    local s=0.0
                    for i=1,header() do s+=score(i,weight) end
                    return s
                end
                return sum(),sum(),weight
                """, "", false);
    }

    @Test public void typedLocalUsesTheSnapshotAndNeverRepeatsItsInitializer() {
        check(SCORE + """
                local calls=0
                local function read(...) calls=calls+1 return ... end
                local function sum(x)
                    local weight: Float=read(x)
                    local total=0.0
                    for i=1,3 do total+=score(i,weight) end
                    return total
                end
                local a,b=sum(0.5),sum(2)
                assert(calls==2 and a==3 and b==12)
                return a,b,calls
                """, "DD", true);
    }

    @Test public void guardMissDoesNotReplayHeaderOrCoerceTheWeightOrIndex() {
        check(SCORE + """
                local trace,calls=0,0
                local function header(k,v) trace=trace*10+k return v end
                local function sum(weight: Float,first,last,step)
                    trace=0
                    local s=0.0
                    for i=header(1,first),header(2,last),header(3,step) do s+=score(i,weight) end
                    assert(trace==123)
                    return s
                end
                local item=setmetatable({}, {__mul=function(i,w)
                    assert(trace==123)
                    calls=calls+1
                    return i+10,99
                end})
                local function pass(...) return ... end
                local first=sum(1.25,1,3,1)
                local second=sum(pass(item),1,3,1)
                assert(calls==3 and second==36)
                local ok=pcall(sum,{},1,3,1)
                assert(not ok and trace==123)
                return first,second,calls,ok,sum(pass({}),4,3,1),sum(pass(2),1,3,1),
                       sum(1.25,1.5,3,1),sum(1.25,1,3,0.5),sum(-0.5,1,3,1)
                """, "DD", true);
    }
}
