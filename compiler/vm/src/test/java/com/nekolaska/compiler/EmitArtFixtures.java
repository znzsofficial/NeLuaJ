package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** Emits only the hand-written cases below. Never add project inputs to this runner. */
public final class EmitArtFixtures {
    private record Example(String name, String source, long expected) {}

    private static final List<Example> CASES = List.of(
        new Example("update", "local n=2 n+=3*4 return n", 14),
        new Example("shadow", "local x=7 do local x=x+1 x+=3 end return x", 7),
        new Example("outer", "local n=9 do local x=5 n+=x*(-2) end return n", -1),
        new Example("wide", "local x=4294967297 x=x*2 return x-1", 8589934593L),
        new Example("wrap", "local x=9223372036854775807 x+=1 return x", Long.MIN_VALUE),
        new Example("order", "local a=3 local a,b=7,a*4 return a+b", 19),
        new Example("factorial", "local function f(x) if x<=1 then return 1 else return x*f(x-1) end end return f(6)", 720),
        new Example("loop", "local i,n=0,0 while i<5 do i+=1 if i>2 then n+=i end end return n", 12),
        new Example("cells", "local n=2 local function bump(x) n+=x return n end local function call(x) return bump(x) end return call(3)+bump(4)", 14)
    );

    public static void main(String[] args) throws Exception {
        Path output = Files.createDirectories(Path.of(args[0]));
        StringBuilder calls = new StringBuilder();
        try (var classes = new JarOutputStream(Files.newOutputStream(output.resolve("cases.jar")))) {
            for (var example : CASES) {
                String name = example.name + ".lua";
                var vmResult = LuaCompiler.compile(name, example.source, Dialect.LOCAL_PLUS);
                var jvmResult = JvmClassBackend.compile(name, example.source);
                if (!(vmResult instanceof LuaCompiler.Compiled vm) || !(jvmResult instanceof JvmClassBackend.Compiled jvm))
                    throw new AssertionError(example.name + " " + vmResult + " " + jvmResult);
                var entry = new JarEntry(jvm.binaryName().replace('.', '/') + ".class");
                entry.setTime(0);
                classes.putNextEntry(entry);
                classes.write(jvm.bytecode());
                classes.closeEntry();
                calls.append("check(\"").append(name).append("\", ").append(example.expected)
                    .append("L, ").append(jvm.binaryName()).append(".run(), \"")
                    .append(Base64.getEncoder().encodeToString(vm.bytecode())).append("\");\n");
            }
        }
        Files.writeString(output.resolve("GeneratedCases.java"), """
            package com.nekolaska.probe;
            final class GeneratedCases extends DualPathChecks {
                static void run() {
            """ + calls + "}\n}\n");
        emitDynamic(output);
    }

    // Kept separate so the integer-only dalvikvm and host JAR paths stay unchanged.
    private static void emitDynamic(Path output) throws Exception {
        String source = """
                --!nelua
                local point = java.new('android.graphics.Point', '(int,int)', 5, 8)
                local t = {ok=false}
                local fallback = t?.ok ?? java.bind('invalid.name')
                local z = java.call(point, 'offset(int,int)', 2, 1)
                local sum=0
                for i=1,9,2 do
                    if i==3 then continue end
                    if i==9 then break end
                    sum+=i
                end
                return '点' .. point.x, point.y * 0.5, fallback, nil, sum
                """;
        var result = JvmClassBackend.compileDynamic("androidMixed.lua", source);
        if (!(result instanceof JvmClassBackend.Compiled dynamic))
            throw new AssertionError("Dynamic ART sample: " + result);
        try (var classes = new JarOutputStream(Files.newOutputStream(output.resolve("dynamic.jar")))) {
            var entry = new JarEntry(dynamic.binaryName().replace('.', '/') + ".class");
            entry.setTime(0);
            classes.putNextEntry(entry);
            classes.write(dynamic.bytecode());
            classes.closeEntry();
        }
        Path generated = Files.createDirectories(output.resolve("android"));
        Files.writeString(generated.resolve("DynamicCases.java"), """
                package com.nekolaska.probe;
                final class DynamicCases {
                    static org.luajvm.core.Varargs run(org.luajvm.core.Globals state) {
                        return %s.run(state);
                    }
                }
                """.formatted(dynamic.binaryName()));
    }
}
