package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class IntegerReductionTest {
    private static final String FOLD = """
            local function inc(x) return x+1 end
            local function sum(n)
                local s=0
                for i=1,n do s=s+inc(i) end
                return s
            end
            """;

    @Test public void primitiveResultFlowsDirectlyIntoLongArithmetic() {
        var code = new ClassReader(PhoneClassCompiler.compile("fold.lua", FOLD + "return sum").bytecode());
        var seen = new boolean[1];
        code.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    boolean primitive;
                    @Override public void visitMethodInsn(int opcode, String owner, String target, String descriptor, boolean itf) {
                        primitive = opcode == INVOKESTATIC && owner.equals(code.getClassName()) && descriptor.equals("(J)J");
                    }
                    @Override public void visitInsn(int opcode) {
                        if (primitive && opcode == LADD) seen[0] = true;
                        primitive = false;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertTrue(seen[0]);
    }

    @Test public void integerTemporariesUsePrimitiveControlButDoubleReturnsDoNot() {
        assertTrue(usesPrimitiveControl("local s=0 for i=1,4000 do local a=i*2 local b=a+1 s=s+b end return s"));
        assertFalse(usesPrimitiveControl("local function half(x) return x*0.5 end " +
                "local s=0 for i=1,10 do s=s+half(i) end return s"));
    }

    private static boolean usesPrimitiveControl(String source) {
        return invokes(source, "org/luajvm/vm/NumericFor", "integerValue");
    }

    @Test public void dotProductRequiresExactBindingIdentity() {
        String source = """
                local a={{1,2}}
                local b={{2},{3}}
                local c={{0}}
                local i,j=1,1
                for k=1,2 do c[i][j]=c[i][j]+a[i][k]*b[k][j] end
                return c[1][1]
                """;
        assertTrue(invokes(source, "org/luajvm/vm/TableDot", "accumulate"));
        assertTrue(invokes(source.replace("=c[i][j]+", "+="), "org/luajvm/vm/TableDot", "accumulate"));
        assertFalse(invokes(source.replace("b[k][j]", "b[k][i]"), "org/luajvm/vm/TableDot", "accumulate"));
        assertFalse(invokes(source.replace("c[i][j]+", "c[i][k]+"), "org/luajvm/vm/TableDot", "accumulate"));
    }

    @Test public void vectorReductionsRequireExactIndexAndAccumulatorBindings() {
        String source = "return function(x,y,n) local s=0.0 for i=1,n do s=s+x[i]*y[i] end return s end";
        assertTrue(invokes(source, "org/luajvm/vm/TableDot", "reduce"));
        assertTrue(invokes(source.replace("1,n", "1,#x").replace("s=s+x[i]*y[i]", "s+=x[i]"),
                "org/luajvm/vm/TableDot", "reduce"));
        assertFalse(invokes(source.replace("y[i]", "y[n]"), "org/luajvm/vm/TableDot", "reduce"));
        assertFalse(invokes(source.replace("s=s+", "s=n+"), "org/luajvm/vm/TableDot", "reduce"));
    }

    @Test public void vectorSumSquareDotAndFallbackMatchLua() {
        for (String source : List.of(
                """
                local a={1,2,3.5,-4}
                local b={2,1.25,3,4}
                local s,t,u=0,0.5,2
                local n=#a
                for i=1,#a do s+=a[i] end
                for i=1,n do t=t+a[i]*b[i] end
                for i=1,#a do u=u+a[i]*a[i] end
                return s,t,u
                """,
                "local a={1,2,3} local s=4 for i=3,1,-1 do s=s+a[i] end return s",
                "local a={1,2,3} local s=0 for i=1,3,1.0 do s=s+a[i] end return s")) {
            BackendParity.compare("vector.lua", source, BackendParity.DIRECT,
                    (globals, name, code) -> new DynamicClassTest.Loader().run(globals, code));
        }
    }

    private static boolean invokes(String source, String type, String method) {
        var code = new ClassReader(PhoneClassCompiler.compile("fold.lua", source).bytecode());
        var seen = new boolean[1];
        code.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitMethodInsn(int opcode, String owner, String target, String descriptor, boolean itf) {
                        if (owner.equals(type) && target.equals(method)) seen[0] = true;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return seen[0];
    }

    @Test public void flatLoopsRetainIncomingLocalsEvenWhenWritesAreSkipped() {
        var g = org.luajvm.vm.LuaPlatform.bareGlobals();
        try {
            var out = g.execute("""
                    local a,b,c=-114,41,0.25
                    for i=1,4 do a=a+i end
                    for i=1,4 do if i==5 then b=i end end
                    for i=1,4 do c=c+i end
                    return a,b,c
                    """);
            assertEquals(-104L, out.arg(1).tolong());
            assertEquals(41L, out.arg(2).tolong());
            assertEquals(10.25, out.arg(3).todouble(), 0.0);
        } finally { g.close(); }
    }

    @Test(timeout = 10000) public void guardsAreCheckedAfterHeaderAndBeforeAnyWork() {
        for (var source : List.of(
                FOLD + "return sum(500),sum(0),sum('2.5')",
                "local s=0 for i=1,4000 do local a=i*2 local b=a+1 local c=b+s s=c end return s",
                "local s=1.25 for i=1,3,0.5 do local a=i*i local b=a+s s=b end return s",
                "local function half(x) return x*0.5 end local s=0 for i=1,10 do s=s+half(i) end return s",
                """
                local a={{1,2},{3,4}}
                local b={{0.5,2},{3,1.25}}
                local c={{0,0},{0,0}}
                for i=1,2 do
                    for j=1,2 do
                        for k=1,2 do c[i][j]=c[i][j]+a[i][k]*b[k][j] end
                    end
                end
                return c[1][1],c[1][2],c[2][1],c[2][2]
                """,
                FOLD + "local a=sum(3) inc=function(x) return x*0.5,42 end return a,sum(3)",
                """
                local function f(x) return x*2 end
                local n=0
                local function limit()
                    f=function(x) n=n+1 return x+1,42 end
                    return 3
                end
                local total=0
                for i=1,limit() do total=total+f(i) end
                return total,n
                """,
                """
                local function scale(a,b) return a*b end
                local s=2
                for i=5,-1,-2 do s=scale(s,i)+scale(i,i) end
                for i=1,4 do s+=i end
                return s
                """,
                "local s=1.25 for i=1,5 do s=s+i end return s",
                "local s=0 for i=1,3,0.5 do s=s+i end return s",
                "local s=0 local function see() return s end for i=1,5 do s=s+i end return see()",
                "local s=1 for i=0x7ffffffffffffffe,0x7fffffffffffffff do s=s*i end return s")) {
            BackendParity.compare("fold.lua", source, BackendParity.DIRECT,
                    (globals, name, code) -> new DynamicClassTest.Loader().run(globals, code));
        }
    }
}
