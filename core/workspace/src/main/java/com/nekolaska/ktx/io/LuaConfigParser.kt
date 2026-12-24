package com.nekolaska.ktx.io

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal class LuaConfigParseException(
    val offset: Int,
    val key: String?,
    message: String
) : IllegalArgumentException(message)

/** Reads project init.lua literals and source ranges without executing Lua. */
object LuaConfigParser {
    private const val MAX_TOKENS = 100_000
    private const val MAX_TABLE_DEPTH = 16

    internal fun parse(source: String, managedKeys: Set<String>): LuaConfig =
        Parser(tokenize(source), source.length, managedKeys).parse()

    /** Null permits fallback to the next resource file. An ambiguous or changed
     * declaration must stop lookup so an older value is never selected instead. */
    fun stringDeclaration(source: String, key: String, displayed: String): Int? {
        val config = parse(source, setOf(key))
        if (config.returnedTable != null) return null
        val assignments = config.assignments.filter { it.key == key }
        if (assignments.isEmpty()) return null
        val assignment = requireNotNull(assignments.singleOrNull()) { "Ambiguous resource declaration" }
        require((assignment.value.literal as? LuaLiteral.StringValue)?.value == displayed) {
            "Resource value does not match its declaration"
        }
        return assignment.keyStart
    }

    private enum class TokenType(val close: String? = null) {
        IDENTIFIER,
        STRING,
        BINARY_STRING,
        NUMBER,
        LEFT_BRACE("}"),
        LEFT_PAREN(")"),
        LEFT_BRACKET("]"),
        SYMBOL
    }

    private data class Token(
        val type: TokenType,
        val text: String,
        val start: Int,
        val end: Int
    ) {
        fun syntax(text: String): Boolean =
            type != TokenType.STRING && type != TokenType.BINARY_STRING && this.text == text

        fun isName(): Boolean = type == TokenType.IDENTIFIER && text !in KEYWORDS
        fun isOperator(operators: Set<String>): Boolean =
            (type == TokenType.IDENTIFIER || type == TokenType.SYMBOL) && text in operators
    }

    private fun tokenize(source: String): List<Token> {
        val tokens = ArrayList<Token>()
        var index = if (source.startsWith('\uFEFF')) 1 else 0
        fun add(type: TokenType, text: String, start: Int, end: Int) {
            if (tokens.size >= MAX_TOKENS) fail("Too many configuration tokens", start)
            tokens += Token(type, text, start, end)
        }

        while (index < source.length) {
            val current = source[index]
            when {
                current in LUA_SPACE -> index++
                source.startsWith("--", index) -> index = skipComment(source, index + 2)
                current == '\'' || current == '"' -> {
                    val (value, end) = readQuotedString(source, index)
                    add(if (value == null) TokenType.BINARY_STRING else TokenType.STRING, value.orEmpty(), index, end)
                    index = end
                }
                current == '[' && longBracketLength(source, index) > 0 -> {
                    val (value, end) = readLongString(source, index)
                    add(TokenType.STRING, value, index, end)
                    index = end
                }
                current.isLetter() || current == '_' -> {
                    val start = index++
                    while (source.getOrNull(index)?.let { it.isLetterOrDigit() || it == '_' } == true) index++
                    add(TokenType.IDENTIFIER, source.substring(start, index), start, index)
                }
                current in '0'..'9' || (current == '.' && source.getOrNull(index + 1) in '0'..'9') -> {
                    val start = index
                    index = readNumber(source, index)
                    add(TokenType.NUMBER, source.substring(start, index), start, index)
                }
                else -> {
                    val type = when (current) {
                        '{' -> TokenType.LEFT_BRACE
                        '(' -> TokenType.LEFT_PAREN
                        '[' -> TokenType.LEFT_BRACKET
                        else -> TokenType.SYMBOL
                    }
                    val symbol = when {
                        source.startsWith("...", index) -> "..."
                        source.substring(index, minOf(index + 2, source.length)) in DOUBLE_SYMBOLS ->
                            source.substring(index, index + 2)
                        else -> current.toString()
                    }
                    add(type, symbol, index, index + symbol.length)
                    index += symbol.length
                }
            }
        }
        return tokens
    }

