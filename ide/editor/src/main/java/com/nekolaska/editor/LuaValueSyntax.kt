package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.rules.JavaSetterRules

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

    class Callback(val setter: LuaAst.Member, val method: String?, val position: Int, val property: Boolean)
    private val callbacks by lazy(LazyThreadSafetyMode.NONE) {
        val functions = mutableMapOf<Int, LuaAst.FunctionExpr>()
        index?.visit { if (it is LuaAst.FunctionDecl && it.local) functions[it.target.start] = it.function }
        fun argument(expr: LuaAst.Expr): LuaAst.Expr? {
            if (expr !is LuaAst.Name) return expr
            val id = scopes.flow.uniqueUse(expr) ?: return null
            functions[id]?.let { return it.takeIf { fn -> fn.stop <= expr.start } }
            val decl = local(id) ?: return null
            if (decl.capture || decl.names.size != 1 || decl.destructure.isNotEmpty() || decl.stop > expr.start) return null
            return decl.values.singleOrNull()
        }
        buildMap<Int, Callback> {
            index?.visit { node ->
                val setter: LuaAst.Member
                val input: LuaAst.Expr
                when (node) {
                    is LuaAst.Call -> {
                        setter = node.callee as? LuaAst.Member ?: return@visit
                        input = node.arguments.singleOrNull() ?: return@visit
                    }
                    is LuaAst.Assign -> {
                        if (node.op != "=") return@visit
                        setter = node.targets.singleOrNull() as? LuaAst.Member ?: return@visit
                        input = node.values.singleOrNull() ?: return@visit
                    }
                    else -> return@visit
                }
                val name = at(setter.key.start) ?: return@visit
                val property = node is LuaAst.Assign
                if (property) {
                    if (JavaSetterRules.listenerName(name) == null) return@visit
                } else if (!name.startsWith("setOn") || !name.endsWith("Listener")) return@visit
                fun bind(fn: LuaAst.FunctionExpr, method: String?) {
                    fn.parameters.forEachIndexed { i, param -> put(param.start, Callback(setter, method, i, property)) }
                }
                when (val arg = argument(input)) {
                    is LuaAst.FunctionExpr -> bind(arg, null)
                    is LuaAst.Table -> {
                        if (arg.fields.any { it.computed || it.key !is LuaAst.Name } ||
                            arg.fields.distinctBy { at(it.key!!.start) }.size != arg.fields.size) return@visit
                        for (field in arg.fields) bind(argument(field.value) as? LuaAst.FunctionExpr ?: continue, at(field.key!!.start))
                    }
                    else -> Unit
                }
            }
        }
    }
    fun callback(id: Int) = callbacks[id]
    private val indices by lazy(LazyThreadSafetyMode.NONE) {
        buildMap<Int, LuaAst.Index> { index?.visit { if (it is LuaAst.Index) put(it.stop - 1, it) } }
    }
    fun indexed(close: Int) = indices[close]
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
