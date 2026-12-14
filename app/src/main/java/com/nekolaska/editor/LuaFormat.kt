package com.nekolaska.editor

import com.androlua.layout.LayoutSource

/** Indent only proven code prefixes. Preserve every other UTF-16 unit verbatim. */
object LuaFormat {
    private val outdent = setOf("end", "until", "then", "else", "elseif", "case", "default",
        "catch", "finally", ")", "]", "}")

    /** Null means unsupported or unsafe. The caller must keep the original buffer. */
    @JvmStatic
    fun format(source: String, spaces: Int): String? {
        if (spaces !in 1..16 || source.length > LuaSyntax.MAX_BYTES) return null
        if (LuaSyntax.check(source).status != LuaSyntax.Status.OK) return null
        return try {
            val tokens = LayoutSource.sourceTokens(source)
            val scopes = LuaScopes(tokens)
            val output = StringBuilder(source.length)
            var copied = 0
            for ((i, token) in tokens.withIndex()) {
                if (i > 0 && tokens[i - 1].line == token.line) continue
                val start = maxOf(token.start - token.column + 1, bomLength(source))
                // A long string or comment can end on the same line as the
                // first code token. Never treat its content as indentation.
                if (start < copied || indentEnd(source, start) != token.start) continue
                val closes = !scopes.field(i) && (token.text in outdent ||
                    token.text == "do" && scopes.functionEnd(i) == null)
                val depth = scopes.depth[i] - if (closes) 1 else 0
                if (depth < 0) return null
                val width = depth * spaces
                if (output.length + (start - copied) + width > LuaSyntax.MAX_BYTES) return null
                output.append(source, copied, start)
                repeat(width) { output.append(' ') }
                copied = token.start
            }
            if (output.length + (source.length - copied) > LuaSyntax.MAX_BYTES) return null
            output.append(source, copied, source.length).toString()
                .takeIf { it.toByteArray(Charsets.UTF_8).size <= LuaSyntax.MAX_BYTES }
        } catch (_: RuntimeException) {
            // The scope reader intentionally accepts a subset of compiler syntax.
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private fun bomLength(text: String) = if (text.startsWith('\uFEFF')) 1 else 0

    private fun indentEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
        return i
    }

    private fun newline(c: Char) = c == '\n' || c == '\r'

    /** Map each selection edge independently. Formatting never adds or removes line breaks. */
    @JvmStatic
    fun mapOffset(before: String, after: String, offset: Int): Int {
        var at = offset.coerceIn(0, before.length)
        if (at == 0) return 0
        if (at < before.length) {
            val left = before[at - 1]
            val right = before[at]
            if (Character.isSurrogatePair(left, right) || left == '\r' && right == '\n') at--
        }
        var oldStart = bomLength(before)
        var newStart = bomLength(after)
        for (i in oldStart until at) {
            if (!newline(before[i])) continue
            while (newStart < after.length && !newline(after[newStart])) newStart++
            if (newStart == after.length) return newStart
            newStart++
            oldStart = i + 1
        }
        val oldCode = indentEnd(before, oldStart)
        val newCode = indentEnd(after, newStart)
        // Inside an indent keep the original column if possible. At the first
        // token and beyond, follow the code including any supplementary chars.
        return if (at < oldCode) minOf(newCode, newStart + at - oldStart)
        else minOf(after.length, newCode + at - oldCode)
    }
}
