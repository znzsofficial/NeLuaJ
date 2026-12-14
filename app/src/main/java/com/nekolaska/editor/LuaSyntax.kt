package com.nekolaska.editor

import org.luaj.Globals
import org.luaj.LuaSyntaxError
import org.luaj.compiler.LuaC

/** Compile a bounded, in-memory editor snapshot. No project paths or libraries. */
object LuaSyntax {
    const val MAX_BYTES = 128 * 1024
    private const val MAX_MESSAGE = 500
    private val location = Regex("""^(?:@?editor\.lua:\s*)?(\d+):\s*(?:syntax error:\s*)?""")

    enum class Status { OK, ERROR, UNAVAILABLE }
    data class Result(val status: Status, val line: Int, val message: String)

    private val ok = Result(Status.OK, 0, "")
    private val unavailable = Result(Status.UNAVAILABLE, 0, "")

    @JvmStatic
    fun check(source: String): Result {
        if (source.length > MAX_BYTES || '\u0000' in source) return unavailable
        val text = source.removePrefix("\uFEFF")
        if (text.startsWith('\u001b') || !Charsets.UTF_8.newEncoder().canEncode(text)) return unavailable
        val bytes = text.toByteArray(Charsets.UTF_8)
        // An optional UTF-8 BOM still counts towards the snapshot limit.
        if (bytes.size + (if (text.length < source.length) 3 else 0) > MAX_BYTES) return unavailable
        return try {
            // Do not share the activity's Globals or TextWarrior's mutable parser.
            // LuaC creates a CompileState per call. Text-only load never calls the chunk.
            val globals = Globals()
            LuaC.install(globals)
            globals.load(bytes.inputStream(), "@editor.lua", "t", globals)
            ok
        } catch (error: LuaSyntaxError) {
            diagnostic(error.message.orEmpty())
        } catch (_: StackOverflowError) {
            unavailable
        } catch (_: Exception) {
            // An internal compiler failure is neither a source diagnostic nor a pass.
            unavailable
        }
    }

    private fun diagnostic(message: String): Result {
        val first = message.substringBefore('\n').substringBefore('\r').trim()
        val prefix = location.find(first)
        val line = prefix?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val detail = first.drop(prefix?.value?.length ?: 0).trim().ifEmpty { "syntax error" }
        var end = minOf(detail.length, MAX_MESSAGE)
        if (detail[end - 1].isHighSurrogate()) end--
        return Result(Status.ERROR, line, detail.substring(0, end))
    }
}
