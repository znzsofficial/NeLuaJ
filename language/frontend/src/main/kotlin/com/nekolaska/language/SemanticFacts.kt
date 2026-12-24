package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstIndex

/** A partial name has no binding yet. Keep the declarations proven at its position. */
internal class NonNilRegions {
    private class Region(val start: Int, val stop: Int, val ids: Set<Int>)
    private val regions = mutableListOf<Region>()

    fun add(start: Int, stop: Int, ids: Set<Int>) {
        if (start < stop && ids.isNotEmpty()) regions.add(Region(start, stop, ids.toSet()))
    }

    fun collect(at: Int, into: MutableSet<Int>) {
        for (region in regions) if (at >= region.start && at < region.stop) into.addAll(region.ids)
    }
}

/** Per-buffer lexical identities. -1 means global, -2 is not a resolved reference. */
internal class SemanticFacts(root: Block, private val tokens: List<LuaToken>, val index: LuaAstIndex = LuaAstIndex(root)) {
    val tables by lazy { TableReads(this, tokens) }
    val callTargets by lazy { CallTargets(root, tokens, this) }
    val owners = IntArray(tokens.size) { -2 }
    val mutable = hashSetOf<Int>()
    val captured = hashSetOf<Int>()
    val nonNil = BooleanArray(tokens.size)
    val guards = NonNilRegions()
    init {
        LuaAstBindings.visit(tokens, root) { use, declaration, capturedUse ->
            owners[use] = declaration
            if (capturedUse && declaration >= 0) captured.add(declaration)
            if (declaration >= 0 && index.role(use) != "R") mutable.add(declaration)
        }
        NilFlow(this, tokens).scan()
    }
}

/** Facts are keyed by lexical declarations, never by spelling. Track only non-nil:
 * the false branch of a bare name may still contain the boolean false. */
internal class NilFlow(private val facts: SemanticFacts, private val tokens: List<LuaToken>,
                       private val eligible: (Int) -> Boolean = { it !in facts.mutable }) {
    private var budget = 300_000
    private val hasLabels = tokens.any { it.text == "::" }

    fun scan() {
        facts.index.visit { node ->
            if (budget <= 0) return@visit
            when (node) {
                is Block -> node.statements.forEach { if (it is If) branches(it, node.stop) }
                is Binary -> if (node.op == "and" || node.op == "or")
                    mark(proven(node.left, node.op == "and"), node.right)
                is Conditional -> {
                    val yes = proven(node.test, true)
                    val no = proven(node.test, false)
                    node.yes.forEach { mark(yes, it) }
                    node.no.forEach { mark(no, it) }
                }
                is Loop -> if (tokens[node.start].text == "while")
                    node.inputs.singleOrNull()?.let { mark(proven(it, true), node.body) }
                else -> Unit
            }
        }
    }

    private fun mark(ids: Set<Int>, node: Node) = mark(ids, node.start, node.stop)

    private fun mark(ids: Set<Int>, start: Int, stop: Int) {
        if (ids.isEmpty()) return
        budget -= stop - start
        if (budget < 0) return
        facts.guards.add(start, stop, ids)
        for (i in start until stop) if (facts.owners[i] in ids) facts.nonNil[i] = true
    }

    // A failed test reaches the next elseif. Only paths still reaching the
    // end of the chain contribute to the intersection after the statement.
    private fun branches(node: If, blockStop: Int) {
        var pending = emptySet<Int>()
        var joined: Set<Int>? = null
        for (branch in node.branches) {
            if (budget <= 0) return
            val test = branch.test
            if (test != null) mark(pending, test)
            val inside = if (test == null) pending else union(pending, proven(test, true))
            mark(inside, branch.body)
            if (branch.body.statements.lastOrNull() !is Return)
                joined = joined?.intersect(inside) ?: inside
            if (test != null) pending = union(pending, proven(test, false))
        }
        if (!node.exhaustive) joined = joined?.intersect(pending) ?: pending
        if (!hasLabels) mark(joined.orEmpty(), node.stop, blockStop)
    }

    private fun union(a: Set<Int>, b: Set<Int>) = when {
        a.isEmpty() -> b
        b.isEmpty() || a.size + b.size > 32 -> a
        else -> a + b
    }

    private fun stable(expr: Expr): Set<Int> {
        if (expr !is Name) return emptySet()
        val id = facts.owners[expr.start]
        return if (id >= 0 && eligible(id)) setOf(id) else emptySet()
    }

    private tailrec fun unwrap(expr: Expr): Expr =
        if (expr is Group) unwrap(expr.value) else expr

    fun proven(condition: Expr, truth: Boolean, depth: Int = 0): Set<Int> {
        if (--budget < 0 || depth >= 48) return emptySet()
        val test = unwrap(condition)
        if (test is Unary && test.op == "not") return proven(test.operand, !truth, depth + 1)
        if (test is Binary) {
            if (test.op == "and" || test.op == "or") {
                val left = proven(test.left, truth, depth + 1)
                val right = proven(test.right, truth, depth + 1)
                return if ((test.op == "and") == truth) union(left, right) else left.intersect(right)
            }
            if (test.op == if (truth) "~=" else "==") {
                val left = unwrap(test.left)
                val right = unwrap(test.right)
                if (left is Literal && tokens[left.start].text == "nil") return stable(right)
                if (right is Literal && tokens[right.start].text == "nil") return stable(left)
            }
        }
        return if (truth) stable(test) else emptySet()
    }
}
