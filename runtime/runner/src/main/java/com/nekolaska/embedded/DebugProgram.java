package com.nekolaska.embedded;

import com.nekolaska.compiler.DirectBytecode;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Only compile source received in this session. Do not accept cached or caller-provided bytecode. */
final class DebugProgram {
    static final class CompilationFailure extends IllegalArgumentException {
        final String path;
        final int line;
        CompilationFailure(String path, DirectBytecode.Rejected problem) {
            super(path + ":" + problem.getLine() + "  " + problem.getMessage(), problem);
            this.path = path;
            this.line = problem.getLine();
        }
    }

    private final String entry;
    private final byte[] chunk;
    private final ModuleBundle dependencies;

    private DebugProgram(String entry, byte[] chunk, ModuleBundle dependencies) {
        this.entry = entry;
        this.chunk = chunk;
        this.dependencies = dependencies;
    }

    static DebugProgram compile(String entry, Map<String, String> sources) {
        var compiled = new LinkedHashMap<String, byte[]>();
        for (var file : sources.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            try {
                compiled.put(file.getKey(), DirectBytecode.compileDebug(file.getKey(), file.getValue()));
            } catch (DirectBytecode.Rejected problem) {
                throw new CompilationFailure(file.getKey(), problem);
            }
        }
        byte[] entryCode = compiled.remove(entry);
        try {
            var modules = ModuleBundle.compiled(path -> new ByteArrayInputStream(
                    compiled.get(path.substring(0, path.length() - 1))), compiled.keySet().toArray(new String[0]));
            return new DebugProgram(entry, entryCode, modules);
        } catch (IOException invalid) {
            throw new IllegalArgumentException(invalid.getMessage(), invalid);
        }
    }

    LuaFunction install(Globals state) {
        dependencies.install(state);
        // The bundled require closure owns the private package table. No mutable search paths.
        state.set("package", LuaValue.NIL);
        return state.loadBytes(chunk, "@" + entry, "b", state).checkfunction(1);
    }
}
