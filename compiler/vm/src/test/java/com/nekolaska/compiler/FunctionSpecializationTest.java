package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class FunctionSpecializationTest {
    // Match the target by descriptor and instructions, not a private naming convention.
    private static void assertDirect(String source, String signature, int operation) {
        var reader = new ClassReader(PhoneClassCompiler.compile("business.lua", source).bytecode());
        var implementations = new HashSet<String>();
        var calledByChunk = new HashSet<String>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String method, String descriptor,
                                                       String generic, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitInsn(int opcode) {
                        if (signature.equals(descriptor) && (access & ACC_STATIC) != 0 && opcode == operation)
                            implementations.add(method);
                    }

                    @Override public void visitMethodInsn(int opcode, String owner, String target,
                                                           String type, boolean isInterface) {
                        if (opcode == INVOKESTATIC && method.equals("run") && signature.equals(type)
                                && reader.getClassName().equals(owner)) calledByChunk.add(target);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertFalse("Missing primitive implementation " + signature, implementations.isEmpty());
        assertTrue("No direct call from chunk to " + implementations,
                implementations.stream().anyMatch(calledByChunk::contains));
    }

    @Test public void chunkCallsRealPrimitiveMethods() {
        assertDirect("local function add(a) return a + 1 end return add(41)", "(J)J", LADD);
        assertDirect("local function mul(a,b) return a*b end return mul(2.5,1.5)", "(DD)D", DMUL);
        assertDirect("local function flip(a) return not a end return flip(true)", "(Z)Z", IRETURN);
        assertDirect("local function scale(x) local y=x*1.25 return y+0.5 end return scale(2.5)", "(D)D", DMUL);
        assertDirect("local function price(a,b) local x=a*b local y=x-2 return y end return price(6,7)",
                "(JJ)J", LMUL);
    }

    @Test public void specializedAndDynamicPathsPreserveLuaValuesAndEvaluationOrder() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (var source : List.of(
                    "local function inc(a) return a+1 end return inc(0x7fffffffffffffff),inc(1.5),inc(41)",
                    "local function f(a,b) return a*b end return f(6,7),f(1.25,2.5),f(42,0.5)",
                    "local function f(a,b) return a-b end return f(0x8000000000000000,1),f(5.5,2)",
                    "local function f(x) return x+(0x7fffffffffffffff+1) end return f(1.5),f(1)",
                    "local function f(x) local y=x+1 local z=y*2 return z-y end return f(0x7fffffffffffffff), f(0.5)",
                    "local function f(x) local x=x*0.25 return x+1.5 end return f(0.25),f(2)",
                    "local function f(x) local t=x+1 return t*0.5 end return f(0x7fffffffffffffff), f(1.5)",
                    "local function f(x) local t=x*2 t=1 return t+2 end return f(42)",
                    "local function f(x) return not x end return f(true),f(false),f(nil),f(0),f({}),f()",
                    "local function f(x) return x+1 end local old=f f=function(x) return x-1 end return old(7),f(7)",
                    """
                    local function f(x) return x+1 end
                    local function change() f=function(x) return x*10 end return 7 end
                    return f((change())),f(7)
                    """,
                    """
                    local value=1
                    local function inc(x) return x+value end
                    local first=inc(2)
                    value=5
                    return first,inc(2)
                    """,
                    """
                    local n=0
                    local function nextValue() n=n+1 return n end
                    local function diff(x,y) return x-y end
                    local first=diff(nextValue(),(nextValue()))
                    local a=diff(nextValue(),nextValue(),nextValue())
                    local function pair() return 7,3 end
                    return first,a,n,diff(pair())
                    """)) {
                var expected = g.execute(source);
                var actual = new DynamicClassTest.Loader().run(g, source);
                assertEquals(source, expected.narg(), actual.narg());
                for (int i = 1; i <= expected.narg(); i++) {
                    assertEquals(source, expected.arg(i).getClass(), actual.arg(i).getClass());
                    assertEquals(source, expected.arg(i), actual.arg(i));
                }
            }
        } finally { g.close(); }
    }

    @Test public void escapedFunctionGuardsEachInvocationAndRunsMetamethodOnce() {
        var g = LuaPlatform.bareGlobals();
        try {
            var add = new DynamicClassTest.Loader().run(g, "return function(x) return x+1 end")
                    .arg1().checkfunction();
            var object = new LuaTable();
            g.runGuarded(() -> object.setmetatable(g.execute("""
                    return { __add=function(t,n) t.calls=(t.calls or 0)+1 return n+41,99 end }
                    """).arg1()));
            assertEquals(42, g.invoke(add, LuaInteger.valueOf(41)).arg1().tolong());
            var out = g.invoke(add, object);
            assertEquals(1, out.narg());
            assertEquals(42, out.arg1().tolong());
            g.runGuarded(() -> assertEquals(1, object.get("calls").tolong()));
            assertThrows(LuaError.class, () -> g.invoke(add, LuaValue.NONE));
            assertEquals(7, g.invoke(add, LuaInteger.valueOf(6)).arg1().tolong());
        } finally { g.close(); }
    }
}
