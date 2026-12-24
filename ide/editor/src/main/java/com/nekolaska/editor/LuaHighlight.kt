package com.nekolaska.editor

import com.nekolaska.language.LuaLexer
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
        val spans = LuaLexer.highlight(source, cancelled)
        val result = ArrayList<Token>(spans.size)
        for (token in spans) {
            if (cancelled.asBoolean) return emptyList()
            val kind = when (token.kind) {
                "string" -> Kind.STRING
                "comment" -> Kind.COMMENT
                "number" -> Kind.NUMBER
                "name" -> if (LuaAstParser.reserved(token.text)) Kind.KEYWORD else Kind.NAME
                else -> if (token.text == "?") Kind.KEYWORD else Kind.OPERATOR
            }
            if (token.text == "(" && result.lastOrNull()?.kind == Kind.NAME)
                result[result.lastIndex] = result.last().copy(kind = Kind.FUNCTION)
            result.add(Token(token.start, token.end, kind))
        }
        return result
    }

    /** Optional scope pass for the workbench. Never replace a lexical span on a partial match. */
    @JvmStatic fun scanWithScopes(source: String, cancelled: BooleanSupplier): List<Token> {
        if (EditorDialect.usesNeLua(source) && source.length <= SCOPE_UNITS)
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
}
