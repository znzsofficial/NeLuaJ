package com.nekolaska.editor

import com.nekolaska.editor.LuaAst.*

/** Read-only lookup tables for consumers that enter the tree at a token rather
 * than the root. The work list avoids recursion through long operator chains. */
class LuaAstIndex(root: Block) {
    private val nodes = ArrayList<Node>()

    /** Indexed statements, blocks and expressions in parent-first order.
     * Siblings are not source-ordered. Declaration names, parameters, labels,
     * member keys and import paths are accessible through their parent. */
    fun visit(action: (Node) -> Unit) = nodes.forEach(action)

    private val locals = mutableMapOf<Int, Local>()
    private val expressions = mutableMapOf<Int, Expr>()
    private val tables = mutableMapOf<Int, Table>()
    private val calls = mutableMapOf<Int, Call>()
    private val blocks = mutableMapOf<Int, Block>()
    private val choices = mutableMapOf<Int, If>()
    private val writes = mutableMapOf<Int, String>()
    private val unary = mutableSetOf<Int>()

    fun local(id: Int) = locals[id]
    fun expression(start: Int, stop: Int) = expressions[start]?.takeIf { it.stop == stop }
    fun table(start: Int, stop: Int) = tables[start]?.takeIf { it.stop == stop }
    fun call(open: Int, stop: Int) = calls[open]?.takeIf { it.stop == stop }
    fun block(start: Int, stop: Int): Block? {
        blocks[start]?.takeIf { it.stop == stop }?.let { return it }
        val choice = choices[start]?.takeIf { it.stop == stop } ?: return null
        return Block(start, stop, listOf(choice))
    }
    fun role(index: Int) = writes[index] ?: "R"
    fun isUnary(index: Int) = index in unary

    init {
        val pending = ArrayDeque<Node>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            nodes.add(node)
            if (node is Expr && node.start !in expressions) expressions[node.start] = node
            when (node) {
                is Block -> {
                    blocks[node.start] = node
                    pending.addAll(node.statements)
                }
                is Assign -> {
                    for (target in node.targets) if (target is Name)
                        writes[target.start] = if (node.op == "=") "W" else "R/W"
                    pending.addAll(node.targets)
                    pending.addAll(node.values)
                }
                is Local -> {
                    for (name in node.names) locals[name.start] = node
                    pending.addAll(node.values)
                }
                is FunctionDecl -> {
                    if (!node.local && node.target is Name) writes[node.target.start] = "W"
                    pending.add(node.function)
                }
                is FunctionExpr -> {
                    pending.add(node.body)
                    pending.addAll(node.defaults.values)
                }
                is Return -> pending.addAll(node.values)
                is Invoke -> pending.add(node.call)
                is If -> {
                    choices[node.start] = node
                    pending.addAll(node.branches)
                }
                is Branch -> {
                    node.test?.let(pending::add)
                    pending.add(node.body)
                }
                is Do -> pending.add(node.body)
                is Loop -> {
                    pending.addAll(node.inputs)
                    pending.add(node.body)
                }
                is Try -> {
                    pending.add(node.body)
                    node.handler?.let(pending::add)
                    node.cleanup?.let(pending::add)
                }
                is Defer -> pending.add(node.action)
                is Selection -> {
                    pending.add(node.selector)
                    pending.addAll(node.cases)
                }
                is Case -> {
                    pending.addAll(node.labels)
                    pending.add(node.body)
                }
                is Interpolated -> pending.addAll(node.holes)
                is Conditional -> {
                    pending.add(node.test)
                    pending.addAll(node.yes)
                    pending.addAll(node.no)
                }
                is Table -> {
                    tables[node.start] = node
                    pending.addAll(node.fields)
                }
                is Field -> {
                    node.key?.let(pending::add)
                    pending.add(node.value)
                }
                is Call -> {
                    calls[node.callee.stop] = node
                    pending.add(node.callee)
                    pending.addAll(node.arguments)
                }
                is Binary -> {
                    pending.add(node.left)
                    pending.add(node.right)
                }
                is Unary -> {
                    unary.add(node.start)
                    pending.add(node.operand)
                }
                is Group -> pending.add(node.value)
                is Index -> {
                    pending.add(node.base)
                    pending.add(node.key)
                }
                is Member -> pending.add(node.base)
                is Name, is Literal, is Transfer, is Import, is LuaAst.Error -> Unit
            }
        }
    }
}
