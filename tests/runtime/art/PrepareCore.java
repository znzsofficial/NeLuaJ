package org.luajvm.rewriter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

/** Host tool only. Same call sites as the pinned core-android build, using its actual rewriter. */
public final class PrepareCore {
    public static void main(String[] args) throws Exception {
        var rewriter = new CoreRewriter(List.of(
            new Rewrite("java/io/InputStream", "readAllBytes", "readAllBytes", "java/io/InputStream"),
            new Rewrite("java/io/OutputStream", "nullOutputStream", "nullOutputStream", null, true),
            new Rewrite("java/lang/reflect/Executable", "getParameterTypes", "parameterTypes", "java/lang/reflect/Member"),
            new Rewrite("java/lang/reflect/Executable", "getModifiers", "modifiers", "java/lang/reflect/Member"),
            new Rewrite("java/io/ByteArrayOutputStream", "toString", "toString", "java/io/ByteArrayOutputStream", false, "Ljava/nio/charset/Charset;"),
            new Rewrite("java/lang/ThreadLocal", "withInitial", "withInitial", null, true, "Ljava/util/function/Supplier;"),
            new Rewrite("java/util/Arrays", "equals", "equals", null, true, "[BII[BII")
        ), "org/luajvm/android/compat/JavaApiCompat");
        try (var files = Files.walk(Path.of(args[0]))) {
            for (var file : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                // The upstream compatibility pass discards stack maps. Compute them
                // after remapping, with the original hierarchy on the tool classpath.
                var reader = new ClassReader(rewriter.rewrite(Files.readAllBytes(file)));
                var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
                reader.accept(writer, 0);
                Path dest = Path.of(args[1]).resolve(Path.of(args[0]).relativize(file));
                Files.createDirectories(dest.getParent());
                Files.write(dest, writer.toByteArray());
            }
        }
    }
}
