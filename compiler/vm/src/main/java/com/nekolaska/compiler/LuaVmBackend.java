package com.nekolaska.compiler;

import com.nekolaska.compiler.LuaCompiler.*;
import com.nekolaska.editor.LuaLocalLowering;
import org.luajvm.compiler.Lexer;
import org.luajvm.core.LuaClosure;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaChunk;
import org.luajvm.vm.LuaPlatform;

import java.nio.charset.StandardCharsets;

/** The only backend that needs Lua source emission and the upstream VM. */
final class LuaVmBackend {
    private LuaVmBackend() {}

    static Result emit(String name, CompilerInput input) {
        var map = LuaLocalLowering.render(input);
        if (map.getStatus() != LuaLocalLowering.Status.OK) {
            return new Failure(Stage.TARGET, map.getStatus(), map.getStatus().name(), null, null);
        }
        var g = LuaPlatform.bareGlobals();
        try {
            // Pin the upstream default per compilation, independent of any Android SPI.
            g.config = null;
            var bytes = map.getCode().getBytes(StandardCharsets.UTF_8);
            var fn = (LuaClosure) g.loadBytes(bytes, "@" + name, "t", g).arg1();
            return new Compiled(name, LuaChunk.dump(fn.p, false), map);
        } catch (LuaError error) {
            if (error instanceof Lexer.SourceError located && located.source.equals("@" + name)) {
                return new Failure(Stage.TARGET, LuaLocalLowering.Status.REJECTED,
                        name + ":" + located.line + ": " + located.detail,
                        located.line, map.originalLine(located.line));
            }
            return new Failure(Stage.TARGET, LuaLocalLowering.Status.REJECTED,
                    String.valueOf(error.getMessage()), null, null);
        } catch (StackOverflowError exhausted) {
            return new Failure(Stage.TARGET, LuaLocalLowering.Status.LIMIT, "Compiler stack limit", null, null);
        } finally {
            g.close();
        }
    }
}
