package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.androlua.layout.LayoutSource.Token

/** Change horizontal whitespace only. Keep literals, comments and line separators verbatim. */
object LuaFormat {
    private val outdent = setOf("end", "until", "then", "else", "elseif", "case", "default",
        "catch", "finally", ")", "]", "}")

    /** Null means unsupported or unsafe. The caller must keep the original buffer. */
    @JvmStatic
    fun format(source: String, spaces: Int): String? = format(source, spaces, 0, 0)

    /** Use the entire chunk for scope, even when changing just the selected lines. */
    @JvmStatic
    @JvmOverloads
    fun format(source: String, spaces: Int, left: Int, right: Int, tabs: Boolean = false): String? {
        if (spaces !in 1..16 || source.length > LuaSyntax.MAX_BYTES ||
            left !in 0..source.length || right !in left..source.length) return null
        val first = if (left == right) 0 else source.lastIndexOfAny(charArrayOf('\r', '\n'), left - 1) + 1
        val limit = if (left == right) source.length else
            source.indexOfAny(charArrayOf('\r', '\n'), right - 1).takeIf { it >= 0 } ?: source.length
        if (LuaSyntax.check(source).status != LuaSyntax.Status.OK) return null
        return try {
            val tokens = LayoutSource.sourceTokens(source)
            val scopes = LuaScopes(tokens)
            val gaps = spaceBefore(tokens)
            val output = StringBuilder(source.length)
            var copied = 0
            for ((i, token) in tokens.withIndex()) {
                if (token.start < first) continue
                if (token.start >= limit) break
                if (i > 0 && tokens[i - 1].line == token.line) {
                    // Add missing separators only. Never consume a gap containing comments
                    // or collapse spacing the author may have used to align columns.
                    if (gaps[i] && tokens[i - 1].end == token.start) {
                        output.append(source, copied, token.start).append(' ')
                        copied = token.start
                    }
                    continue
                }
                val start = maxOf(token.start - token.column + 1, bomLength(source))
                // A long string or comment can end on the same line as the
                // first code token. Never treat its content as indentation.
                if (start < copied || indentEnd(source, start) != token.start) continue
                val closes = !scopes.field(i) && (token.text in outdent ||
                    token.text == "do" && scopes.functionEnd(i) == null)
                val depth = scopes.depth[i] - if (closes) 1 else 0
                if (depth < 0) return null
                val width = if (tabs) depth else depth * spaces
                if (output.length + (start - copied) + width > LuaSyntax.MAX_BYTES) return null
                output.append(source, copied, start)
                repeat(width) { output.append(if (tabs) '\t' else ' ') }
                copied = token.start
            }
            if (output.length + (source.length - copied) > LuaSyntax.MAX_BYTES) return null
            val formatted = output.append(source, copied, source.length).toString()
            if (formatted == source) return source
            // A dialect extension not covered by the layout lexer must not turn a
            // successful parse into invalid source or change the token sequence.
            if (LuaSyntax.check(formatted).status != LuaSyntax.Status.OK) return null
            val checked = LayoutSource.sourceTokens(formatted)
            formatted.takeIf { checked.size == tokens.size && tokens.indices.all { i ->
                tokens[i].text == checked[i].text && tokens[i].kind == checked[i].kind
            } }
        } catch (_: RuntimeException) {
            // The scope reader intentionally accepts a subset of compiler syntax.
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private val operators = setOf("=", "==", "~=", "!=", "<=", ">=", "<", ">", "+", "-", "*", "/",
        "%", "^", "..", "//", "<<", ">>", "&", "|", "~", "&&", "||", "->", "=>",
        "+=", "-=", "*=", "/=", "%=", "^=", "..=", "//=", "<<=", ">>=", "&=", "|=")
    private val nonValues = setOf("return", "if", "elseif", "then", "else", "while", "until",
        "do", "in", "and", "or", "not", "case", "switch", "when", "defer", "local", "for")

    private fun spaceBefore(tokens: List<Token>): BooleanArray {
        val gaps = BooleanArray(tokens.size + 1)
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.text == "," || t.text == ";") {
                if (tokens.getOrNull(i + 1)?.text !in setOf("}", ")", "]", ";")) gaps[i + 1] = true
            } else if (t.kind == "symbol" && t.text in operators || t.text == "!") {
                // LayoutSource splits <=, +=, //= etc. Keep adjacent operator pieces together.
                var op = t.text
                var last = i
                while (last + 1 < tokens.size && tokens[last].end == tokens[last + 1].start &&
                    tokens[last + 1].kind == "symbol" && op + tokens[last + 1].text in operators) {
                    op += tokens[++last].text
                }
                val prev = tokens.getOrNull(i - 1)
                val value = prev != null && (prev.kind != "symbol" && prev.text !in nonValues ||
                    prev.text in setOf(")", "]", "}", "..."))
                if (op in operators && (op != "-" && op != "~" || value)) {
                    gaps[i] = true
                    gaps[last + 1] = true
                }
                i = last
            }
            i++
        }
        return gaps
    }

    private fun bomLength(text: String) = if (text.startsWith('\uFEFF')) 1 else 0

    private fun indentEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
        return i
    }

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
        var old = 0
        var new = 0
        while (old < before.length && new <= after.length) {
            val oldCode = indentEnd(before, old)
            val newCode = indentEnd(after, new)
            if (at < oldCode) return minOf(newCode, new + at - old)
            if (at == oldCode) return newCode
            // Whitespace is the only editable content. Every other unit, including
            // CR/LF and supplementary characters, maps one-to-one.
            old = oldCode + 1
            new = newCode + 1
        }
        return after.length
    }
}
