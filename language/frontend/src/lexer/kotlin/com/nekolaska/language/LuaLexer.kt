package com.nekolaska.language

/** Comment-aware lexical input for the parser and the existing literal reader.
 * Literal values are hints. A successful scan does not establish grammar validity. */
object LuaLexer {
    const val MAX_BYTES = 128 * 1024

    class LimitExceeded(message: String) : IllegalStateException(message)
    class Unsupported(message: String) : IllegalStateException(message)
    class Unterminated(val offset: Int, val row: Int, val delimiter: String, message: String) :
        IllegalStateException(message)

    private data class Lexeme(
        override val text: String, override val kind: String,
        override val line: Int, override val column: Int,
        override val literal: Any?, override val start: Int, override val end: Int
    ) : LuaToken

    /** Bounded compiler input. Reject unsupported text instead of remapping bytes silently. */
    fun validateText(source: String) {
        if (source.length > MAX_BYTES || source.toByteArray().size > MAX_BYTES)
            throw LimitExceeded("Source exceeds $MAX_BYTES UTF-8 bytes")
        if ('\u0000' in source || !Charsets.UTF_8.newEncoder().canEncode(source))
            throw Unsupported("Source contains NUL or unpaired surrogate")
    }

    /** Lua accumulates hexadecimal integers modulo 2^64, including overlong spellings. */
    fun hexInteger(raw: String): Long? {
        if (raw.length <= 2 || !raw.startsWith("0x", true)) return null
        var n = 0L
        for (i in 2 until raw.length) {
            val c = raw[i]
            if (c > '\u007f') return null
            n = (n shl 4) or (c.digitToIntOrNull(16)?.toLong() ?: return null)
        }
        return n
    }

    fun tokenize(source: String): List<LuaToken> = tokenize(source, false)

    internal fun tokenize(source: String, modern: Boolean): List<LuaToken> {
        validateText(source)
        val tokens = ArrayList<Lexeme>()
        scan(source, Mode.SOURCE, tokens, ::Lexeme, modern)
        return tokens
    }

    /** Construct host tokens directly, without a second list or boxed coordinates. */
    fun interface TokenFactory<T : LuaToken> {
        fun create(text: String, kind: String, line: Int, column: Int, literal: Any?, start: Int, end: Int): T
    }

    /** Compatibility path. Callers provide their own byte budget. Both old scan
     * modes keep their 40,000-token guard, newline rules and symbol grouping. */
    fun <T : LuaToken> scanLayout(source: String, editing: Boolean, tokens: MutableList<T>, factory: TokenFactory<T>) =
        scan(source, if (editing) Mode.EDIT else Mode.LITERAL, tokens, factory)

    /** Display-only recovery. Never feed these spans to the parser or layout reader. */
    fun highlight(source: String, cancelled: java.util.function.BooleanSupplier): List<LuaToken> {
        if (source.length > 512 * 1024 || cancelled.asBoolean) return emptyList()
        val spans = ArrayList<Lexeme>()
        return try {
            scan(source, Mode.HIGHLIGHT, spans, ::Lexeme, cancelled = cancelled)
            if (cancelled.asBoolean) emptyList() else spans
        } catch (_: LimitExceeded) { emptyList() }
    }

    private enum class Mode { SOURCE, EDIT, LITERAL, HIGHLIGHT }

