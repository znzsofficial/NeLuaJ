package com.nekolaska.compiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** One compilation only. Selection happens on the same bound IR the VM validated.
 * Only one representation per module is shipped. The report stays outside assets. */
final class HybridModules {
    private final Map<String, JvmClassBackend.Compiled> classes = new LinkedHashMap<>();
    private final Map<String, String> reasons = new HashMap<>();
    private int remaining = 4 * 1024 * 1024;

    void consider(String path, CompilerInput input) {
        // This desktop one-pass exporter lacks PhoneBundle's dependency planning.
        if (input instanceof CompilerInput.Locals locals && !locals.getMetadata().getImports().isEmpty()) {
            reasons.put(path, "Module dependencies require synchronous graph validation");
            return;
        }
        var result = JvmClassBackend.emitDynamic(path, input);
        if (result instanceof LuaCompiler.Failure failure) {
            reasons.put(path, failure.status() + " " + Objects.toString(failure.originalLine(), "-")
                    + " " + failure.message().replaceAll("[\\p{Cntrl}]", " "));
            return;
        }
        var module = (JvmClassBackend.Compiled) result;
        int bytes = module.bytecode().length;
        if (bytes > remaining) {
            reasons.put(path, "Class budget exceeded");
            return;
        }
        remaining -= bytes;
        classes.put(path, module);
    }

    void write(Path stage, ApplicationCompiler.Result result) throws IOException {
        var assets = Files.createDirectory(stage.resolve("assets"));
        var classRoot = Files.createDirectory(stage.resolve("classes"));
        var report = new StringBuilder("module\ttarget\tdetail\n");
        var index = new StringBuilder();
        for (var entry : result.artifacts().entrySet()) {
            String path = entry.getKey();
            var chunk = classes.get(path);
            index.append(path);
            report.append(path);
            if (chunk == null) {
                writeFile(assets.resolve(path + "c"), entry.getValue().bytecode());
                report.append("\tVM\t").append(reasons.get(path));
            } else {
                String name = chunk.binaryName();
                writeFile(classRoot.resolve(name.replace('.', '/') + ".class"), chunk.bytecode());
                index.append('\t').append(name.substring(name.lastIndexOf('.') + 1));
                report.append("\tCLASS\t").append(name);
                for (int i = 0; i < chunk.functionLines().size(); i++)
                    report.append(" fn").append(i).append('@').append(chunk.functionLines().get(i));
            }
            index.append('\n');
            report.append('\n');
        }
        Files.writeString(stage.resolve("targets.tsv"), report, CREATE_NEW);
        Files.writeString(assets.resolve("modules.list"), index, CREATE_NEW);
    }

    private static void writeFile(Path path, byte[] bytes) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, bytes, CREATE_NEW);
    }
}
