package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class PrimitivePropagationTest {
    private static List<Integer> instructions(String source, String signature) {
        var ops = new ArrayList<Integer>();
        new ClassReader(PhoneClassCompiler.compile("typed.lua", source).bytecode()).accept(
                new ClassVisitor(ASM9) {
                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                               String generic, String[] exceptions) {
                        if ((access & ACC_STATIC) == 0 || !signature.equals(descriptor)) return null;
                        return new MethodVisitor(ASM9) {
                            @Override public void visitInsn(int opcode) { ops.add(opcode); }
                            @Override public void visitVarInsn(int opcode, int slot) { ops.add(opcode); }
                        };
                    }
                }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return ops;
    }

    private static void compare(String source) {
        BackendParity.compare("typed.lua", source, BackendParity.DIRECT,
                (g, name, text) -> new DynamicClassTest.Loader().run(g, text));
    }

    @Test public void integerSubtreesWrapBeforeWideningEvenAcrossLocalAliases() {
        String source = """
                local function add(x)
                    local bias = 0x7fffffffffffffff + 1
                    local alias = bias
                    local y = x + alias
                    return -y
                end
                return add(0.5), add(1), add(0x8000000000000000)
                """;
        var floating = instructions(source, "(D)D");
        assertTrue(floating.toString(), floating.containsAll(
                List.of(LADD, LSTORE, LLOAD, L2D, DADD, DSTORE, DNEG, DRETURN)));
        assertTrue(floating.indexOf(LADD) < floating.indexOf(L2D));
        var integer = instructions(source, "(J)J");
        assertTrue(integer.containsAll(List.of(LNEG, LADD, LRETURN)));
        assertFalse(integer.contains(L2D));
        compare(source);
    }

    @Test public void divisionIsFloatingAndRetainsSignedZeroAndDynamicFallback() {
        String source = """
                local function divide(x)
                    local n = -x
                    return n / (1+1)
                end
                return divide(0.0), divide(-0.0), divide(3), divide(5.5)
                """;
        var floating = instructions(source, "(D)D");
        assertTrue(floating.containsAll(List.of(DNEG, LADD, L2D, DDIV, DRETURN)));
        assertTrue(instructions(source, "(J)J").isEmpty());
        var promoted = instructions(source, "(J)D");
        assertTrue(promoted.toString(), promoted.containsAll(List.of(LNEG, LADD, L2D, DDIV, DRETURN)));
        compare(source);
        compare("local function f(x) return 1 / x end return f(0.0), f(-0.0), f(1)");
    }

    @Test public void mixedReturnsAndUnknownEffectsDoNotPromiseIntegerMethods() {
        String mixed = "local function f(x) local n=x+1 return n*0.5 end return f(0x7fffffffffffffff), f(1.5)";
        assertTrue(instructions(mixed, "(J)J").isEmpty());
        var widened = instructions(mixed, "(J)D");
        assertTrue(widened.toString(), widened.containsAll(List.of(LADD, L2D, DMUL, DRETURN)));
        assertTrue(widened.indexOf(LADD) < widened.indexOf(L2D));
        compare(mixed);
        for (String body : List.of("local a=x a=0 return a+1", "local a=x[1] return a+1",
                "return x+1,x", "return x//2", "return -1")) {
            String source = "return function(x) " + body + " end";
            assertTrue(body, instructions(source, "(J)J").isEmpty());
            assertTrue(body, instructions(source, "(D)D").isEmpty());
        }
    }
}