    private fun <T : LuaToken> scan(source: String, mode: Mode, tokens: MutableList<T>, factory: TokenFactory<T>,
                                    modern: Boolean = false, cancelled: java.util.function.BooleanSupplier? = null) {
        val display = mode == Mode.HIGHLIGHT
        val editing = mode != Mode.LITERAL
        var pos = 0
        var line = 1
        var column = 1
        fun newline(c: Char) = c == '\n' || editing && c == '\r'
        fun pairedNewline(at: Int): Boolean = editing && source.getOrNull(at + 1)?.let {
            newline(it) && newline(source[at]) && it != source[at]
        } == true
        fun advance(end: Int) {
            while (pos < end) {
                val c = source[pos]
                if (newline(c)) {
                    // The runtime treats a CR/LF or LF/CR pair as one line break.
                    if (pos + 1 < end && pairedNewline(pos)) pos++
                    line++
                    column = 1
                } else column++
                pos++
            }
        }
        fun longEnd(at: Int): Pair<Int, String>? {
            if (source.getOrNull(at) != '[') return null
            var p = at + 1
            while (source.getOrNull(p) == '=') p++
            if (source.getOrNull(p) != '[') return null
            val close = "]" + "=".repeat(p - at - 1) + "]"
            val finish = source.indexOf(close, p + 1)
            if (display) return (if (finish < 0) source.length else finish + close.length) to ""
            if (finish < 0) throw Unterminated(at, line, close, "Unterminated long string/comment at $line:$column")
            val raw = source.substring(p + 1, finish)
            var content = if (editing) raw.replace(EDITOR_NEWLINE, "\n") else raw.replace("\r\n", "\n").replace('\r', '\n')
            if (content.startsWith('\n')) content = content.substring(1)
            return finish + close.length to content
        }
        // Inside a hole, the ordinary Lua scanner owns quotes, comments, long strings
        // and table braces. Only a closing brace at the saved depth resumes the template.
        val holes = ArrayDeque<Int>()
        var braces = 0
        while (pos < source.length) {
            if (cancelled?.asBoolean == true) throw LimitExceeded("Cancelled")
            if (mode != Mode.SOURCE && tokens.size >= 40_000) throw LimitExceeded("Layout source exceeds 40000 tokens")
            val c = source[pos]
            // The LuaJ++ lexer reads bytes; Unicode whitespace/identifier rules
            // could change positional keys. Do not infer source addresses in
            // this case. Strings and comments are consumed as whole tokens.
            if (editing && !(c in ' '..'~' || c in '\t'..'\r' || (pos == 0 && c == '\uFEFF'))) {
                if (display) { advance(pos + 1); continue }
                throw Unsupported("unsupported character at $line:$column outside a string or comment")
            }
            if (c.isWhitespace() || (pos == 0 && c == '\uFEFF')) {
                advance(pos + if (pairedNewline(pos)) 2 else 1)
                continue
            }
            val atChunkStart = pos == 0 || editing && pos == 1 && source[0] == '\uFEFF'
            if (source.startsWith("--", pos) || (atChunkStart && source.startsWith("#!", pos))) {
                val long = if (source.startsWith("--", pos)) longEnd(pos + 2) else null
                var finish = long?.first ?: pos + 2
                if (long == null) while (finish < source.length && !newline(source[finish])) finish++
                if (display) tokens.add(factory.create("", "comment", line, column, null, pos, finish))
                advance(finish)
                continue
            }
            val start = pos
            val startLine = line
            val startColumn = column
            var kind = "symbol"
            var literal: Any? = null
            var end = pos + 1
            val long = if (c == '[') longEnd(pos) else null
            when {
                modern && ((c == '$' && source.getOrNull(pos + 1) == '"') ||
                        (c == '}' && holes.lastOrNull() == braces)) -> {
                    val first = c == '$'
                    if (!first) holes.removeLast()
                    val fragment = templateFragment(source, pos, line, first)
                    end = fragment.first
                    literal = fragment.second
                    val opens = source[end - 1] == '{'
                    if (opens) {
                        if (holes.size >= 32) throw LimitExceeded("Interpolation depth")
                        holes.addLast(braces)
                    }
                    kind = when {
                        first && opens -> "templateStart"
                        first -> "templateLiteral"
                        opens -> "templateMore"
                        else -> "templateEnd"
                    }
                }
                long != null -> { kind = "string"; end = long.first; literal = long.second }
                c == '\'' || c == '"' -> {
                    kind = "string"
                    var p = pos + 1
                    val decoded = StringBuilder()
                    var known = true
                    while (p < source.length && source[p] != c) {
                        if (display && newline(source[p])) break
                        var ch = source[p++]
                        if (ch == '\\') {
                            if (p >= source.length && display) break
                            if (p >= source.length) throw Unterminated(start, line, c.toString(), "Unterminated string")
                            ch = source[p++]
                            if (display) {
                                if (ch == 'z') while (p < source.length && source[p].isWhitespace()) p++
                                else if (newline(ch) && pairedNewline(p - 1)) p++
                                continue
                            }
                            when (ch) {
                                'a' -> decoded.append('\u0007'); 'b' -> decoded.append('\b')
                                'f' -> decoded.append('\u000c'); 'n' -> decoded.append('\n')
                                'r' -> decoded.append('\r'); 't' -> decoded.append('\t'); 'v' -> decoded.append('\u000b')
                                '\\', '\'', '"' -> decoded.append(ch)
                                '\n' -> decoded.append('\n')
                                '\r' -> { if (source.getOrNull(p) == '\n') p++; decoded.append('\n') }
                                'z' -> while (p < source.length && source[p].isWhitespace()) p++
                                else -> if (ch in '0'..'9') {
                                    var digits = ch.toString()
                                    while (digits.length < 3 && source.getOrNull(p) in '0'..'9') digits += source[p++]
                                    decoded.append(digits.toInt().toChar())
                                } else known = false
                            }
                        } else if (!display) decoded.append(ch)
                    }
                    if (display) end = if (source.getOrNull(p) == c) p + 1 else p
                    else {
                        if (p >= source.length) throw Unterminated(start, line, c.toString(), "Unterminated string at $line:$column")
                        end = p + 1
                        if (known) literal = decoded.toString()
                    }
                }
                c.isLetter() || c == '_' -> {
                    kind = "name"
                    while (end < source.length && (!editing || source[end] <= '\u007f') &&
                        (source[end].isLetterOrDigit() || source[end] == '_')) end++
                }
                c.isDigit() || (c == '.' && source.getOrNull(pos + 1)?.isDigit() == true) -> {
                    kind = "number"
                    val exponent = if (source.startsWith("0x", start, true)) "pP" else "eE"
                    while (end < source.length) {
                        val ch = source[end]
                        if (editing && ch > '\u007f') break
                        if (ch.isLetterOrDigit() || ch == '.' && !source.startsWith("..", end) ||
                            ch in "+-" && source[end - 1] in exponent) end++ else break
                    }
                    val raw = source.substring(start, end)
                    literal = if (raw.startsWith("0x", true)) raw.substring(2).toLongOrNull(16)?.toDouble()
                        else raw.toDoubleOrNull()
                }
                editing -> {
                    val symbol = EDITOR_SYMBOLS.firstOrNull { source.startsWith(it, pos) }
                    if (symbol != null) end = pos + symbol.length
                }
            }
            if (mode == Mode.SOURCE && tokens.size >= LuaToken.MAX_TOKENS) {
                throw LimitExceeded("Source exceeds " + LuaToken.MAX_TOKENS + " tokens")
            }
            if (modern && kind == "symbol") {
                if (c == '{') braces++ else if (c == '}') braces--
            }
            val text = if (display && kind == "string") "" else source.substring(start, end)
            tokens.add(factory.create(text, kind, startLine, startColumn, literal, start, end))
            advance(end)
        }
    }

