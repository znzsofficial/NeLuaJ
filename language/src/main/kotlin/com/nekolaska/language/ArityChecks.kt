package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Advisory only. Lua pads missing arguments with nil and discards extra arguments. */
internal object ArityChecks {
    fun range(fn: FunctionExpr, tokens: List<LuaToken>): IntRange {
        val minimum = fn.parameters.indexOfLast { parameter ->
            if (parameter.start in fn.defaults) return@indexOfLast false
            val marker = parameter.stop
            if (tokens.getOrNull(marker)?.text != ":") true
            else {
                var type = marker + 1
                while (tokens.getOrNull(type + 1)?.text == ".") type += 2
                tokens.getOrNull(type)?.text != "nil" && tokens.getOrNull(type + 1)?.text != "?"
            }
        } + 1
        return minimum..fn.parameters.size
    }

    fun openResult(last: Expr?, tokens: List<LuaToken>) =
        last is Call || last is Conditional || last is Selection ||
            last is Literal && tokens[last.start].text == "..."

    fun scan(
        root: Block, tokens: List<LuaToken>,
        facts: SemanticFacts = SemanticFacts(root, tokens),
        report: (Int, String) -> Unit
    ) {
        // Resolve by declaration identity, including writes from captured closures.
        // A method or global can be replaced through an alias, so never infer it by spelling.
        val signatures = mutableMapOf<Int, IntRange>()
        fun record(id: Int, fn: FunctionExpr) {
            if (id in facts.mutable || fn.vararg) return
            signatures[id] = range(fn, tokens)
        }
        facts.index.visit { node ->
            when (node) {
                is FunctionDecl -> if (node.local) record(node.target.start, node.function)
                is Local -> if (!node.capture && node.destructure.isEmpty()) node.names.forEachIndexed { i, name ->
                    val value = node.values.getOrNull(i)
                    if (value is FunctionExpr) record(name.start, value)
                }
                else -> Unit
            }
        }
        if (signatures.isEmpty()) return
        facts.index.visit { call ->
            if (call !is Call || call.callee !is Name) return@visit
            val expected = signatures[facts.owners[call.start]] ?: return@visit
            val last = call.arguments.lastOrNull()
            // Only the final unparenthesized argument can supply an open result list.
            if (openResult(last, tokens)) return@visit
            val actual = call.arguments.size
            if (actual !in expected) {
                val count = if (expected.first == expected.last) expected.last.toString()
                    else "${expected.first} 至 ${expected.last}"
                report(call.start, "函数预计接收 $count 个参数，实际传入 $actual 个")
            }
        }
    }
}
