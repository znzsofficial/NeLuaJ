package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token
import java.util.function.BooleanSupplier

/** Only called for a compiler-rejected Lua buffer. A failed probe falls back
 * to the original compiler result. Virtual tokens never enter buffer caches. */
object LuaDiagnosticEngine {
    enum class Kind { MISSING_CLOSE, MISSING_END, MISSING_COMMA, MISSING_VALUE,
        MISSING_NAME, UNEXPECTED_CLOSE, UNFINISHED_STRING, UNFINISHED_COMMENT }

    data class Issue(val start: Int, val end: Int, val line: Int, val kind: Kind,
                     val expected: String, val opener: String, val editStart: Int,
                     val replacement: String? = null)

    private const val MAX_ERRORS = 8
    private val closes = setOf(")", "]", "}")
    private val boundaries = closes + setOf(";", "end", "else", "elseif", "until", "catch", "finally",
        "local", "return", "if", "while", "for", "repeat", "do", "break", "continue")
    private val operands = setOf("=", "+", "-", "*", "/", "%", "^", "==", "and", "or", "..")

    @JvmStatic fun analyze(source: String, cancelled: BooleanSupplier): List<Issue> {
        if (source.length > LuaSyntax.MAX_BYTES || cancelled.asBoolean) return emptyList()
        return try {
            val session = LuaAnalysisSession.read(source) ?: return emptyList()
            inspect(source, session.tokens.toMutableList(), cancelled)
        } catch (error: LayoutSource.Unterminated) {
            if (cancelled.asBoolean || error.delimiter.length > 32) return emptyList()
            val end = error.offset + error.delimiter.length
            val kind = if (error.offset >= 2 && source.startsWith("--", error.offset - 2))
                Kind.UNFINISHED_COMMENT else Kind.UNFINISHED_STRING
            listOf(Issue(error.offset, end, error.row, kind,
                error.delimiter, source.substring(error.offset, end), -1))
        } catch (_: RuntimeException) { emptyList() }
          catch (_: StackOverflowError) { emptyList() }
    }

    private fun inspect(text: String, tokens: MutableList<Token>, cancelled: BooleanSupplier): List<Issue> {
        val issues = ArrayList<Issue>()
        var complete = false
        var previous = -1
        // Reparse small copies only, capping total work even when errors cascade.
        var budget = LuaBufferTokens.MAX_TOKENS * 4
        while (issues.size < MAX_ERRORS && tokens.size <= LuaBufferTokens.MAX_TOKENS) {
            if (cancelled.asBoolean) return emptyList()
            budget -= tokens.size
            if (budget < 0) break
            val problem = LuaAstParser.failure(tokens)
            if (problem == null) {
                complete = true
                break
            }
            val i = problem.position
            if (i <= previous) break
            previous = i
            val next = tokens.getOrNull(i)
            val last = tokens.getOrNull(i - 1)
            val open = tokens.getOrNull(problem.open)
            val expected = problem.expected
            fun issue(anchor: Token, kind: Kind, insert: String = "", at: Int = -1,
                      replacement: String? = null) {
                val opener = if (kind == Kind.MISSING_CLOSE || kind == Kind.MISSING_END) anchor.text else ""
                issues.add(Issue(anchor.start, anchor.end, anchor.line, kind, insert, opener, at, replacement))
            }
            val virtual = when {
                expected == "end" && open != null && next == null -> {
                    val newline = if ("\r\n" in text) "\r\n" else "\n"
                    val first = text.lastIndexOfAny(charArrayOf('\n', '\r'), open.start - 1) + 1
                    val indent = text.substring(first, open.start).takeWhile { it == ' ' || it == '\t' }
                    val prefix = if (text.endsWith('\n') || text.endsWith('\r')) "" else newline
                    issue(open, Kind.MISSING_END, "end", text.length, prefix + indent + "end")
                    "end"
                }
                expected == "," && last != null && next != null -> {
                    val at = last.end
                    issue(if (next.kind == "string") last else next, Kind.MISSING_COMMA,
                        ",", at, if (next.start == at) ", " else ",")
                    ","
                }
                expected in closes && open != null && last != null &&
                    (next == null || next.text in boundaries || next.line > last.line) -> {
                    val close = checkNotNull(expected)
                    issue(open, Kind.MISSING_CLOSE, close, last.end, close)
                    close
                }
                next != null && (next.text in closes || next.text == "end") &&
                    !(expected == "name" && last?.text in operands) -> {
                    issue(next, Kind.UNEXPECTED_CLOSE)
                    break
                }
                expected == "name" && last != null && last.text in operands &&
                    (next == null || next.text in boundaries) -> {
                    issue(last, Kind.MISSING_VALUE)
                    "nil"
                }
                expected == "name" && last != null && last.text in setOf("local", "function", ".", ":") -> {
                    issue(last, Kind.MISSING_NAME)
                    "_"
                }
                else -> break
            }
            // Only positions in original text are ever returned to the UI.
            val anchor = last ?: break
            tokens.add(i, Token(virtual, if (virtual in closes || virtual == ",") "symbol" else "name",
                anchor.line, anchor.column, start = anchor.end, end = anchor.end))
        }
        if (issues.isEmpty() || cancelled.asBoolean) return emptyList()
        // A suggested insertion is enabled only if the complete set fixes the file.
        // Two edits at the same offset are not independent. Report without offering
        // an arbitrary insertion order (e.g. two nested unclosed blocks).
        val fixes = issues.sortedByDescending { it.editStart }
        val verified = complete && fixes.all { it.replacement != null } &&
            fixes.distinctBy { it.editStart }.size == fixes.size && run {
                val candidate = StringBuilder(text)
                for (fix in fixes) candidate.insert(fix.editStart, fix.replacement)
                val code = candidate.toString()
                !cancelled.asBoolean && LuaSyntax.check(code).status == LuaSyntax.Status.OK &&
                    LuaAstParser.parse(LayoutSource.sourceTokens(code)) != null
            }
        if (cancelled.asBoolean) return emptyList()
        return issues.sortedBy { it.start }.map { if (verified) it else it.copy(replacement = null) }
    }
}
