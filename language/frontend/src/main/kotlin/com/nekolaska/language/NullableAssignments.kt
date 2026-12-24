package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Forward facts about explicit nullable locals, restricted to non-captured
 * bindings. A write replaces knowledge only after evaluating its entire RHS.
 * Each function starts with an empty state and only reads its own locals. */
internal class NullableAssignments(private val syntax: ModernLua.Parsed, private val tracked: Set<Int>,
                                   private val regions: NonNilRegions) {
    private val facts = syntax.facts
    private val tokens = syntax.tokens
    private val guards = NilFlow(facts, tokens, tracked::contains)
    private var budget = 160_000

    fun scan() {
        // A label can bypass a store. Deferred actions have implicit captures.
        if (tokens.any { it.text == "::" || it.text == "defer" }) return
        block(syntax.tree, emptySet())
        facts.index.visit { node ->
            if (node is FunctionExpr && budget > 0) block(node.body, emptySet())
        }
    }

    private fun reads(node: Node, state: Set<Int>) {
        if (state.isEmpty()) return
        budget -= node.stop - node.start
        if (budget < 0) return
        regions.add(node.start, node.stop, state)
        for (i in node.start until node.stop)
            if (facts.owners[i] in state && facts.index.role(i) == "R") facts.nonNil[i] = true
    }

    private fun present(value: Expr?): Boolean = when (value) {
        is Table, is FunctionExpr, is Interpolated -> true
        is Literal -> tokens[value.start].text !in setOf("nil", "...")
        is Group -> present(value.value)
        else -> false
    }

    private fun store(state: MutableSet<Int>, id: Int, value: Expr?) {
        if (id !in tracked) return
        if (present(value) && state.size < 32) state.add(id) else state.remove(id)
    }

    private fun block(body: Block, incoming: Set<Int>): Set<Int> {
        val state = incoming.take(32).toMutableSet()
        for (stmt in body.statements) {
            if (--budget < 0) return emptySet()
            when (stmt) {
                is If -> {
                    val joined = branches(stmt, state)
                    state.clear()
                    state.addAll(joined)
                }
                is Do -> {
                    val after = block(stmt.body, state)
                    state.clear()
                    state.addAll(after)
                }
                is Local -> {
                    reads(stmt, state)
                    if (stmt.destructure.isEmpty() && !stmt.capture)
                        stmt.names.forEachIndexed { i, name -> store(state, name.start, stmt.values.getOrNull(i)) }
                }
                is Assign -> {
                    reads(stmt, state)
                    // A parallel store can contain duplicate targets and open tuples.
                    val direct = stmt.op == "=" && stmt.targets.size == 1
                    for (target in stmt.targets) if (target is Name)
                        store(state, facts.owners[target.start], if (direct) stmt.values.firstOrNull() else null)
                }
                is FunctionDecl -> if (stmt.target is Name) state.remove(facts.owners[stmt.target.start])
                is Invoke, is Return -> reads(stmt, state)
                else -> state.clear() // loops, transfers and exceptional control flow
            }
        }
        return state
    }

    private fun branches(node: If, incoming: Set<Int>): Set<Int> {
        val pending = incoming.toMutableSet()
        var joined: Set<Int>? = null
        for (branch in node.branches) {
            if (--budget < 0) return emptySet()
            val test = branch.test
            if (test != null) reads(test, pending)
            val after = block(branch.body, if (test == null) pending else pending + guards.proven(test, true))
            if (branch.body.statements.lastOrNull() !is Return)
                joined = joined?.intersect(after) ?: after
            if (test != null && pending.size < 32) pending.addAll(guards.proven(test, false).take(32 - pending.size))
        }
        if (!node.exhaustive) return joined?.intersect(pending) ?: pending
        return joined.orEmpty()
    }
}
