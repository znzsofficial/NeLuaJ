package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Status
import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.language.NeLuaSource

/** Shared emission boundary. The caller supplies a bound APPLICATION unit and
 * chooses the diagnostic transport. No Android or desktop application APIs. */
object DirectBytecode {
    class Rejected internal constructor(val status: Status, val line: Int, message: String) :
        RuntimeException(message)

    fun emit(name: String, input: CompilerInput.Locals): ByteArray =
        DirectEmitter(VmCode(name, input.source), input.metadata, variadic = Value.Varargs.CHUNK).compile(input)

    /** Debug sessions only. The caller owns path and project-graph validation.
     * Do not reuse this result for the application bytecode cache. */
    @JvmStatic fun compileDebug(path: String, source: String): ByteArray = try {
        val analysis = NeLuaSource.analyze(source)
        val prepared = Preparation.prepare(source, Dialect.APPLICATION, analysis)
        val input = prepared.input as? CompilerInput.Locals ?: run {
            val issue = prepared.issue
            throw Rejected(prepared.status, NeLuaSource.line(source, issue?.offset ?: 0),
                issue?.message ?: "Invalid application source")
        }
        val debug = VmDebugLocals(requireNotNull(analysis.parsed).tokens)
        DirectEmitter(VmCode(path, source, debug), input.metadata, variadic = Value.Varargs.CHUNK).compile(input)
    } catch (_: StackOverflowError) {
        throw Rejected(Status.LIMIT, 1, "Compiler stack limit")
    }
}
