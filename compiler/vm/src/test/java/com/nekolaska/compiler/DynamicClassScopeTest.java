package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.*;

public class DynamicClassScopeTest {
    private static void compare(String source) {
        BackendParity.compare("pattern.lua", source, BackendParity.DIRECT,
                (globals, name, code) -> new DynamicClassTest.Loader().run(globals, code));
    }

    @Test public void nestedReadsUseOuterBindingsAndOneSourceEvaluation() {
        compare("""
                --!nelua
                local count,x = 0,17
                local function source(n)
                    count += 1
                    return {pair={n,{value=false}},title='ok'},'ignored'
                end
                local {pair=[x,{value=y}],title,missing} = source(x)
                return count,x,y,title,missing
                """);
    }

    @Test(timeout = 10000) public void repeatTestSeesCurrentBindingsAndEscapedCellsSurviveReusedSlots() {
        compare("""
                --!nelua
                local n,t = 0,{}
                repeat
                    n += 1
                    local [x,done] = {n,n==3}
                    t[n] = function() return x end
                    if n==2 then continue end
                until done
                do local [x,y]={8,9} t[4]=function() return x,y end end
                return t[1](),t[2](),t[3](),t[4]()
                """);
    }

    @Test public void siblingBlocksHaveBoundedJvmLocals() {
        var result = JvmClassBackend.compileDynamic("slots.lua",
                "do local n=1 end\n".repeat(300) + "return 7");
        assertTrue(result.toString(), result instanceof JvmClassBackend.Compiled);
        int[] slots = {0};
        new ClassReader(((JvmClassBackend.Compiled) result).bytecode()).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                       String signature, String[] exceptions) {
                if (!name.equals("run")) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitMaxs(int stack, int locals) { slots[0] = Math.max(slots[0], locals); }
                };
            }
        }, 0);
        assertEquals(4, slots[0]); // Globals, loader arguments, source line, reused lexical slot.
    }

    @Test public void unsupportedCleanupInDeadBranchReportsSourceLocation() {
        var result = JvmClassBackend.compileDynamic("unsupported.lua", "if false then\ndefer print(1)\nend");
        assertTrue(result.toString(), result instanceof LuaCompiler.Failure);
        var failure = (LuaCompiler.Failure) result;
        assertEquals(LuaCompiler.Stage.TARGET, failure.stage());
        assertEquals(Integer.valueOf(2), failure.originalLine());
    }
}
