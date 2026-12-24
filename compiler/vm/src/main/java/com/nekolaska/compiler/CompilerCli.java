package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.LuaLexer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Explicit file or project root. No script execution or implicit fallback. */
public final class CompilerCli {
    private CompilerCli() {}

    public static void main(String[] args) {
        try {
            boolean direct = args.length > 0 && args[args.length - 1].equals("--direct");
            var target = direct ? ApplicationCompiler.Target.DIRECT : ApplicationCompiler.Target.SOURCE;
            int count = args.length - (direct ? 1 : 0);
            if (count == 2 && args[0].equals("check")) {
                report(ApplicationCompiler.check(Path.of(args[1]), target));
            } else if (count == 3 && args[0].equals("bundle")) {
                report(ApplicationBundle.export(Path.of(args[1]), Path.of(args[2]), target));
            } else if (args.length == 2 && args[0].equals("verify")) {
                System.out.println(com.nekolaska.artifact.BundleReader.read(Path.of(args[1])).keySet());
            } else if (count == 3 && args[0].equals("project")) {
                report(ApplicationCompiler.project(Path.of(args[1]), Path.of(args[2]), target));
            } else if (!direct && args.length == 3 && !args[0].equals("check")) {
                System.out.println(compile(args[0], Path.of(args[1]), Path.of(args[2])));
            } else {
                System.err.println("Usage: compiler <vm|vm-local|vm-direct|jvm|jvm-dynamic> <file> <output-directory>\n"
                        + "       compiler check <source-root> [--direct]\n"
                        + "       compiler <project|bundle> <source-root> <new-directory> [--direct]\n"
                        + "       compiler verify <bundle-directory>");
                System.exit(2);
            }
        } catch (IOException | IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    private static void report(ApplicationCompiler.Result result) throws IOException {
        for (var module : result.reports()) {
            System.out.println(module.path() + " imports=" + module.imports() + " awaits=" + module.suspensions().size());
            for (var frame : module.frames()) {
                System.out.println("  function=" + frame.functionOffset() + " slots=" + frame.capacity()
                        + " resume=" + frame.offsets());
            }
            for (var site : module.suspensions()) {
                System.out.println("  @" + site.offset() + " " + site.results() + " locals=" + site.locals()
                        + " cells=" + site.cells() + " temporaries=" + site.temporaryCount());
            }
        }
        for (var error : result.diagnostics()) {
            String line = error.originalLine() == null ? "" : ":" + error.originalLine();
            System.err.println(error.path() + line + " [" + error.stage() + "/" + error.status() + "] " + error.message());
        }
        if (!result.ok()) throw new IOException("Project failed: " + result.diagnostics().size() + " diagnostics");
    }

    static String readSource(Path input) throws IOException {
        if (!Files.isRegularFile(input)) throw new IOException("Expected a source file: " + input);
        byte[] bytes;
        try (var stream = Files.newInputStream(input)) {
            bytes = stream.readNBytes(LuaLexer.MAX_BYTES + 1);
        }
        if (bytes.length > LuaLexer.MAX_BYTES) throw new IOException("Source exceeds 128 KiB");
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    static Path compile(String target, Path input, Path directory) throws IOException {
        String source = readSource(input);
        String name = input.getFileName().toString();
        var result = switch (target) {
            case "vm" -> LuaCompiler.compile(name, source, Dialect.STANDARD);
            case "vm-local" -> LuaCompiler.compile(name, source, Dialect.LOCAL_PLUS);
            case "vm-direct" -> DirectVmBackend.compile(name, source);
            case "jvm-dynamic" -> JvmClassBackend.compileDynamic(name, source);
            case "jvm" -> JvmClassBackend.compile(name, source);
            default -> throw new IllegalArgumentException("Unknown target: " + target);
        };
        Path file;
        byte[] output;
        if (result instanceof JvmClassBackend.Compiled compiled) {
            file = directory.resolve(compiled.binaryName().replace('.', '/') + ".class");
            output = compiled.bytecode();
        } else if (result instanceof LuaCompiler.Compiled compiled) {
            file = directory.resolve(name + ".luac");
            output = compiled.bytecode();
        } else if (result instanceof LuaCompiler.Failure failure) {
            throw new IOException(input + " [" + failure.stage() + "/" + failure.status() + "] " + failure.message());
        } else {
            throw new IOException("Unknown artifact");
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        return Files.write(file, output, StandardOpenOption.CREATE_NEW);
    }
}
