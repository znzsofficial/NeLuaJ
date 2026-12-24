package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering
import com.nekolaska.editor.LuaLocalLowering.Status

/** Explicit experimental target. No text emission or fallback to the legacy compiler. */
object DirectVmBackend {
    @JvmStatic fun compile(name: String, source: String): LuaCompiler.Result =
        LuaCompiler.compile(name, source, LuaLocalLowering.Dialect.APPLICATION, ::emit)

    @JvmStatic @JvmName("emit")
    internal fun emit(name: String, input: CompilerInput): LuaCompiler.Result = try {
        val chunk = input as CompilerInput.Locals
        val bytes = DirectBytecode.emit(name, chunk)
        LuaCompiler.Compiled(name, bytes, LuaLocalLowering.identity(chunk.source))
    } catch (e: DirectBytecode.Rejected) {
        LuaCompiler.Failure(LuaCompiler.Stage.TARGET, e.status, "$name:${e.line}: ${e.message}", null, e.line)
    } catch (_: StackOverflowError) {
        LuaCompiler.Failure(LuaCompiler.Stage.TARGET, Status.LIMIT, "Compiler stack limit", null, null)
    }
}
