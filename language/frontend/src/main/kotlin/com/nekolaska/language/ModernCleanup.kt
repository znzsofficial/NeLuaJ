package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Compatibility lowering. A protected callback returns a control tag followed by the
 * original result list. Forward a tag only across the callbacks it actually exits.
 * The host keeps the list intact (including holes) until finally has completed. */
internal class ModernCleanup(
    private val parsed: ModernLua.Parsed,
    private val edits: MutableMap<Int, String>,
    private val suffixes: MutableMap<Int, MutableList<String>>,
    private val tag: String,
    names: Set<String>
) {
    private val tokens = parsed.tokens
    private val unpack = generateSequence(0) { it + 1 }.map { "__result$it" }.first { it !in names }
    private class Scope(val protected: Boolean = false) {
        var returns = false
        var breaks = false
        var next: String? = null
    }

    /** Retain this alongside Parsed when compatibility output may be requested later. */
    class Analysis(val parsed: ModernLua.Parsed) {
        private val functions = mutableListOf<Block>()
        val issue = validate(parsed, functions)

        fun visitBodies(visit: (Block) -> Unit) {
            visit(parsed.tree)
            functions.forEach(visit)
        }
    }

    companion object {
        private fun validate(parsed: ModernLua.Parsed, functions: MutableList<Block>): ModernLua.Issue? {
            val tokens = parsed.tokens
            fun reject(i: Int, message: String) = ModernLua.Issue(tokens[i].start, message)

            // Only entering a cleanup resets loop visibility. A nested try/catch
            // can still transfer to a loop declared inside the same cleanup.
            fun check(body: Block, cleanup: Boolean = false, inLoop: Boolean = false): ModernLua.Issue? {
                for (stmt in body.statements) when (stmt) {
                    is Do -> check(stmt.body, cleanup, inLoop)?.let { return it }
                    is If -> for (branch in stmt.branches) {
                        check(branch.body, cleanup, inLoop)?.let { return it }
                    }
                    is Loop -> check(stmt.body, cleanup, true)?.let { return it }
                    is Try -> {
                        if (stmt.handler == null && stmt.cleanup == null)
                            return reject(stmt.start, "try 需要 catch 或 finally")
                        check(stmt.body, cleanup, inLoop)?.let { return it }
                        stmt.handler?.let { check(it, cleanup, inLoop) }?.let { return it }
                        stmt.cleanup?.let { check(it, true) }?.let { return it }
                    }
                    is Defer -> when (val action = stmt.action) {
                        is Do -> check(action.body, true)?.let { return it }
                        is Invoke -> Unit
                        else -> return reject(stmt.start, "defer 后需要函数调用或 do … end")
                    }
                    is Return -> if (cleanup) return reject(stmt.start, "清理代码不能返回外层函数")
                    is Transfer -> if (cleanup && !inLoop && tokens[stmt.start].text != "::")
                        return reject(stmt.start, "清理代码不能跳出外层循环")
                    else -> Unit
                }
                return null
            }

            check(parsed.tree)?.let { return it }
            // Parent-first visitation lets a nested function reset the surrounding
            // cleanup restriction. Its own deferred actions may impose it again.
            val cleaning = BooleanArray(tokens.size)
            var issue: ModernLua.Issue? = null
            parsed.index.visit { node ->
                if (issue != null) return@visit
                when (node) {
                    is Try -> node.cleanup?.let { cleaning.fill(true, it.start, it.stop) }
                    is Defer -> cleaning.fill(true, node.action.start, node.action.stop)
                    is FunctionExpr -> {
                        cleaning.fill(false, node.start, node.stop)
                        functions.add(node.body)
                        issue = check(node.body)
                    }
                    is Call -> if (cleaning[node.start]) {
                        var target = node.callee
                        while (target is Group) target = target.value
                        if (node.prefixAwait || target is Name && tokens[target.start].text == "await" &&
                            parsed.facts.owners[target.start] == -1)
                            issue = reject(target.start, "清理代码不能直接挂起，请在退出前等待任务完成")
                    }
                    else -> Unit
                }
            }
            return issue
        }
    }

    fun emit(analysis: Analysis) {
        require(analysis.parsed === parsed && analysis.issue == null)
        analysis.visitBodies { block(it, Scope(), 0) }
    }

    private fun block(body: Block, scope: Scope, loops: Int) {
        for (stmt in body.statements) {
            when (stmt) {
                is Do -> block(stmt.body, scope, loops)
                is If -> stmt.branches.forEach { block(it.body, scope, loops) }
                is Loop -> block(stmt.body, scope, loops + 1)
                is Try -> attempt(stmt, scope, loops)
                is Defer -> {
                    (stmt.action as? Do)?.let { block(it.body, Scope(), 0) }
                    edits[stmt.start] = "local $tag <close> = _ENV.__nl_defer(function() "
                    suffixes.getOrPut(stmt.stop - 1) { mutableListOf() }.add(" end); ")
                }
                is Return -> if (scope.protected) {
                    scope.returns = true
                    edits[stmt.start] = if (stmt.values.isEmpty()) "return 1 " else "return 1, "
                }
                is Transfer -> if (loops == 0 && tokens[stmt.start].text != "::") {
                    if (!scope.protected) continue
                    val label = stmt.label
                    if (tokens[stmt.start].text == "break") {
                        scope.breaks = true
                        edits[stmt.start] = "do return 2 end "
                    } else {
                        // LuaLocalLowering replaces a bound continue with a fresh goto.
                        scope.next = if (label == null) "continue" else "goto " + tokens[label.start].text
                        if (label != null) edits[label.start] = ""
                        edits[stmt.start] = "do return 3 end "
                    }
                }
                else -> Unit
            }
        }
    }

    private fun attempt(stmt: Try, outer: Scope, loops: Int) {
        val inner = Scope(protected = true)
        block(stmt.body, inner, 0)
        stmt.handler?.let { block(it, inner, 0) }
        stmt.cleanup?.let { block(it, Scope(), 0) }
        edits[stmt.start] = "do local $tag, $unpack = _ENV.__nl_try(function() "
        if (stmt.handler != null) {
            val at = stmt.body.stop
            edits[at] = if (tokens[at + 1].text == "(") " end, function" else " end, function() "
        }
        if (stmt.cleanup != null) {
            edits[stmt.cleanup.start - 1] = if (stmt.handler == null)
                " end, nil, function() " else " end, function() "
        }
        edits[stmt.stop - 1] = buildString {
            append(" end); ")
            if (inner.returns) {
                outer.returns = true
                append("if $tag == 1 then return ")
                if (outer.protected) append("1, ")
                append("$unpack() end ")
            }
            val forward = outer.protected && loops == 0
            if (inner.breaks) {
                if (forward) outer.breaks = true
                append(if (forward) "if $tag == 2 then return 2 end " else "if $tag == 2 then break end ")
            }
            inner.next?.let { jump ->
                if (forward) outer.next = jump
                append("if $tag == 3 then ").append(if (forward) "return 3" else jump).append(" end ")
            }
            append("end ")
        }
    }
}
