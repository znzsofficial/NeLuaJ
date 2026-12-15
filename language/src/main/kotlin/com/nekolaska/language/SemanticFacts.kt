package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstIndex

/** Per-buffer lexical identities. -1 means global, -2 is not a resolved reference. */
internal class SemanticFacts(root: Block, private val tokens: List<LuaToken>) {
    val index = LuaAstIndex(root)
    val owners = IntArray(tokens.size) { -2 }
    val mutable = hashSetOf<Int>()
    val nonNil = BooleanArray(tokens.size)
    private var budget = 300_000

    init {
        LuaAstBindings.visit(tokens, root) { use, declaration, _ ->
            owners[use] = declaration
            if (declaration >= 0 && index.role(use) != "R") mutable.add(declaration)
        }
        index.visit { node ->
            when (node) {
                is Block -> node.statements.forEach { if (it is If) guards(it, node.stop) }
                is Binary -> if (node.op == "and" || node.op == "or") {
                    val left = node.left
                    val id = guardedName(left)
                    if (id != null && id >= 0 && id !in mutable &&
                        (node.op == "and") == truthProvesPresence(left))
                        mark(id, node.right.start, node.right.stop)
                }
                else -> Unit
            }
        }
    }

    private fun name(expr: Expr) = (expr as? Name)?.let { owners[it.start] }
    private fun word(expr: Expr) = tokens[expr.start].text
    private fun mark(id: Int, start: Int, stop: Int) {
        budget -= stop - start
        check(budget >= 0)
        for (i in start until stop) if (owners[i] == id) nonNil[i] = true
    }

    /** A local with any later write or captured write is not stable enough to narrow. */
    private fun guards(node: If, blockStop: Int) {
        val first = node.branches.first()
        val test = first.test ?: return
        val positive = truthProvesPresence(test)
        val id = guardedName(test) ?: return
        if (id < 0 || id in mutable) return
        val start = if (positive) first.body.start else first.body.stop
        val stop = when {
            positive -> first.body.stop
            first.body.statements.lastOrNull() is Return -> blockStop
            else -> node.stop
        }
        mark(id, start, stop)
    }

    private fun truthProvesPresence(test: Expr) = test is Name || test is Binary && test.op == "~="
    private fun guardedName(test: Expr): Int? = when {
        test is Name -> name(test)
        test is Binary && test.op in setOf("==", "~=") -> {
            when {
                test.right is Literal && word(test.right) == "nil" -> name(test.left)
                test.left is Literal && word(test.left) == "nil" -> name(test.right)
                else -> null
            }
        }
        else -> null
    }
}