    private fun skipComment(source: String, start: Int): Int {
        val length = longBracketLength(source, start)
        if (length > 0) return longBracketEnd(source, start, length, "comment")
        val newline = source.indexOfAny(charArrayOf('\r', '\n'), start)
        return if (newline >= 0) newline else source.length
    }

    private fun longBracketLength(source: String, start: Int): Int {
        if (source.getOrNull(start) != '[') return 0
        var index = start + 1
        while (source.getOrNull(index) == '=') index++
        return if (source.getOrNull(index) == '[') index - start + 1 else 0
    }

    private fun longBracketEnd(source: String, start: Int, length: Int, kind: String): Int {
        val close = "]${"=".repeat(length - 2)}]"
        val closeIndex = source.indexOf(close, start + length)
        if (closeIndex < 0) fail("Unterminated long $kind", start)
        return closeIndex + length
    }

    private fun readLongString(source: String, start: Int): Pair<String, Int> {
        val length = longBracketLength(source, start)
        val end = longBracketEnd(source, start, length, "string")
        val value = source.substring(start + length, end - length)
            .replace(LUA_NEWLINE, "\n").removePrefix("\n")
        return value to end
    }

    private fun readQuotedString(source: String, start: Int): Pair<String?, Int> {
        val quote = source[start]
        val bytes by lazy { ByteArrayOutputStream() }
        var index = start + 1
        while (index < source.length) {
            val chunkStart = index
            while (index < source.length && source[index] != quote && source[index] != '\\' &&
                source[index] != '\r' && source[index] != '\n'
            ) index++
            val current = source.getOrNull(index++)
            if (current == quote && chunkStart == start + 1) return source.substring(chunkStart, index - 1) to index
            if (index - 1 > chunkStart) {
                bytes.write(source.substring(chunkStart, index - 1).toByteArray(Charsets.UTF_8))
            }
            if (current == quote) {
                val text = try {
                    decodeLuaUtf8(bytes.toByteArray())
                } catch (_: CharacterCodingException) {
                    null // Lua can store bytes; a binary string is not a project text value.
                }
                return text to index
            }
            if (current != '\\' || index >= source.length) fail("Unterminated string", start)

            val escaped = source[index++]
            when (escaped) {
                'a' -> bytes.write(7)
                'b' -> bytes.write(8)
                'f' -> bytes.write(12)
                'n' -> bytes.write(10)
                'r' -> bytes.write(13)
                't' -> bytes.write(9)
                'v' -> bytes.write(11)
                '\\', '\'', '"' -> bytes.write(escaped.code)
                'z' -> while (source.getOrNull(index) in LUA_SPACE) index++
                '\r', '\n' -> {
                    val next = source.getOrNull(index)
                    if ((next == '\r' || next == '\n') && next != escaped) index++
                    bytes.write(10)
                }
                'x' -> {
                    val value = readHexEscape(source, index, 2)
                        ?: fail("Expected two hexadecimal escape digits", index - 2)
                    bytes.write(value)
                    index += 2
                }
                'u' -> {
                    val escapeStart = index - 2
                    if (source.getOrNull(index) == '{') {
                        fail("Unicode escapes in braces are unsupported; use \\uXXXX", escapeStart)
                    }
                    val codePoint = readHexEscape(source, index, 4)
                    index += 4
                    // LuaJ++ consumes subsequent hex digits too. Reject an ambiguous suffix.
                    if (codePoint == null || source.getOrNull(index)?.isHexDigit() == true) {
                        fail("Expected exactly four hexadecimal Unicode escape digits", escapeStart)
                    }
                    if (codePoint in 0xD800..0xDFFF) fail("Unicode escape cannot encode a surrogate", escapeStart)
                    bytes.write(codePoint.toChar().toString().toByteArray(Charsets.UTF_8))
                }
                in '0'..'9' -> {
                    val digits = index - 1
                    while (index < digits + 3 && source.getOrNull(index) in '0'..'9') index++
                    val value = source.substring(digits, index).toInt()
                    if (value > 255) fail("Decimal escape exceeds 255", digits - 1)
                    bytes.write(value)
                }
                else -> fail("Invalid string escape", index - 2)
            }
        }
        fail("Unterminated string", start)
    }

