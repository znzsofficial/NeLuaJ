package com.nekolaska.editor

import com.androlua.LuaLexer
import com.androlua.LuaTokenTypes as Type
import com.nekolaska.language.NeLuaSource
import java.io.CharArrayReader
import java.util.function.BooleanSupplier

/** Presentation only. Offsets refer to the original UTF-16 buffer, end exclusive. */
object LuaHighlight {
    const val MAX_UNITS = LuaDefinitions.LIMIT
    const val MAX_TOKENS = 40_000

    private const val SCOPE_UNITS = LuaBufferTokens.MAX_UNITS
    private const val SCOPE_TOKENS = LuaBufferTokens.MAX_TOKENS

    enum class Kind { KEYWORD, STRING, COMMENT, NUMBER, OPERATOR, FUNCTION, NAME, LOCAL, UPVALUE, GLOBAL }
    // A binding is local to this snapshot. Include function calls without changing their color.
    data class Token @JvmOverloads constructor(val start: Int, val end: Int, val kind: Kind, val binding: Int = -1)

    @JvmStatic fun scan(source: String, cancelled: BooleanSupplier): List<Token> {
        if (source.isEmpty() || source.length > MAX_UNITS || cancelled.asBoolean) return emptyList()
        return Scanner(source, cancelled).scan()
    }

    /** Optional scope pass for the workbench. Never replace a lexical span on a partial match. */
    @JvmStatic fun scanWithScopes(source: String, cancelled: BooleanSupplier): List<Token> {
        if (NeLuaSource.enabled(source) && source.length <= SCOPE_UNITS)
            return ModernHighlight(source).scan(cancelled)
        val lexical = scan(source, cancelled)
        if (lexical.isEmpty() || cancelled.asBoolean) return emptyList()
        if (source.length > SCOPE_UNITS || lexical.size > SCOPE_TOKENS || lexical.none { it.kind == Kind.NAME || it.kind == Kind.FUNCTION })
            return lexical
        return try {
            val code = LuaBufferTokens.read(source)
            if (cancelled.asBoolean) return emptyList()
            if (code.size > SCOPE_TOKENS) return lexical
            val roles = arrayOfNulls<Kind>(code.size)
            val bindings = IntArray(code.size) { -1 }
            fun bind(index: Int, declaration: Int, captured: Boolean) {
                if (declaration >= 0) bindings[index] = code[declaration].start
                roles[index] = when {
                    declaration < 0 -> Kind.GLOBAL
                    captured -> Kind.UPVALUE
                    else -> Kind.LOCAL
                }
            }
            val snapshot = LuaAstSnapshot.read(code)
            if (cancelled.asBoolean) return emptyList()
            if (snapshot?.visitNames(::bind) != true) LuaScopes(code, ::bind)
            if (cancelled.asBoolean) return emptyList()
            var i = 0
            lexical.map { token ->
                if (token.kind != Kind.NAME && token.kind != Kind.FUNCTION) return@map token
                while (i < code.size && code[i].start < token.start) i++
                if (i >= code.size || code[i].start != token.start || code[i].end != token.end) return@map token
                val kind = if (token.kind == Kind.FUNCTION) Kind.FUNCTION else roles[i] ?: return@map token
                token.copy(kind = kind, binding = bindings[i])
            }.takeUnless { cancelled.asBoolean }.orEmpty()
        } catch (_: RuntimeException) {
            // An incomplete or unsupported construct must not erase comments and literals.
            if (cancelled.asBoolean) emptyList() else lexical
        } catch (_: StackOverflowError) {
            if (cancelled.asBoolean) emptyList() else lexical
        }
    }

    private class Scanner(val source: String, val cancelled: BooleanSupplier) {
        private val chars = source.toCharArray()
        private val lexer = LuaLexer(CharArrayReader(chars))
        private val result = ArrayList<Token>()