    // Preserve Lua escape spelling. Double braces are the only template-specific escapes.
    private fun templateFragment(source: String, start: Int, line: Int, first: Boolean): Pair<Int, String> {
        var i = start + if (first) 2 else 1
        val raw = StringBuilder()
        while (i < source.length) {
            val c = source[i++]
            when {
                c == '"' -> return i to raw.toString()
                c == '\\' -> {
                    if (i == source.length) break
                    raw.append(c).append(source[i++])
                    if (source[i - 1] == 'u' && source.getOrNull(i) == '{') {
                        val close = source.indexOf('}', i + 1)
                        if (close < 0) throw Unterminated(i, line, "}", "Incomplete Unicode escape")
                        raw.append(source, i, close + 1)
                        i = close + 1
                    } else if (source[i - 1] == '\r' && source.getOrNull(i) == '\n') raw.append(source[i++])
                }
                (c == '{' || c == '}') && source.getOrNull(i) == c -> { raw.append(c); i++ }
                c == '{' -> return i to raw.toString()
                c == '}' -> throw Unterminated(i - 1, line, "}}", "Single closing brace")
                c == '\r' || c == '\n' -> break
                else -> raw.append(c)
            }
        }
        throw Unterminated(start, line, "\"", "Unterminated interpolation")
    }

    private val EDITOR_SYMBOLS = listOf("...", "..", "==", "->", "=>", "::")
    private val EDITOR_NEWLINE = Regex("\r\n|\n\r|\r")
}