    private fun readHexEscape(source: String, start: Int, length: Int): Int? {
        var value = 0
        for (index in start until start + length) {
            val digit = source.getOrNull(index)?.takeIf { it.isHexDigit() } ?: return null
            value = value * 16 + digit.digitToInt(16)
        }
        return value
    }

    private fun readNumber(source: String, start: Int): Int {
        val hex = source.startsWith("0x", start, ignoreCase = true)
        var index = if (hex) start + 2 else start
        fun digit(): Boolean = source.getOrNull(index)?.let {
            if (hex) it.isHexDigit() else it in '0'..'9'
        } == true
        val digitsStart = index
        while (digit()) index++
        var digits = index - digitsStart
        if (source.getOrNull(index) == '.' && source.getOrNull(index + 1) != '.') {
            val fraction = ++index
            while (digit()) index++
            digits += index - fraction
        }
        if (digits == 0) fail("Malformed number", start)
        if (source.getOrNull(index)?.lowercaseChar() == (if (hex) 'p' else 'e')) {
            index++
            if (source.getOrNull(index) == '+' || source.getOrNull(index) == '-') index++
            val exponent = index
            while (source.getOrNull(index) in '0'..'9') index++
            if (index == exponent) fail("Malformed number exponent", start)
        }
        if (source.getOrNull(index)?.let { it.isLetter() || it == '_' } == true) fail("Malformed number", start)
        return index
    }

