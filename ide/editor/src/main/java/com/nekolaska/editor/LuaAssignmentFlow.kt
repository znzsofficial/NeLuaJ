package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr

/** Forward reaching definitions for one lexical binding. An empty set exits the
 * block, a null member means the path has not established a value. A null set
 * aborts the entire query, including any previously collected alternatives. */
internal class LuaAssignmentFlow(private val tokens: List<Token>, writes: List<Int>) {
    private val pending = writes.toMutableSet()
    private var remaining = 128

    fun resolve(block: LuaAst.Block, initial: Expr?): LuaScopes.Assignment? {
        val result = walk(block, setOf(initial), 0) ?: return null
        // A write hidden in a closure, expression or unrelated construct must
        // invalidate the whole result even when a later statement overwrites it.
        if (pending.isNotEmpty() || result.isEmpty() || null in result) return null
        return LuaScopes.Assignment(block.start, result.filterNotNull())
    }

    private fun walk(block: LuaAst.Block, input: Set<Expr?>, depth: Int): Set<Expr?>? {
        if (depth > 8) return null
        var active = input
        for (stmt in block.statements) {
            if (--remaining < 0) return null
            when (stmt) {
                is LuaAst.Assign -> if (pending.remove(stmt.start)) {
                    if (stmt.op != "=" || stmt.targets.singleOrNull() !is LuaAst.Name) return null
                    val value = stmt.values.singleOrNull() ?: return null
                    active = setOf(Expr(value.start, value.stop))
                }
                is LuaAst.Return -> return emptySet()
                is LuaAst.If -> {
                    if (tokens[stmt.start].text != "if" || stmt.branches.size > LuaValueSyntax.MAX_PATHS)
                        return null
                    val joined = linkedSetOf<Expr?>()
                    if (!stmt.exhaustive) joined.addAll(active)
                    for (branch in stmt.branches) {
                        joined.addAll(walk(branch.body, active, depth + 1) ?: return null)
                        if (joined.size > LuaValueSyntax.MAX_PATHS) return null
                    }
                    active = joined
                }
                is LuaAst.Do -> active = walk(stmt.body, active, depth + 1) ?: return null
                is LuaAst.Local, is LuaAst.Invoke -> Unit
                else -> return null
            }
            if (active.isEmpty()) break
        }
        return active
    }
}