        // The bundled lexer can scan to EOF repeatedly for adjacent long strings,
        // and emits BAD_CHARACTER for an unclosed one. Isolate opaque spans once.
        fun scan(): List<Token> {
            var code = 0
            var i = 0
            while (i < source.length) {
                if (i % 1024 == 0 && cancelled.asBoolean) return emptyList()
                val comment = source.startsWith("--", i) || (i == 0 && source.startsWith("#!"))
                val end = when {
                    comment -> longEnd(i + 2) ?: lineEnd(i + 2)
                    source[i] == '[' -> longEnd(i)
                    source[i] == '\'' || source[i] == '"' -> quotedEnd(i)
                    else -> null
                }
                if (end == null) {
                    i++
                    continue
                }
                if (end < 0 || !codeTokens(code, i) || result.size >= MAX_TOKENS) return emptyList()
                result.add(Token(i, end, if (comment) Kind.COMMENT else Kind.STRING))
                i = end
                code = i
            }
            return if (codeTokens(code, i) && !cancelled.asBoolean) result else emptyList()
        }

        private fun lineEnd(start: Int): Int {
            var i = start
            while (i < chars.size && chars[i] != '\r' && chars[i] != '\n') {
                if (i % 1024 == 0 && cancelled.asBoolean) return -1
                i++
            }
            return i
        }

        private fun quotedEnd(start: Int): Int {
            var i = start + 1
            while (i < chars.size) {
                if (i % 1024 == 0 && cancelled.asBoolean) return -1
                when (chars[i++]) {
                    chars[start] -> return i
                    '\r', '\n' -> return i - 1
                    '\\' -> if (i < chars.size) {
                        when (chars[i++]) {
                            'z' -> while (i < chars.size && chars[i].isWhitespace()) i++
                            '\r' -> if (chars.getOrNull(i) == '\n') i++
                            '\n' -> if (chars.getOrNull(i) == '\r') i++
                        }
                    }
                }
            }
            return i
        }

        private fun longEnd(start: Int): Int? {
            if (chars.getOrNull(start) != '[') return null
            var i = start + 1
            while (chars.getOrNull(i) == '=') i++
            if (chars.getOrNull(i) != '[') return null
            val width = i - start
            i++
            while (i < chars.size) {
                if (i % 1024 == 0 && cancelled.asBoolean) return -1
                if (chars[i++] != ']') continue
                val close = i - 1
                while (chars.getOrNull(i) == '=') i++
                if (i - close == width && chars.getOrNull(i) == ']') return i + 1
            }
            return i
        }

        private fun codeTokens(from: Int, to: Int): Boolean {
            if (from == to) return true
            lexer.yyreset(CharArrayReader(chars, from, to - from))
            while (true) {
                if (cancelled.asBoolean) return false
                val type = lexer.advance() ?: return true
                val start = from + lexer.yychar()
                val end = start + lexer.yylength()
                if (start < from || end <= start || end > to) return false
                val kind = when (type) {
                    Type.WHITE_SPACE, Type.NEW_LINE -> continue
                    Type.BAD_CHARACTER -> if (chars[start] == '?') Kind.KEYWORD else continue
                    Type.NAME -> Kind.NAME
                    Type.NUMBER -> Kind.NUMBER
                    Type.AND, Type.BREAK, Type.DO, Type.ELSE, Type.ELSEIF, Type.END, Type.FALSE,
                    Type.FOR, Type.FUNCTION, Type.GOTO, Type.IF, Type.IN, Type.LOCAL, Type.NIL,
                    Type.NOT, Type.OR, Type.REPEAT, Type.RETURN, Type.THEN, Type.TRUE, Type.UNTIL,
                    Type.WHILE, Type.LAMBDA, Type.DEFER, Type.SWITCH, Type.CASE, Type.DEFAULT,
                    Type.TRY, Type.CATCH, Type.FINALLY, Type.CONTINUE, Type.WHEN -> Kind.KEYWORD
                    else -> Kind.OPERATOR
                }
                if (result.size >= MAX_TOKENS) return false
                // A call-shaped name is a visual hint. No binding or export is inferred.
                val previous = result.lastOrNull()
                if (type == Type.LPAREN && previous?.kind == Kind.NAME) {
                    result[result.lastIndex] = previous.copy(kind = Kind.FUNCTION)
                }
                result.add(Token(start, end, kind))
            }
        }
    }
}
