package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.language.ApplicationGraph
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.RunDiagnostic
import java.io.IOException

/** Android snapshot entry. No desktop filesystem APIs, class emitter or VM execution. */
object PhoneDirect {
    @JvmStatic @Throws(IOException::class)
    fun prepare(path: String, source: String, graph: ApplicationGraph): CompilerInput.Locals {
        val prepared = Preparation.prepare(source, Dialect.APPLICATION)
        val input = prepared.input as? CompilerInput.Locals ?: run {
            val issue = prepared.issue ?: throw IOException("$path: ${prepared.status}")
            throw RunDiagnostic.failure(path, NeLuaSource.line(source, issue.offset), issue.message)
        }
        validateImports(path, input.metadata.imports, graph)
        return input
    }

    /** A cached chunk has static names, never a resolved module or a previous graph. */
    @JvmStatic @Throws(IOException::class)
    fun validateImports(path: String, imports: Set<String>, graph: ApplicationGraph) {
        for (dependency in imports) {
            graph.dependency(dependency)?.let { throw IOException("$path: ${it.message}") }
        }
    }

    @JvmStatic @Throws(IOException::class)
    fun compile(path: String, source: String, graph: ApplicationGraph): ByteArray =
        emit(path, prepare(path, source, graph))

    @JvmStatic @Throws(IOException::class)
    fun emit(path: String, input: CompilerInput.Locals): ByteArray {
        try {
            return DirectBytecode.emit(path, input)
        } catch (e: DirectBytecode.Rejected) {
            throw RunDiagnostic.failure(path, e.line, e.message ?: "Compilation failed", e)
        } catch (e: StackOverflowError) {
            throw IOException("$path: Compiler stack limit", e)
        }
    }
}
