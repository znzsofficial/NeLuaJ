package com.nekolaska.editor

import com.nekolaska.language.ModernLua

/** A partial statement is not a valid Lua expression statement. Only the completion
 * parser sees the temporary call. Edits always target the original prefix. */
internal object ScopeCompletion {
    private const val HOLE = "__nelua_caret__"

    fun rows(original: ModernLua.Result?, document: SourceSnapshot, start: Int, caret: Int,
             explicit: Boolean, catalog: JavaCatalog, syncUi: Lazy<Boolean>): List<NativeCompletion.Row> {
        val text = document.source
        val prefix = text.substring(start, caret)
        if (prefix.isEmpty() && !explicit || text.getOrNull(caret)?.let { it == '_' || it.isLetterOrDigit() } == true)
            return emptyList()
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val standalone = (lineStart until start).all { text[it].isWhitespace() } &&
            text.substring(caret, text.indexOf('\n', caret).takeIf { it >= 0 } ?: text.length)
                .trimStart().let { it.isEmpty() || it.startsWith("--") || it == "end" }
        // Accepting a call also requests a popup inside (). Keep the argument hint there.
        if (prefix.isEmpty() && !standalone) return emptyList()
        val syntax = if (original?.parsed != null) original else {
            if (!standalone && prefix.isNotEmpty() && !text.substring(caret).isBlank()) return emptyList()
            val probe = document.sample(start, caret, if (standalone) "$HOLE()" else HOLE)
            val sample = if (text.substring(caret).isBlank()) {
                val missing = try {
                    LuaCompletionSyntax.missingAtEnd(LuaBufferTokens.read(probe.text))
                } catch (_: RuntimeException) { emptyList() }
                if (missing.isEmpty()) probe else probe.append("\n" + missing.joinToString(" ") { it.expected })
            } else probe
            sample.analysis
        }
        val parsed = syntax.parsed ?: return emptyList()
        val tokens = parsed.tokens
        val token = tokens.getOrNull(tokens.binarySearchBy(start) { it.start }) ?: return emptyList()
        if (if (syntax === original) token.end != caret else token.text != HOLE) return emptyList()
        val candidates = syntax.semanticModel?.visibleAt(start, prefix).orEmpty()
        val java = JavaLocalTypes(text, syntax, catalog, syncUi)
        return candidates.map { (symbol, fn) ->
            val name = symbol.name
            val type = java.type(symbol)
            val signature = fn?.let {
                val args = it.parameters + if (it.vararg) listOf("...") else emptyList()
                (if (it.async) "async " else "") + name + args.joinToString(", ", "(", ")")
            }
            val call = fn != null && standalone && syntax !== original
            val insert = if (call) "$name()" else name
            val cursor = start + insert.length - if (call && (fn.parameters.isNotEmpty() || fn.vararg)) 1 else 0
            NativeCompletion.Row(name, if (fn == null) "variable" else "function",
                listOfNotNull(signature ?: type, "第 ${symbol.line} 行").joinToString("　"),
                valueType = type, line = symbol.line,
                replacement = NativeCompletion.Replacement(start, caret, insert, cursor))
        }
    }
}
