package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Per-snapshot direct call targets. No execution, prototype lookup or name-based
 * matching of members. A write through a nested closure also invalidates a local. */
internal class CallTargets(root: Block, private val tokens: List<LuaToken>, private val facts: SemanticFacts) {
    private val functions = mutableMapOf<Int, FunctionExpr>()
    private val globals = mutableMapOf<String, Int>()
    private val written = hashSetOf<String>()
    private var dynamicEnvironment = false
    private var indirectGlobals = false

    fun isBuiltin(name: Name, expected: String) = !dynamicEnvironment && !indirectGlobals && expected !in written &&
        facts.owners[name.start] == -1 && tokens[name.start].text == expected

    init {
        val repeated = hashSetOf<String>()
        for (i in tokens.indices) {
            when (tokens[i].text) {
                "_G", "_ENV", "rawset", "setfenv", "load", "loadfile", "dofile" -> dynamicEnvironment = true
                "getfenv", "loadstring", "debug" -> indirectGlobals = true
            }
            if (facts.owners[i] == -1 && facts.index.role(i) != "R" && !written.add(tokens[i].text))
                repeated.add(tokens[i].text)
        }
        if (!dynamicEnvironment) for (stmt in root.statements) {
            if (stmt !is FunctionDecl || stmt.local || stmt.target !is Name) continue
            val id = stmt.target.start
            val name = tokens[id].text
            if (facts.owners[id] == -1 && name !in repeated) {
                globals[name] = id
                functions[id] = stmt.function
            }
        }
        facts.index.visit { node ->
            if (node is FunctionDecl && node.local && node.target.start !in facts.mutable)
                functions[node.target.start] = node.function
        }
        // Resolve stable aliases once, in declaration order. A local initializer
        // sees the previous lexical binding, even if names are identical.
        for (id in tokens.indices) {
            val local = facts.index.local(id) ?: continue
            if (id != local.names.first().start || local.capture || local.destructure.isNotEmpty()) continue
            local.names.forEachIndexed { i, name ->
                if (name.start !in facts.mutable) {
                    val value = local.values.getOrNull(i) ?: return@forEachIndexed
                    resolve(value)?.let { functions[name.start] = it }
                }
            }
        }
    }

    fun resolve(callee: Expr): FunctionExpr? {
        var expr = callee
        while (expr is Group) expr = expr.value
        if (expr is Member || expr is Index) {
            expr = facts.tables.member(expr) ?: return null
            while (expr is Group) expr = expr.value
        }
        if (expr is FunctionExpr) return expr
        if (expr !is Name) return null
        val owner = facts.owners[expr.start]
        val id = if (owner == -1) globals[tokens[expr.start].text]?.takeIf { it < expr.start } else owner
        return functions[id]
    }
}
