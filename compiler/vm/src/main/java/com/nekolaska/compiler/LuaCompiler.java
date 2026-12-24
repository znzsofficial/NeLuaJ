package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering;
import java.util.Objects;

/** Text-only compiler. Never install host libraries, invoke the chunk or retry a different dialect. */
public final class LuaCompiler {
    private LuaCompiler() {}

    public sealed interface Result permits Artifact, Failure {}
    public non-sealed interface Artifact extends Result { String name(); }

    @FunctionalInterface
    interface Backend { Result emit(String name, CompilerInput input); }
    public enum Stage { FRONTEND, TARGET }

    /** Missing locations stay unknown. A target error line cannot establish a source column. */
    public record Failure(Stage stage, LuaLocalLowering.Status status, String message,
                          Integer generatedLine, Integer originalLine) implements Result {}

    /** Debug bytecode for this runtime only. No Globals or closures survive compilation. */
    public static final class Compiled implements Artifact {
        private final byte[] bytes;
        private final LuaLocalLowering.Result sourceMap;
        private final String name;

        Compiled(String name, byte[] bytes, LuaLocalLowering.Result sourceMap) {
            this.name = name;
            this.bytes = bytes;
            this.sourceMap = sourceMap;
        }

        public String name() { return name; }
        public byte[] bytecode() { return bytes.clone(); }
        public Integer originalLine(int line) { return sourceMap.originalLine(line); }
        public Integer originalOffset(int offset) { return sourceMap.originalOffset(offset); }
    }

    public static Result compile(String name, String source, LuaLocalLowering.Dialect dialect) {
        return compile(name, source, dialect, LuaVmBackend::emit);
    }

    static Result compile(String name, String source, LuaLocalLowering.Dialect dialect, Backend backend) {
        Objects.requireNonNull(backend);
        Objects.requireNonNull(source);
        Objects.requireNonNull(dialect);
        if (name.isBlank() || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Expected a virtual source name");
        }
        var prepared = Preparation.prepare(source, dialect);
        if (prepared.getInput() == null) {
            var status = prepared.getStatus();
            return new Failure(Stage.FRONTEND, status, status.name(), null, null);
        }
        return backend.emit(name, prepared.getInput());
    }
}
