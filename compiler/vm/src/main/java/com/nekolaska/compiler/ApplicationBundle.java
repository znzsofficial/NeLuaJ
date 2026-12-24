package com.nekolaska.compiler;

import com.nekolaska.artifact.BundleReader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

/** Optional packaging handoff. Ordinary runtime projects do not require a sidecar. */
public final class ApplicationBundle {
    private ApplicationBundle() {}

    public static ApplicationCompiler.Result export(Path input, Path output) throws IOException {
        return export(input, output, ApplicationCompiler.Target.SOURCE);
    }

    public static ApplicationCompiler.Result export(Path input, Path output, ApplicationCompiler.Target target) throws IOException {
        ApplicationCompiler.Result result = ApplicationCompiler.project(input, output, target);
        if (result.ok()) {
            Files.write(output.resolve(BundleReader.MANIFEST), manifest(result), StandardOpenOption.CREATE_NEW);
        }
        return result;
    }

    /** Derive checksums from the compilation snapshot, never from unverified files on disk. */
    public static byte[] manifest(ApplicationCompiler.Result result) throws IOException {
        if (!result.ok()) throw new IOException("Compilation failed");
        Map<String, byte[]> payload = new LinkedHashMap<>();
        StringBuilder index = new StringBuilder();
        result.artifacts().forEach((path, compiled) -> {
            payload.put(path + "c", compiled.bytecode());
            index.append(path).append('\n');
        });
        payload.put(BundleReader.INDEX, index.toString().getBytes(StandardCharsets.US_ASCII));
        return BundleReader.manifest(payload);
    }
}
