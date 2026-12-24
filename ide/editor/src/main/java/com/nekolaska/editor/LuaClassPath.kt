package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token

/** Only [start, end) is edited, even when the caret is past a closing quote or parenthesis. */
internal class LuaClassPath private constructor(
    val start: Int, val end: Int, val prefix: String, private val quote: Char?, private val afterCall: Boolean
) {
    fun valid(text: String, safeReceiver: (List<Token>, Int) -> Boolean): Boolean {
        if (quote != null) return literal(text)
        // Require a whole dotted expression, not part of another member or a string.
        val emptyMember = prefix.endsWith('.')
        val sample = if (emptyMember) text.replaceRange(end, end, "_") else text
        val tokens = LayoutSource.sourceTokens(sample)
        if (tokens.size > MAX_TOKENS) return false
        val first = tokens.indexOfFirst { it.start == start && it.kind == "name" }
        if (first < 0 || tokens.getOrNull(first - 1)?.text in separators) return false
        val last = first + 2 * prefix.count { it == '.' }
        val member = tokens.getOrNull(last) ?: return false
        if (member.kind != "name" || member.end != (if (emptyMember) end + 1 else end) ||
            tokens.getOrNull(last + 1)?.text in separators) return false
        return safeReceiver(tokens, first)
    }

    private fun literal(text: String): Boolean {
        // Repair only the analysis copy. Token boundaries reject comments, escaped
        // text, and a convincing-looking call embedded inside another literal.
        val sample = if (text.getOrNull(end) == quote) text else text.replaceRange(end, end, quote.toString())
        val tokens = LayoutSource.sourceTokens(sample)
        if (tokens.size > MAX_TOKENS) return false
        val arg = tokens.indexOfFirst { it.start == start - 1 && it.end == end + 1 && it.literal == prefix }
        if (arg < 1) return false
        fun at(i: Int) = tokens.getOrNull(i)?.text
        val grouped = at(arg - 1) == "("
        if (afterCall && !grouped || at(arg + 1) == "..") return false
        if (grouped && arg + 1 < tokens.size && at(arg + 1) != ")") return false
        val method = if (grouped) arg - 2 else arg - 1
        if (at(method) == "bindClass" || at(method) == "bind" && at(method - 1) == ".") {
            val parsed = if (grouped && arg == tokens.lastIndex) LayoutSource.sourceTokens("$sample\n)") else tokens
            return LuaJavaReceiver(parsed, LuaScopes(parsed)).classNameCall(method)
        }
        var keyword = method
        if (at(method) == "type" && at(method - 1) == "import" && EditorDialect.usesNeLua(text)) return false
        if (!grouped && at(keyword) != "import") {
            // LuaJ++ supports both import Alias "pkg.Name" and a list of literals.
            if (tokens[keyword].kind == "name") keyword--
            else while (at(keyword) == "," && tokens.getOrNull(keyword - 1)?.kind == "string") keyword -= 2
        }
        return at(keyword) == "import" && at(keyword - 1) !in separators
    }

    companion object {
        const val LIMIT = 256
        private const val MAX_TOKENS = 12_000
        private val separators = setOf(".", ":", "::", "..", "...")
        private fun Char.isQuote() = this == '"' || this == '\''
        private fun Char.isPath() = this == '.' || this == '_' || this in 'a'..'z' ||
            this in 'A'..'Z' || this in '0'..'9'

        fun locate(text: String, caret: Int): LuaClassPath? {
            var end = caret
            val afterCall = text[end - 1] == ')'
            if (afterCall) {
                end--
                while (end > 0 && text[end - 1].isWhitespace() && caret - end <= LIMIT) end--
            }
            val closed = end > 0 && text[end - 1].isQuote()
            if (afterCall && !closed) return null
            if (closed) end--
            var start = end
            while (start > 0 && text[start - 1].isPath()) {
                if (end - start == LIMIT) return null
                start--
            }
            val quote = text.getOrNull(start - 1)?.takeIf { it.isQuote() }
            if (closed && quote != text[end]) return null
            val prefix = text.substring(start, end)
            if (prefix.length < 2 || quote == null && '.' !in prefix) return null
            if (quote != null && text.getOrNull(end) != quote && end < text.length && text[end] !in ")\r\n") return null
            return LuaClassPath(start, end, prefix, quote, afterCall)
        }
    }
}
