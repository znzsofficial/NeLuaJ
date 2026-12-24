package com.nekolaska.editor

/** One bounded in-memory check. The source set fixes the dialect, never retry another parser. */
object LuaSyntax {
    const val MAX_BYTES = com.nekolaska.language.LuaLexer.MAX_BYTES
    const val ENGINE = BufferParser.ENGINE

    enum class Status { OK, ERROR, UNAVAILABLE }
    data class Result @JvmOverloads constructor(
        val status: Status, val line: Int, val message: String, val offset: Int = -1
    )

    private val unavailable = Result(Status.UNAVAILABLE, 0, "")

    @JvmStatic
    fun check(source: String): Result {
        if (source.length > MAX_BYTES || '\u0000' in source) return unavailable
        val text = source.removePrefix("\uFEFF")
        if (text.startsWith('\u001b') || !Charsets.UTF_8.newEncoder().canEncode(text)) return unavailable
        // An optional UTF-8 BOM still counts towards the snapshot limit.
        if (source.length > MAX_BYTES / 3 && source.toByteArray().size > MAX_BYTES) return unavailable
        return try {
            val result = BufferParser.check(text)
            if (result.offset < 0 || text.length == source.length) result
            else result.copy(offset = result.offset + 1)
        } catch (_: StackOverflowError) {
            unavailable
        } catch (_: Exception) {
            // An internal compiler failure is neither a source diagnostic nor a pass.
            unavailable
        }
    }
}
