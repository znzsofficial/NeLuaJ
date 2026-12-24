package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.editor.LuaValueSyntax.Function
import com.nekolaska.editor.LuaValueSyntax.Companion.MAX_PATHS

/** Collect evidence once per lexical snapshot. A partial set of paths is never published.
 * Consumers decide how to join values (class equality, common table fields, etc.). */
internal class LuaFunctionFlow(private val tokens: List<Token>, private val scopes: LuaScopes) {
    private val syntax get() = scopes.syntax
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun name(i: Int) = tokens.getOrNull(i)?.kind == "name"
    private val results = mutableMapOf<Function, List<LuaAst.Return>?>()
    private val arguments = mutableMapOf<Int, List<LuaValueSyntax.Call>?>()
    private val uses by lazy(LazyThreadSafetyMode.NONE) {
        val index = mutableMapOf<Int, MutableList<Int>>()
        for (i in tokens.indices) {
            val id = scopes.declaration(i)
            if (id < 0) continue
            val group = index.getOrPut(id) { mutableListOf() }
            if (group.size <= MAX_PATHS) group.add(i)
        }
        index
    }

    fun uniqueUse(ref: LuaAst.Name): Int? {
        val owner = scopes.binding(ref.start) ?: return null
        return owner.takeIf { uses[it]?.singleOrNull() == ref.start }
    }

    /** Named, shorthand, or directly assigned local function. */
    fun function(id: Int): Function? {
        if (!scopes.stable(id)) return null
        val start = when {
            at(id - 2) == "local" && at(id - 1) == "function" -> id - 1
            at(id - 1) == "local" && at(id + 1) == "(" -> id - 1
            at(id - 1) == "local" && at(id + 1) == "=" && at(id + 2) == "function" -> id + 2
            else -> return null
        }
        val fn = syntax.function(start) ?: return null
        if (start > id && (syntax.expression(start).stop != fn.end + 1 || at(fn.end + 1) == ",")) return null
        return fn
    }

    fun parameter(id: Int): List<Expr>? {
        if (!scopes.stable(id)) return null
        var first = id
        while (id - first < 64 && at(first - 1) == "," && name(first - 2)) first -= 2
        val open = first - 1
        if (at(open) != "(") return null
        val owner = if (at(open - 1) == "function" && at(open - 2) == "=") open - 3 else open - 1
        if (owner < 0 || !name(owner)) return null
        val fn = function(owner) ?: return null
        if (fn.open != open || id >= fn.body - 1) return null
        if (owner !in arguments) arguments[owner] = directCalls(owner, fn)
        val position = (id - first) / 2
        return arguments[owner]?.map { it.arguments.getOrNull(position) ?: return null }
    }

    private fun directCalls(owner: Int, fn: Function): List<LuaValueSyntax.Call>? {
        val sites = uses[owner] ?: return null
        if (sites.size > MAX_PATHS) return null
        return sites.map { i ->
            if (i <= fn.end || at(i + 1) != "(") return null
            syntax.call(i + 1) ?: return null
        }
    }

    // A pure projection can be resolved per call even when different callers
    // supply unrelated types. No aliases, nested expressions or prior effects.
    fun returnedArgument(fn: Function, open: Int): Expr? {
        val body = syntax.block(fn.body, fn.end) ?: return null
        val result = body.statements.singleOrNull() as? LuaAst.Return ?: return null
        val name = result.values.singleOrNull() as? LuaAst.Name ?: return null
        val id = scopes.binding(name.start) ?: return null
        if (id !in fn.open + 1 until fn.body - 1) return null
        return syntax.call(open)?.arguments?.getOrNull((id - fn.open - 1) / 2)
    }

    data class Projection(val value: LuaAst.Expr, val slot: Int, val width: Int)

    fun projection(id: Int): Projection? {
        val local = syntax.local(id) ?: return null
        if (local.capture || local.names.size !in 2..32 || local.values.isEmpty() ||
            local.values.size > local.names.size) return null
        val position = local.names.indexOfFirst { it.start == id }
        if (position < 0) return null
        val index = minOf(position, local.values.lastIndex)
        val width = if (index == local.values.lastIndex) local.names.size - index else 1
        return Projection(local.values[index], position - index, width)
    }

    // Lua expands only the last ungrouped call. Never project a slot unless
    // every path has the exact explicit width requested by this declaration.
    fun multiple(id: Int): List<Expr>? {
        if (!scopes.stable(id)) return null
        val (value, slot, width) = projection(id) ?: return null
        if (width == 1) return listOf(Expr(value.start, value.stop))
        val call = value as? LuaAst.Call ?: return null
        val target = call.callee as? LuaAst.Name ?: return null
        val fn = function(scopes.binding(target.start) ?: return null) ?: return null
        if (fn.end >= call.start) return null
        return returns(fn, slot, width)
    }

    fun returns(fn: Function): List<Expr>? = returns(fn, 0, 1)

    private fun returns(fn: Function, slot: Int, width: Int): List<Expr>? {
        if (fn !in results) {
            val paths = ArrayList<LuaAst.Return>()
            val body = syntax.block(fn.body, fn.end)
            results[fn] = if (body != null && block(body, 0, paths)) paths else null
        }
        return results[fn]?.map { row ->
            if (row.values.size != width) return null
            val value = row.values[slot]
            Expr(value.start, value.stop)
        }
    }

    // Only complete paths count. Never visit a return in a nested function,
    // loop or exception handler as though it belonged to the enclosing block.
    private fun block(body: LuaAst.Block, level: Int, paths: MutableList<LuaAst.Return>): Boolean {
        if (level > 8) return false
        var locals = 0
        for ((index, statement) in body.statements.withIndex()) {
            if (paths.size >= MAX_PATHS) return false
            val last = index == body.statements.lastIndex
            when (statement) {
                is LuaAst.Local -> if (++locals > 8 || statement.names.size != 1 ||
                    statement.values.size != 1 || statement.capture) return false
                is LuaAst.Return -> {
                    if (!last) return false
                    if (statement.values.size !in 1..32) return false
                    paths.add(statement)
                    return true
                }
                is LuaAst.If -> {
                    if (at(statement.start) != "if") return false
                    for (branch in statement.branches) {
                        if (!block(branch.body, level + 1, paths)) return false
                    }
                    if (statement.exhaustive) return last
                }
                else -> return false
            }
        }
        return false
    }
}
