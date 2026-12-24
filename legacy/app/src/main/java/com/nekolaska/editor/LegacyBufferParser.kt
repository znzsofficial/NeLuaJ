package com.nekolaska.editor

import org.luaj.Globals
import org.luaj.LuaSyntaxError
import org.luaj.compiler.LuaC

/** Selected by the legacy app source set only. Never run the resulting chunk. */
internal object BufferParser {
    const val ENGINE = "LuaJ++"
    private const val MAX_MESSAGE = 500
    private val location = Regex("""^(?:@?editor\.lua:\s*)?(\d+):\s*(?:syntax error:\s*)?""")

    fun check(text: String): LuaSyntax.Result = try {
        val globals = Globals()
        LuaC.install(globals)
        globals.load(text.byteInputStream(), "@editor.lua", "t", globals)
        LuaSyntax.Result(LuaSyntax.Status.OK, 0, "")
    } catch (error: LuaSyntaxError) {
        diagnostic(error.message.orEmpty())
    }

    private fun diagnostic(message: String): LuaSyntax.Result {
        val first = message.substringBefore('\n').substringBefore('\r').trim()
        val prefix = location.find(first)
        val line = prefix?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val detail = first.drop(prefix?.value?.length ?: 0).trim().ifEmpty { "syntax error" }
        var end = minOf(detail.length, MAX_MESSAGE)
        if (detail[end - 1].isHighSurrogate()) end--
        return LuaSyntax.Result(LuaSyntax.Status.ERROR, line, detail.substring(0, end))
    }
}
