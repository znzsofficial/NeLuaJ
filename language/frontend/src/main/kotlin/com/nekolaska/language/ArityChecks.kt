package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Advisory only. Lua pads missing arguments with nil and discards extra arguments. */
internal object ArityChecks {
    fun range(fn: FunctionExpr, tokens: List<LuaToken>, types: ModernTypes? = null): IntRange {
        val minimum = fn.parameters.indexOfLast { parameter ->
            if (parameter.start in fn.defaults) return@indexOfLast false
            types?.declaration(parameter.start)?.let { return@indexOfLast it !== SemanticType.Nil && it !is SemanticType.Nullable }
            val marker = parameter.stop
            if (tokens.getOrNull(marker)?.text != ":") true
            else {
                var type = marker + 1
                while (tokens.getOrNull(type + 1)?.text == ".") type += 2
                tokens.getOrNull(type)?.text != "nil" && tokens.getOrNull(type + 1)?.text != "?"
            }
        } + 1
        return minimum..(if (fn.vararg) Int.MAX_VALUE else fn.parameters.size)
    }

    fun describe(range: IntRange): String = when {
        range.last == Int.MAX_VALUE -> "至少 ${range.first}"
        range.first == range.last -> range.first.toString()
        else -> "${range.first} 至 ${range.last}"
    }

    fun openResult(last: Expr?, tokens: List<LuaToken>) =
        last is Call || last is Conditional || last is Selection ||
            last is Literal && tokens[last.start].text == "..."

    fun scan(
        root: Block, tokens: List<LuaToken>,
        facts: SemanticFacts = SemanticFacts(root, tokens),
        types: ModernTypes? = null,
        report: (Int, String) -> Unit
    ) {
        val signatures = mutableMapOf<FunctionExpr, IntRange>()
        facts.index.visit { call ->
            if (call !is Call || call.prefixAwait) return@visit
            val expected = types?.callbackContract(call.callee)?.arity ?: run {
                val fn = facts.callTargets.resolve(call.callee) ?: return@visit
                signatures.getOrPut(fn) { range(fn, tokens, types) }
            }
            val last = call.arguments.lastOrNull()
            // Only the final unparenthesized argument can supply an open result list.
            val actual = when {
                last is Call -> call.arguments.lastIndex + (types?.callResults(last)?.takeUnless { it.open }?.slots?.size ?: return@visit)
                openResult(last, tokens) -> return@visit
                else -> call.arguments.size
            }
            if (actual !in expected) {
                val count = describe(expected)
                report(call.start, "函数预计接收 $count 个参数，实际传入 $actual 个")
            }
        }
    }
}
