package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class CompiledIndexTest {
    private static final BackendParity.Target CLASS =
            (g, name, source) -> new DynamicClassTest.Loader().run(g, source);

    @Test public void indexedAccumulationPreservesOverflowAndOrder() {
        BackendParity.compare("product.lua", """
                local slots = {{0.5}}
                local steps = 0
                local function term(x)
                    steps = steps + 1
                    return x
                end
                for k=1,3 do
                    slots[1][1] = slots[1][1] + term(k) * term(0.25)
                end
                local overflow = 1.0 + 9223372036854775807 * 2
                local rounded = -1.0 + 1.0000000000000002 * 0.9999999999999999
                return slots[1][1],steps,overflow,rounded,slots[4294967297]
                """, BackendParity.DIRECT, CLASS);
    }

    @Test public void absentSlotsAndProductsPreserveMetamethods() {
        BackendParity.compareWithHost("metaproduct.lua", """
                local t=java
                t[2]=t[1]+t*t
                return t[3], t[4]
                """, g -> {
            var objects = g.execute("""
                local calls=0
                local t={0,0,0,0}
                local mt={
                    __index=function(t,k) return 4 end,
                    __mul=function(x,y) calls=calls+1 return 3 end,
                    __newindex=function(t,k,v) t[3]=v t[4]=calls end
                }
                t[1]=nil t[2]=nil
                return t,mt
                """);
            objects.arg1().setmetatable(objects.arg(2));
            g.set("java", objects.arg1());
        }, BackendParity.DIRECT, CLASS);
    }

    @Test public void generatedBracketOperationsUseGuardedAccessors() {
        var reader = new ClassReader(PhoneClassCompiler.compile("array.lua",
                "local a=java a[0]=1 a[1]+=a[0] return a[1]").bytecode());
        var methods = new HashSet<String>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String method, String descriptor,
                                                       String signature, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitMethodInsn(int opcode, String owner, String name,
                                                          String desc, boolean itf) {
                        if (opcode == INVOKESTATIC && owner.equals("org/luajvm/bind/CompiledIndex"))
                            methods.add(name);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        assertEquals(Set.of("get", "set"), methods);
    }

    @Test public void arrayAndListUseZeroBasedIndicesAndPreserveNativeTypes() {
        String source = """
                local a=java
                local before=a[0]
                a[1],a[0]=a[0],a[1]
                local reads=0
                local function index() reads=reads+1 return 1 end
                a[index()]+=2
                return before,a[0],a[1],reads,a[-1],a[2],a[4294967296]
                """;
        BackendParity.compareWithHost("array.lua", source,
                g -> g.set("java", Coercion.toLua(g, new int[]{40, -9})), BackendParity.DIRECT, CLASS);
        BackendParity.compareWithHost("list.lua", source,
                g -> g.set("java", Coercion.toLua(g, new ArrayList<>(List.of(40, -9)))), BackendParity.DIRECT, CLASS);
        BackendParity.compareWithHost("double.lua", source,
                g -> g.set("java", Coercion.toLua(g, new double[]{-0.0, Double.NaN})), BackendParity.DIRECT, CLASS);
        BackendParity.compareWithHost("double.lua", "local a=java a[0]=42 a[1]=3.5 return a[0],a[1]",
                g -> g.set("java", Coercion.toLua(g, new double[2])), BackendParity.DIRECT, CLASS);
        BackendParity.compareWithHost("int.lua", "local a=java a[0]=3.5 return a[0]",
                g -> g.set("java", Coercion.toLua(g, new int[1])), BackendParity.DIRECT, CLASS);
    }

    private static void compareArray(Supplier<Object> create, String source) {
        BackendParity.compareWithHost("primitive.lua", source,
                g -> g.set("java", Coercion.toLua(g, create.get())), BackendParity.DIRECT, CLASS);
    }

    @Test public void primitiveReadsAndWritesRetainSignednessAndSpecialValues() {
        String swap = """
                local a=java
                a[0],a[1]=a[1],a[0]
                return a[0],a[1],a[2],a[-1],a[4294967296]
                """;
        compareArray(() -> new long[]{Long.MIN_VALUE, Long.MAX_VALUE}, swap);
        compareArray(() -> new short[]{Short.MIN_VALUE, Short.MAX_VALUE}, swap);
        compareArray(() -> new byte[]{Byte.MIN_VALUE, Byte.MAX_VALUE}, swap);
        compareArray(() -> new char[]{Character.MIN_VALUE, Character.MAX_VALUE}, swap);
        compareArray(() -> new boolean[]{false, true}, swap);
        compareArray(() -> new float[]{-0.0f, Float.NaN}, swap);
        compareArray(() -> new float[]{Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}, swap);
        compareArray(() -> new float[3], """
                local a=java
                a[0]=16777217
                a[1]=1.1
                a[2]=4611686293305294849
                return a[0],a[1],a[2]
                """);
        // Non-integer inputs still go through the bridge's normal conversions.
        compareArray(() -> new byte[1], "java[0]=3.5 return java[0]");
        compareArray(() -> new boolean[2], "java[0]=0 java[1]=nil return java[0],java[1]");
    }

    private static void rejectWrite(Object array, String index, String value) {
        Object original = Array.get(array, 0);
        String source = "local a=java\na[" + index + "]=" + value;
        for (var target : List.of(BackendParity.DIRECT, CLASS)) {
            var g = LuaPlatform.bareGlobals();
            try {
                g.set("java", Coercion.toLua(g, array));
                assertThrows(source, LuaError.class, () -> target.run(g, "bounds.lua", source));
                assertEquals(source, original, Array.get(array, 0));
            } finally { g.close(); }
        }
    }

    @Test public void narrowIntegerAndArrayBoundsNeverWrap() {
        rejectWrite(new byte[1], "0", "128");
        rejectWrite(new byte[1], "0", "-129");
        rejectWrite(new short[1], "0", "32768");
        rejectWrite(new short[1], "0", "-32769");
        rejectWrite(new char[1], "0", "65536");
        rejectWrite(new char[1], "0", "-1");
        for (Object array : List.of(new byte[1], new short[1], new char[1], new long[1],
                new float[1], new boolean[1])) {
            for (String index : List.of("-1", "1", "4294967296"))
                rejectWrite(array, index, array instanceof boolean[] ? "true" : "42");
        }
    }

    @Test public void primitiveAccessNeverSkipsCustomIndexOrNewIndex() {
        for (var type : List.of(byte.class, short.class, char.class, long.class, float.class, boolean.class)) {
            String value = type == boolean.class ? "true" : "42";
            String source = "local a=java a[0]=" + value + " return a[0],a[1]";
            BackendParity.compareWithHost("meta.lua", source, g -> g.runGuarded(() -> {
                var wrapper = Coercion.toLua(g, Array.newInstance(type, 2));
                wrapper.setmetatable(g.execute("""
                        local saved
                        return {__index=function(t,k) if k==0 then return saved end return 'intercepted' end,
                                __newindex=function(t,k,v) saved=v end}
                        """).arg1());
                g.set("java", wrapper);
            }), BackendParity.DIRECT, CLASS);
        }
    }

    @Test public void invalidWritesNeverMutateOrWrapTheIndex() {
        for (String code : List.of("a[0]=2147483648", "a[4294967296]=7", "a[-1]=9", "a[1]=7")) {
            var g = LuaPlatform.bareGlobals();
            try {
                int[] data = {11};
                g.set("java", Coercion.toLua(g, data));
                assertThrows(LuaError.class, () -> new DynamicClassTest.Loader().run(g, "local a=java\n" + code));
                assertEquals(11, data[0]);
            } finally { g.close(); }
        }
    }

    @Test public void customMetatableInterceptsEvenAnInRangePrimitiveSlot() {
        var g = LuaPlatform.bareGlobals();
        try {
            int[] data = {11};
            var wrapped = Coercion.toLua(g, data);
            g.runGuarded(() -> {
                wrapped.setmetatable(g.execute("""
                        return { __index=function(t,k) return 41 end,
                                 __newindex=function(t,k,v) recorded=v end }
                        """).arg1());
                g.set("java", wrapped);
            });
            var out = new DynamicClassTest.Loader().run(g, "local a=java a[0]+=1 return a[0]");
            assertEquals(41, out.arg1().toint());
            assertEquals(42, g.get("recorded").toint());
            assertEquals(11, data[0]);
            var vm = g.execute("local a=java a[0]=a[0]+2 return a[0]");
            assertEquals(41, vm.arg1().toint());
            assertEquals(43, g.get("recorded").toint());
            assertEquals(11, data[0]);
        } finally { g.close(); }
    }
}
