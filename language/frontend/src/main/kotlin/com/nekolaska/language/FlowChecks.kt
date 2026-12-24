package com.nekolaska.language

import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstIndex

/** Fallthrough of structured statements only. Never assume a call throws or a loop runs.
 * Transfer targets are local to the enclosing block chain, not a nested function. */
internal object FlowChecks {
    fun scan(root: Block, tokens: List<LuaToken>, index: LuaAstIndex = LuaAstIndex(root),
             modern: Boolean = false, report: (Int, String) -> Unit) {
        val blocks = ArrayList<Block>()
        index.visit { if (it is Block) blocks.add(it) }
        val exits = hashSetOf<Block>()
        val deadUntil = IntArray(tokens.size)

        // The index visits parents first. In reverse every branch is already summarized.
        for (block in blocks.asReversed()) {
            var stopped = false
            var firstDead = -1
            for (stmt in block.statements) {
                // Labels can be reached from outside this run of statements. Do not try
                // to resolve arbitrary gotos or diagnose parser recovery placeholders.
                if (stmt is LuaAst.Error || (stmt is Transfer && stmt.label != null)) {
                    stopped = false
                    firstDead = -1
                } else if (stopped) {
                    if (firstDead < 0) firstDead = stmt.start
                    deadUntil[firstDead] = stmt.stop
                } else {
                    stopped = when (stmt) {
                        is Return -> true
                        is Transfer -> tokens[stmt.start].text in setOf("break", "continue")
                        is Do -> stmt.body in exits
                        is If -> stmt.exhaustive && stmt.branches.all { it.body in exits }
                        is Try -> modern && stmt.body in exits && (stmt.handler == null || stmt.handler in exits)
                        // Do not propagate returns through legacy protected calls, deferred
                        // actions, function declarations or loops.
                        else -> false
                    }
                }
            }
            if (stopped) exits.add(block)
        }

        // Report only the first token of each unreachable run, suppressing its descendants.
        var i = root.start
        while (i < root.stop) {
            val next = deadUntil[i]
            if (next > i) {
                report(i, "前面的控制流已退出，此处代码不可达")
                i = next
            } else i++
        }
    }
}
