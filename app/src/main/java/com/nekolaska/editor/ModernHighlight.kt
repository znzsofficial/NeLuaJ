package com.nekolaska.editor

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaHighlight.Kind
import com.nekolaska.editor.LuaHighlight.Token
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import java.util.function.BooleanSupplier

/** Owned by one buffer revision. Highlighting and diagnostics share the same parse. */
class ModernHighlight(private val source: String) {
    val analysis by lazy { NeLuaSource.analyze(source) }

    fun scan(cancelled: BooleanSupplier): List<Token> {
        if (cancelled.asBoolean || '\u0000' in source) return emptyList()
        val tree = analysis.parsed ?: return LuaHighlight.scan(source, cancelled)
        if (cancelled.asBoolean) return emptyList()
        val code = tree.tokens
        val roles = arrayOfNulls<Kind>(code.size)
        val bindings = IntArray(code.size) { -1 }
        LuaAstBindings.visit(code, tree.tree) { id, declaration, captured ->
            if (declaration >= 0) bindings[id] = code[declaration].start
            roles[id] = when {
                declaration < 0 -> Kind.GLOBAL
                captured -> Kind.UPVALUE
                else -> Kind.LOCAL
            }
        }
        if (cancelled.asBoolean) return emptyList()
        LuaAstIndex(tree.tree).visit { node ->
            when (node) {
                is FunctionExpr -> if (node.async)
                    roles[if (node.arrow == null) node.start - 1 else node.start] = Kind.KEYWORD
                is Call -> if (node.prefixAwait) roles[node.start] = Kind.KEYWORD
                is Import -> {
                    roles[node.start] = Kind.KEYWORD
                    node.alias?.let { roles[it.start - 1] = Kind.KEYWORD }
                }
                else -> Unit
            }
        }
        return spans(roles, bindings, tree, cancelled)
    }

    private fun spans(roles: Array<Kind?>, bindings: IntArray, parsed: ModernLua.Parsed,
                      cancelled: BooleanSupplier): List<Token> {
        val out = ArrayList<Token>()
        val code = parsed.tokens
        val shapeNames = parsed.shapeNames.values.toSet()
        val annotations = analysis.annotations.mapTo(hashSetOf()) { it.offset }
        annotations.addAll(parsed.returnTypes.keys)
        for ((i, token) in code.withIndex()) {
            if (token.start !in annotations || code.getOrNull(i + 1)?.text != ":") continue
            var j = i + 2
            while (j < code.size && code[j].kind == "name") {
                roles[j] = Kind.KEYWORD
                if (code.getOrNull(j + 1)?.text != ".") break
                j += 2
            }
        }
        var offset = 0
        // The source lexer skips whitespace and comments only. Preserve opaque
        // gaps even between adjacent fragments of a nested interpolated string.
        fun gap(until: Int) {
            while (offset < until && (source[offset].isWhitespace() || source[offset] == '\uFEFF')) offset++
            var end = until
            while (end > offset && source[end - 1].isWhitespace()) end--
            if (offset < end) out.add(Token(offset, end, Kind.COMMENT))
        }
        for ((i, token) in code.withIndex()) {
            if (cancelled.asBoolean) return emptyList()
            gap(token.start)
            val kind = when {
                token.kind == "string" || token.kind.startsWith("template") -> Kind.STRING
                token.kind == "number" -> Kind.NUMBER
                token.kind != "name" -> Kind.OPERATOR
                roles[i] == Kind.KEYWORD || LuaAstParser.reserved(token.text) -> Kind.KEYWORD
                i in shapeNames || token.text == "type" && i + 1 in shapeNames -> Kind.KEYWORD
                code.getOrNull(i + 1)?.text == "(" -> Kind.FUNCTION
                roles[i] != null -> roles[i]!!
                else -> Kind.NAME
            }
            out.add(Token(token.start, token.end, kind, bindings[i]))
            offset = token.end
        }
        gap(source.length)
        return if (out.size > LuaHighlight.MAX_TOKENS || cancelled.asBoolean) emptyList() else out
    }

}