    private class Parser(
        private val tokens: List<Token>,
        private val sourceLength: Int,
        private val managedKeys: Set<String>
    ) {
        private var index = 0

        fun parse(): LuaConfig {
            skipSemicolons()
            val assignments = mutableListOf<LuaAssignment>()
            while (current != null) {
                val token = checkNotNull(current)
                if (assignments.isEmpty() && take("return")) return parseReturnedTable()
                if (take("local")) {
                    skipLocalLiteral(token.start)
                    skipSemicolons()
                    continue
                }
                if (token.syntax("function")) {
                    assignments += parseFunctionDeclaration(token.start)
                } else {
                    if (token.text == "_ENV" || !looksLikeAssignment()) {
                        fail(
                            "Expected a simple assignment or a returned table; edit this statement in source",
                            token.start,
                            token.takeIf(Token::isName)?.text
                        )
                    }
                    index += 2
                    val value = parseValue(key = token.text)
                    assignments += LuaAssignment(token.text, token.start, value)
                    when {
                        current?.syntax(",") == true -> error("Use a semicolon or newline between assignments", token.text)
                        current?.syntax("=") == true -> error("Expected an expression after '='", token.text)
                    }
                }
                skipSemicolons()
            }
            return LuaConfig(assignments)
        }

        // Scalar locals unrelated to the config can remain in the source. Never treat a
        // shadowed managed key (or an alternate global environment) as a global field.
        private fun skipLocalLiteral(start: Int) {
            val name = expectName().text
            if (name == "_ENV" || name in managedKeys) {
                fail("Configuration fields cannot be declared local; edit this declaration in source", start, name)
            }
            if (!take("=")) return
            val value = parseValue(key = name)
            when (value.literal) {
                is LuaLiteral.StringValue, is LuaLiteral.NumberValue, is LuaLiteral.BooleanValue, LuaLiteral.Nil -> Unit
                else -> fail("Expected a literal local value; edit this declaration in source", value.start, name)
            }
        }

        private fun parseReturnedTable(): LuaConfig {
            if (current?.type != TokenType.LEFT_BRACE) error("return must be followed by a table literal")
            val table = parseTable(0, null)
            skipSemicolons()
            if (current != null) error("Unexpected content after the returned table")
            val assignments = table.entries.mapNotNull { entry ->
                val key = entry.key ?: return@mapNotNull null
                when (val literal = key.literal) {
                    LuaLiteral.Computed, LuaLiteral.Nil, is LuaLiteral.TableValue ->
                        fail("Use literal keys in the returned config table", key.start)
                    is LuaLiteral.StringValue -> LuaAssignment(literal.value, key.start, entry.value)
                    else -> null
                }
            }
            return LuaConfig(assignments, table)
        }

        // Only the boundary and literal shape matter here. Operators and suffixes mark an
        // expression as computed, even across newlines. Call arguments are opaque balanced groups.
        private fun parseValue(depth: Int = 0, key: String?): LuaValueRange {
            val start = current?.start ?: error("Missing value", key)
            var literal = parseOperand(depth, key)
            while (current?.isOperator(BINARY_OPERATORS) == true) {
                index++
                parseOperand(depth, key)
                literal = LuaLiteral.Computed
            }
            return LuaValueRange(literal, start, previous.end)
        }

        private fun parseOperand(depth: Int, key: String?): LuaLiteral {
            val start = index
            while (current?.isOperator(UNARY_OPERATORS) == true) index++
            val unaryCount = index - start
            val token = current ?: error("Missing value", key)
            index++
            val literal = when (token.type) {
                TokenType.STRING -> LuaLiteral.StringValue(token.text)
                TokenType.BINARY_STRING -> LuaLiteral.BinaryString
                TokenType.NUMBER -> LuaLiteral.NumberValue(token.text)
                TokenType.LEFT_BRACE -> {
                    index--
                    LuaLiteral.TableValue(parseTable(depth, key))
                }
                TokenType.LEFT_PAREN -> {
                    index--
                    skipBalancedGroup(key)
                    skipSuffixes(key)
                    LuaLiteral.Computed
                }
                else -> when {
                    token.syntax("true") || token.syntax("false") -> LuaLiteral.BooleanValue(token.text == "true")
                    token.syntax("nil") -> LuaLiteral.Nil
                    token.syntax("...") -> LuaLiteral.Computed
                    token.syntax("function") -> {
                        skipFunctionBody(key)
                        LuaLiteral.Computed
                    }
                    token.isName() -> {
                        skipSuffixes(key)
                        LuaLiteral.Computed
                    }
                    else -> fail("Unsupported or missing expression; edit this value in source", token.start, key)
                }
            }
            return when {
                unaryCount == 0 -> literal
                unaryCount == 1 && tokens[start].syntax("-") && literal is LuaLiteral.NumberValue &&
                    current?.syntax("^") != true -> LuaLiteral.NumberValue("-${literal.raw}")
                else -> LuaLiteral.Computed
            }
        }

        private fun skipSuffixes(key: String?) {
            while (true) {
                val token = current ?: return
                when {
                    token.type.close != null -> skipBalancedGroup(key)
                    token.type == TokenType.STRING || token.type == TokenType.BINARY_STRING -> index++
                    take(".") || take(":") -> expectName(key)
                    else -> return
                }
            }
        }

        private fun skipBalancedGroup(key: String?) {
            val closes = ArrayDeque<String>()
            closes.addLast(checkNotNull(current?.type?.close))
            index++
            while (closes.isNotEmpty()) {
                val token = current ?: error("Unterminated expression", key)
                val close = token.type.close
                when {
                    close != null -> {
                        if (closes.size >= MAX_TABLE_DEPTH) error("Config nesting is too deep", key)
                        closes.addLast(close)
                    }
                    token.type == TokenType.SYMBOL && token.text in CLOSING_SYMBOLS -> {
                        if (token.text != closes.removeLast()) error("Unbalanced expression", key)
                    }
                }
                index++
            }
        }

        private fun parseTable(depth: Int, parentKey: String?): LuaTableRange {
            if (depth >= MAX_TABLE_DEPTH) error("Config nesting is too deep", parentKey)
            val open = checkNotNull(current)
            index++
            val entries = mutableListOf<LuaTableEntry>()
            while (current?.syntax("}") != true) {
                val token = current ?: error("Unterminated table", parentKey)
                val key = when {
                    looksLikeAssignment() -> {
                        index += 2
                        LuaValueRange(LuaLiteral.StringValue(token.text), token.start, token.end)
                    }
                    take("[") -> {
                        val parsed = parseValue(depth + 1, parentKey)
                        expect("]", parentKey)
                        expect("=", parentKey)
                        parsed
                    }
                    else -> null
                }
                val name = parentKey ?: (key?.literal as? LuaLiteral.StringValue)?.value
                val value = parseValue(depth + 1, name)
                val separator = when {
                    take(",") || take(";") -> LuaSeparator(previous.start, previous.text)
                    current?.syntax("}") == true -> null
                    current == null -> error("Unterminated table", name)
                    else -> error("Table fields require a separator", name)
                }
                entries += LuaTableEntry(key, value, separator)
            }
            val close = tokens[index++]
            return LuaTableRange(open.start, close.start, close.end, entries)
        }

        // A simple named declaration does not execute its body. Keep it opaque.
        private fun parseFunctionDeclaration(start: Int): LuaAssignment {
            index++
            val name = expectName()
            skipFunctionBody(name.text)
            return LuaAssignment(name.text, name.start, LuaValueRange(LuaLiteral.Computed, start, previous.end))
        }

        private fun skipFunctionBody(key: String?) {
            if (current?.type != TokenType.LEFT_PAREN) error("Expected function parameters", key)
            skipBalancedGroup(key)
            val blocks = ArrayDeque<String>()
            blocks.addLast("end")
            while (blocks.isNotEmpty()) {
                val token = current ?: error("Unterminated function", key)
                if (token.type == TokenType.IDENTIFIER) {
                    when (token.text) {
                        "function", "if", "do" -> blocks.addLast("end")
                        "repeat" -> blocks.addLast("until")
                        "end", "until" -> if (token.text != blocks.removeLast()) {
                            error("Unbalanced function block", key)
                        }
                    }
                    if (blocks.size > MAX_TABLE_DEPTH) error("Config nesting is too deep", key)
                }
                index++
            }
        }

        private val current: Token? get() = tokens.getOrNull(index)
        private val previous: Token get() = tokens[index - 1]

        private fun looksLikeAssignment(): Boolean =
            current?.isName() == true && tokens.getOrNull(index + 1)?.syntax("=") == true

        private fun skipSemicolons() {
            while (current?.syntax(";") == true) index++
        }

        private fun take(text: String): Boolean {
            if (current?.syntax(text) != true) return false
            index++
            return true
        }

        private fun expect(text: String, key: String? = null) {
            if (!take(text)) error("Expected '$text'", key)
        }

        private fun expectName(key: String? = null): Token {
            val token = current?.takeIf(Token::isName) ?: error("Expected an identifier", key)
            index++
            return token
        }

        private fun error(message: String, key: String? = null): Nothing =
            fail(message, current?.start ?: sourceLength, key)
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun fail(message: String, offset: Int, key: String? = null): Nothing =
        throw LuaConfigParseException(offset, key, message)

    private val LUA_SPACE = setOf(' ', '\t', '\n', '\r', '\u000b', '\u000c')
    private val LUA_NEWLINE = Regex("\r\n|\n\r|\r|\n")
    private val KEYWORDS = setOf(
        "and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if",
        "in", "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while"
    )
    private val DOUBLE_SYMBOLS = setOf("==", "~=", "<=", ">=", "<<", ">>", "//", "..", "::")
    private val CLOSING_SYMBOLS = setOf(")", "}", "]")
    private val UNARY_OPERATORS = setOf("-", "not", "#", "~")
    private val BINARY_OPERATORS = setOf(
        "+", "-", "*", "/", "//", "%", "^", "..", "==", "~=", "<", "<=", ">", ">=",
        "and", "or", "&", "|", "~", "<<", ">>"
    )
}

internal fun decodeLuaUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT)
    .decode(ByteBuffer.wrap(bytes)).toString()
