package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.List;

import static org.junit.Assert.assertTrue;
import static org.objectweb.asm.Opcodes.*;

public class DirectTupleCallTest {
    private static final String DIFF = "local function diff(a,b) return a-b end ";
    private static final BackendParity.Target CLASS =
            (g, name, source) -> new DynamicClassTest.Loader().run(g, source);

    @Test public void knownCalleesTakeDirectPathBeforeAnyFallbackPacking() {
        for (String call : List.of("diff(pair())", "diff(20,pair())", "diff(...)", "alias(10,2)")) {
            String source = DIFF + "local alias=diff local function pair() return 10,2 end return " + call;
            var reader = new ClassReader(PhoneClassCompiler.compile("direct.lua", source).bytecode());
            boolean[] direct = {false};
            reader.accept(new ClassVisitor(ASM9) {
                @Override public MethodVisitor visitMethod(int flags, String name, String type,
                                                           String generic, String[] exceptions) {
                    if (!name.equals("run")) return null;
                    return new MethodVisitor(ASM9) {
                        @Override public void visitMethodInsn(int op, String owner, String method,
                                                               String descriptor, boolean itf) {
                            if (owner.equals(reader.getClassName()) && op == INVOKESTATIC &&
                                    descriptor.equals("(JJ)J")) direct[0] = true;
                            if (method.equals("subargs") || method.equals("varargsOf"))
                                assertTrue("Packed before direct call: " + call, direct[0]);
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            assertTrue(call, direct[0]);
        }
    }

    @Test public void openResultsAndAliasesRespectArityEvaluationOrderAndRebinding() {
        for (String source : List.of(
                DIFF + "local function pair() return 10,3,nil end return diff(pair()),diff(20,pair())",
                DIFF + "local function pass(skip,...) return diff(...) end return pass(0,8,3,9)",
                DIFF + "local function pass(skip,...) return diff(12,...) end return pass(0,1.5,2)",
                DIFF + "local alias=diff diff=function(...) return ... end return alias(8,3),diff(2,7)",
                DIFF + """
                    local alias=diff
                    local calls=0
                    local function edit()
                        calls=calls+1
                        alias=function(...) return ... end
                        return 11,7,nil
                    end
                    local before=alias(edit())
                    return before,calls,alias(edit())
                    """,
                DIFF + """
                    local function forward(a,...) return diff(a,...) end
                    diff=function(...) return ... end
                    return forward(11,nil,7,nil)
                    """,
                """
                    local function flip(x) return not x end
                    local function none() end
                    local function many() return false,true,nil end
                    return flip(none()),flip(many())
                    """)) {
            BackendParity.compare("direct.lua", source, BackendParity.DIRECT, CLASS);
        }
    }
}
