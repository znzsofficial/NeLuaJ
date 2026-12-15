package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token

/** Small syntax trees owned by one LuaScopes snapshot. Ranges are token indices,
 * stop exclusive. The original tokens remain the authority for UTF-16 offsets. */
internal class LuaValueSyntax(
    private val tokens: List<Token>, private val scopes: LuaScopes, completion: Boolean = false
) {
    private val index by lazy(LazyThreadSafetyMode.NONE) { LuaAstSnapshot.read(tokens, completion)?.index }

    data class Expr(val start: Int, val stop: Int)
    data class Table(val fields: Map<String, Expr>)
    data class Function(val open: Int, val body: Int, val end: Int)
    data class Call(val arguments: List<Expr>)
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun name(i: Int) = tokens.getOrNull(i)?.kind == "name"
    private val expressions = mutableMapOf<Int, Expr>()
    private val tables = mutableMapOf<Int, Table>()
    private val functions = mutableMapOf<Int, Function>()
    private val blocks = mutableMapOf<Expr, LuaAst.Block?>()
    private var remainingTokens = 2 * LuaBufferTokens.MAX_TOKENS
    private val calls = mutableMapOf<Int, Call>()
    private var reads = 0

    private fun range(node: LuaAst.Expr): Expr {
        val expr = expressions.getOrPut(node.start) {
            check(++reads <= 1024)
            Expr(node.start, node.stop)
        }
        check(expr.stop == node.stop)
        return expr
    }

    private fun reserve(size: Int): Boolean {
        if (size <= 0 || size > remainingTokens) return false
        remainingTokens -= size
        return true
    }

    fun local(id: Int) = index?.local(id)
    fun node(start: Int, stop: Int) = index?.expression(start, stop)

    fun expression(i: Int): Expr = expressions.getOrPut(i) {
        check(++reads <= 1024)
        Expr(i, scopes.valueEnd(i))
    }

    // Parsing the relevant region prevents an unfinished expression elsewhere
    // in the editor from invalidating a completed function. Cache misses too.
    fun block(start: Int, stop: Int): LuaAst.Block? {
        val range = Expr(start, stop)
        if (range !in blocks) {
            if (blocks.size >= 128) return null
            blocks[range] = index?.block(start, stop) ?: if (reserve(stop - start))
                LuaAstParser.parse(tokens, start, stop) else null
        }
        return blocks[range]
    }

    fun table(open: Int): Table? = tables.getOrPut(open) {
        if (at(open) != "{") return null
        val end = scopes.functionEnd(open) ?: return null
        val table = index?.table(open, end + 1) ?: run {
            if (!reserve(end + 1 - open)) return null
            LuaAstParser.table(tokens, open, end + 1) ?: return null
        }
        if (table.fields.size > 256) return null
        val fields = linkedMapOf<String, Expr>()
        for (field in table.fields) {
            val key = field.key as? LuaAst.Name ?: return null
            if (field.computed || fields.put(tokens[key.start].text, range(field.value)) != null) return null
        }
        Table(fields)
    }

    fun function(start: Int): Function? = functions.getOrPut(start) {
        val open = when {
            at(start + 1) == "(" -> start + 1
            at(start + 2) == "." && name(start + 1) && name(start + 3) -> start + 4
            else -> start + 2
        }
        if (at(start) != "function" && at(start) != "local" || at(open) != "(") return null
        val end = scopes.functionEnd(start) ?: return null
        if (at(end) != "end" || tokens[end].start == tokens[end].end) return null
        Function(open, (scopes.functionEnd(open) ?: return null) + 1, end)
    }

    fun call(open: Int): Call? = calls.getOrPut(open) {
        if (at(open) != "(") return null
        val end = scopes.functionEnd(open) ?: return null
        if (tokens[end].start == tokens[end].end) return null
        val args = index?.call(open, end + 1)?.arguments ?: run {
            if (!reserve(end + 1 - open)) return null
            LuaAstParser.arguments(tokens, open, end + 1) ?: return null
        }
        if (args.size > 32) return null
        Call(args.map(::range))
    }

    companion object {
        const val MAX_PATHS = 16
    }
}
