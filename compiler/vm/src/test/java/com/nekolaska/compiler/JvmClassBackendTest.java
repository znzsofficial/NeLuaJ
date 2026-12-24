package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.editor.LuaLocalLowering.Status;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class JvmClassBackendTest {
    private static JvmClassBackend.Compiled compile(String name, String source) {
        var result = JvmClassBackend.compile(name, source);
        assertTrue(result.toString(), result instanceof JvmClassBackend.Compiled);
        return (JvmClassBackend.Compiled) result;
    }

    // Only the hand-written fixtures below are defined. No compiler or Lua classes in the parent.
    private static final class FixtureLoader extends ClassLoader {
        FixtureLoader() { super(null); }
        long execute(JvmClassBackend.Compiled artifact) throws ReflectiveOperationException {
            byte[] bytes = artifact.bytecode();
            Class<?> type = defineClass(artifact.binaryName(), bytes, 0, bytes.length);
            var method = type.getMethod("run");
            assertEquals(long.class, method.getReturnType());
            return (long) method.invoke(null);
        }
    }

    private static void compare(String source, long expected) throws ReflectiveOperationException {
        var output = compile("compare.lua", source);
        assertEquals(expected, new FixtureLoader().execute(output));
        var vm = LuaCompiler.compile("compare.lua", source, Dialect.LOCAL_PLUS);
        assertTrue(vm.toString(), vm instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            var bytes = ((LuaCompiler.Compiled) vm).bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@compare.lua", "b", g).arg1();
            var result = g.invoke(fn, LuaValue.NONE);
            assertEquals(1, result.narg());
            assertTrue(result.arg1() instanceof LuaInteger);
            assertEquals(expected, result.arg1().tolong());
        } finally {
            g.close();
        }
    }

    @Test public void scalarProgramsMatchInterpreter() throws ReflectiveOperationException {
        compare("local x=2 x+=3*4 return x", 14);
        compare("local x=3 local y=0 do local x,y2=x+4,x y=x*y2 end return y-x", 18);
        compare("local a,b=2,3 do local a,b=b,a return -(a-b)*7 end", -7);
        compare("local x=9223372036854775807 x+=1 return x", Long.MIN_VALUE);
        compare("local x=4294967297 return x*x", 8589934593L);
        compare("local x=1 x+=x-3 do local x=5 end local y=2 return y+x", 1);
    }

    @Test public void branchJoinsLoopsAndLuaTruthMatchInterpreter() throws Exception {
        compare("if 0 then return 4 else return 1 end", 4);
        compare("local n=1 while false do n+=1 end if true then return n end return 2", 1);
        compare("""
                local n,s=0,0
                while n < 5 do
                    n+=1
                    if n == 1 then local x=8 s+=x
                    elseif n >= 4 then local y=n*2 s+=y
                    else s+=1 end
                end
                return s
                """, 28);
        compare("local x=9223372036854775807 if x > x+1 then return 1 end return 0", 1);
        compare("local n=3 while n~=0 do if n==2 then return n end n+=-1 end return 0", 2);
    }

    @Test public void directFunctionsSupportRecursionAndShadowing() throws Exception {
        compare("""
                local function factorial(n)
                    if n <= 1 then return 1 else return n*factorial(n-1) end
                end
                local function next(n) return factorial(n)+1 end
                next(1)
                return next(5)
                """, 121);
        compare("local function f() return 7 end local x=f() do local function f() return 2 end x+=f() end return f()*x", 63);
        compare("local function outer(n) local function mul(a,b) return a*b end return mul(n,n) end return outer(4)", 16);
    }

    @Test public void sharedCellsAreForwardedThroughDirectCalls() throws Exception {
        compare("""
                local a,b=1,5
                local function bump(x) a+=x b+=a return b end
                local function read() return a+b end
                local function via(n)
                    if n == 0 then return read() end
                    bump(n)
                    return via(n-1)
                end
                a=2
                do local a=100 via(2) end
                return a+b
                """, 19);
        compare("""
                local function outer(n)
                    local function add() n+=1 return n end
                    if n==0 then return add() end
                    return outer(n-1)+add()
                end
                return outer(3)
                """, 10);
        compare("""
                local i,sum=0,0
                while i < 3 do
                    local n=i
                    local function next() n+=1 return n end
                    sum+=next()
                    i+=1
                end
                return sum
                """, 6);
    }

    @Test public void rejectionNeverProducesFallbackArtifact() {
        for (String source : List.of(
                "return", "local x=1", "return 1,2", "return 2/1", "return 2%3", "return 2^3",
                "return 9223372036854775808", "local x=1 x=nil return x", "return '1'",
                "local x return x", "local a,b=1 return a", "local a=1,2 return a",
                "return true", "return other", "return f()", "x+=2", "local x=1 x+=(2",
                "do return 1 end return 2", "return 1<2",
                "local function f(x) return x end return f()", "local function f() return 1 end return f(1)",
                "local function f() return 1 end f=1 return f()", "local function f() return 1 end return f",
                "local function f(x) if x>1 then return x end end return f(2)",
                "local function f() return 1,2 end return f()")) {
            var result = JvmClassBackend.compile("reject.lua", source);
            assertTrue(source, result instanceof LuaCompiler.Failure);
        }
        var failure = (LuaCompiler.Failure) JvmClassBackend.compile("a", "local x=1\r\nreturn x/1");
        assertEquals(Status.UNSUPPORTED, failure.status());
        assertEquals(Integer.valueOf(2), failure.originalLine());
        assertNull(failure.generatedLine());
    }

    @Test public void classIdentityAndCopyOwnership() throws ReflectiveOperationException {
        var one = compile("工程/😃.lua", "return 1");
        var two = compile(one.name(), "return 2");
        var again = compile(one.name(), "return 1");
        var another = compile("另一个.lua", "return 1");
        assertNotEquals(one.binaryName(), two.binaryName());
        assertNotEquals(one.binaryName(), another.binaryName());
        one.bytecode()[0] = 0;
        assertArrayEquals(one.bytecode(), again.bytecode());
        var loader = new FixtureLoader();
        assertEquals(1, loader.execute(one));
        assertEquals(2, loader.execute(two));
        assertEquals(1, loader.execute(another));
    }

    @Test public void java8AndOriginalStatementLines() {
        var output = compile("path/long.lua", "-- 😃\r\nlocal n=1\n\rn+=3\rreturn n");
        var reader = new ClassReader(output.bytecode());
        assertEquals(Opcodes.V1_8, reader.readUnsignedShort(6));
        var lines = new ArrayList<Integer>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public void visitSource(String source, String debug) {
                assertEquals(output.name(), source);
            }
            @Override public MethodVisitor visitMethod(int access, String name, String desc,
                                                        String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitLineNumber(int line, Label start) { lines.add(line); }
                };
            }
        }, 0);
        assertEquals(List.of(2, 3, 4), lines);
    }
}
