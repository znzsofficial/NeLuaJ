package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.NeLuaSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** APPLICATION source to a single dynamic JVM class. Never loads or runs the generated code. */
public final class PhoneClassCompiler {
    private PhoneClassCompiler() {}

    public static final class Compiled {
        private final String binaryName;
        private final byte[] bytes;
        private final List<Integer> lines;

        Compiled(String binaryName, byte[] bytes, List<Integer> lines) {
            this.binaryName = binaryName;
            this.bytes = bytes;
            this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        }

        public String binaryName() { return binaryName; }
        public byte[] bytecode() { return bytes.clone(); }
        public List<Integer> functionLines() { return lines; }
    }

    public static Compiled compile(String name, String source) {
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("Expected a virtual source name");
        for (int i = 0; i < name.length(); i++)
            if (Character.isISOControl(name.charAt(i))) throw new IllegalArgumentException("Invalid source name");
        if (source == null) throw new IllegalArgumentException(name + ": Missing source");
        var prepared = Preparation.prepare(source, Dialect.APPLICATION);
        if (prepared.getInput() == null) {
            var issue = prepared.getIssue();
            if (issue == null) throw new IllegalArgumentException(name + ": " + prepared.getStatus());
            throw new IllegalArgumentException(name + ":" + NeLuaSource.line(source, issue.getOffset())
                    + ": " + issue.getMessage());
        }
        return emit(name, (CompilerInput.Locals) prepared.getInput());
    }

    /** Bound and dependency-checked by PhoneDirect. No second parse or VM emission. */
    static Compiled emit(String name, CompilerInput.Locals input) {
        return emit(name, input, Collections.emptyMap());
    }

    static Compiled emit(String name, CompilerInput.Locals input, java.util.Map<String, ModuleLeaf> exports) {
        try {
            return DynamicClassEmitter.emit(name, input, exports);
        } catch (DynamicClassEmitter.Rejected e) {
            String location = e.line == null ? name : name + ":" + e.line;
            throw new IllegalArgumentException(location + ": " + e.getMessage(), e);
        }
    }

    static String dynamicName(String path, String source) {
        return binaryName(path, source) + "_Dynamic";
    }

    // Keep the established desktop binary identity without java.util.HexFormat on Android.
    static String binaryName(String name, String source) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(name.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            byte[] hash = digest.digest(source.getBytes(StandardCharsets.UTF_8));
            var binary = new StringBuilder("com.nekolaska.generated.Chunk_");
            for (int i = 0; i < 16; i++) {
                binary.append(Character.forDigit((hash[i] & 255) >>> 4, 16));
                binary.append(Character.forDigit(hash[i] & 15, 16));
            }
            return binary.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
