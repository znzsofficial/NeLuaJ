package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.language.LuaToken
import com.nekolaska.language.ModernLua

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
        return try {
            val modern = EditorDialect.usesNeLua(source)
            if (!modern && LuaSyntax.check(source).status != LuaSyntax.Status.OK) return null
            val layout = if (modern) modernLayout(ModernLua.analyze(source).parsed ?: return null)
                else legacyLayout(source)
            val tokens = layout.tokens
            val gaps = layout.gaps
            val output = StringBuilder(source.length)
            var copied = 0
            for ((i, token) in tokens.withIndex()) {
                if (token.start < first) continue
                if (token.start >= limit) break
                if (layout.verbatim[i]) continue
                // A multi-line literal's line is its opening line. An adjacent operator
                // still belongs to the closing line, including in a partial selection.
                if (i > 0 && gaps[i] && tokens[i - 1].end == token.start) {
                    output.append(source, copied, token.start).append(' ')
                    copied = token.start
                    continue
                }
                if (i > 0 && tokens[i - 1].line == token.line) continue
                val start = maxOf(token.start - token.column + 1, bomLength(source))
                // A long string or comment can end on the same line as the
                // first code token. Never treat its content as indentation.
                if (start < copied || indentEnd(source, start) != token.start) continue
                val depth = layout.depth(i)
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
            val checked = if (modern) ModernLua.analyze(formatted).parsed?.tokens ?: return null
            else {
                if (LuaSyntax.check(formatted).status != LuaSyntax.Status.OK) return null
                LayoutSource.sourceTokens(formatted)
            }
            formatted.takeIf { checked.size == tokens.size && tokens.indices.all { i ->
                tokens[i].text == checked[i].text && tokens[i].kind == checked[i].kind &&
                    (!modern || i == 0 || !joinedOperator(tokens[i - 1], tokens[i]) ||
                        checked[i - 1].end == checked[i].start)
            } }
        } catch (_: RuntimeException) {
            // The scope reader intentionally accepts a subset of compiler syntax.
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private class Layout(
        val tokens: List<LuaToken>, val gaps: BooleanArray,
        val verbatim: BooleanArray = BooleanArray(tokens.size), val depth: (Int) -> Int
    )

    private fun legacyLayout(source: String): Layout {
        val tokens = LuaBufferTokens.read(source)
        val scopes = LuaScopes(tokens)
        val index = LuaAstSnapshot.read(tokens)?.index
        val hanging = index?.let { LuaContinuationIndent.compute(tokens, scopes, it) }
        return Layout(tokens, spaceBefore(tokens, index)) { i ->
            val closes = !scopes.field(i) && (tokens[i].text in outdent ||
                tokens[i].text == "do" && scopes.functionEnd(i) == null)
            val base = scopes.depthAt(i) - if (closes) 1 else 0
            if (base < 0) -1 else base + (hanging?.get(i) ?: 0)
        }
    }

    /** Work on original token spans, never on the VM expansion or the legacy projection. */
    private fun modernLayout(parsed: ModernLua.Parsed): Layout {
        val tokens = parsed.tokens
        val index = LuaAstIndex(parsed.tree)
        val gaps = spaceBefore(tokens, index)
        val depth = IntArray(tokens.size + 1)
        val verbatim = BooleanArray(tokens.size)
        fun nest(start: Int, stop: Int) {
            if (start < stop) {
                depth[start]++
                depth[stop]--
            }
        }
        index.visit { node ->
            when (node) {
                is LuaAst.Block -> if (node !== parsed.tree) nest(node.start, node.stop)
                is LuaAst.Selection -> {
                    nest(node.cases.first().start, node.stop - 1)
                    // Synthetic return blocks include the then/default marker.
                    // Only their values are nested inside the arm.
                    for (arm in node.cases) {
                        val at = arm.body.start
                        if (tokens[at].text in setOf("then", "default")) {
                            depth[at]--
                            depth[at + 1]++
                        }
                    }
                }
                is LuaAst.Interpolated -> verbatim.fill(true, node.start + 1, node.stop)
                is LuaAst.Binary -> if (node.op == "??") {
                    gaps[node.left.stop] = true
                    gaps[node.left.stop + 2] = true
                }
                else -> Unit
            }
        }
        // Multi-line delimiters add one level. An inline callback already has
        // its own block, so call(v => do ... end) needs no extra indentation.
        val opens = ArrayDeque<Int>()
        for ((i, token) in tokens.withIndex()) {
            if (verbatim[i]) continue
            when (token.text) {
                "(", "[", "{" -> opens.addLast(i)
                ")", "]", "}" -> {
                    val open = opens.removeLast()
                    if (tokens[open + 1].line != tokens[open].line || token.text == "}") nest(open + 1, i)
                }
            }
        }
        for (i in 1 until depth.size) depth[i] += depth[i - 1]
        return Layout(tokens, gaps, verbatim) { depth[it] }
    }

    private val operators = setOf("=", "==", "~=", "!=", "<=", ">=", "<", ">", "+", "-", "*", "/",
        "%", "^", "..", "//", "<<", ">>", "&", "|", "~", "&&", "||", "->", "=>",
        "+=", "-=", "*=", "/=", "%=", "^=", "..=", "//=", "<<=", ">>=", "&=", "|=")
    private val nonValues = setOf("return", "if", "elseif", "then", "else", "while", "until",
        "do", "in", "and", "or", "not", "case", "switch", "when", "defer", "local", "for")

    // The parser uses adjacency as well as token text for split operators.
    private fun joinedOperator(left: LuaToken, right: LuaToken): Boolean {
        if (left.kind != "symbol" || right.kind != "symbol" || left.end != right.start) return false
        val pair = left.text + right.text
        return pair == "?." || pair == "??" || pair in operators
    }

    private fun spaceBefore(tokens: List<LuaToken>, index: LuaAstIndex?): BooleanArray {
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
                val unary = (op == "-" || op == "~") && (index?.isUnary(i) ?: !value)
                if (op in operators && !unary) {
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
