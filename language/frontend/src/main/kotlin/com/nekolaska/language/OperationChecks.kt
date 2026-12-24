package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Only reason about primitive values. A table or Java object may implement an operator. */
internal object OperationChecks {
    private val primitive = setOf("nil", "boolean", "number", "string", "function")
    private val arithmetic = setOf("+", "-", "*", "/", "//", "%", "^", "&", "|", "~", "<<", ">>")
    private val order = setOf("<", "<=", ">", ">=")

    fun scan(tokens: List<LuaToken>, facts: SemanticFacts, hints: LuaTypeHints,
             guarded: Set<Member>, inferred: Map<Int, String>, report: (Int, String) -> Unit) {
        val types = mutableMapOf<Int, String>()
        fun type(expr: Expr): String? = when (expr) {
            is Literal -> tokens[expr.start].let { token ->
                when {
                    token.kind == "number" || token.kind == "string" -> token.kind
                    token.text == "nil" -> "nil"
                    token.text == "true" || token.text == "false" -> "boolean"
                    else -> null
                }
            }
            is Interpolated -> "string"
            is FunctionExpr -> "function"
            is Group -> type(expr.value)
            is Name -> {
                val id = facts.owners[expr.start]
                val value = hints.typeOf(id) ?: types[id]
                val narrowed = if (facts.nonNil[expr.start]) value?.removeSuffix("?") else value
                narrowed?.let(LuaPrimitives::operationType)
            }
            else -> null
        }
        // The index is parent-first but siblings are visited in reverse source order.
        for (id in tokens.indices) {
            if (id in facts.mutable || facts.owners[id] != id) continue
            val local = facts.index.local(id) ?: continue
            val binding = inferred[tokens[id].start]
            if (binding != null) {
                types[id] = binding
                continue
            }
            if (local.destructure.isNotEmpty() || local.names.size != 1 || local.capture) continue
            val value = local.values.singleOrNull()
            if (value != null) type(value)?.let { types[id] = it }
            else if (local.values.isEmpty()) types[id] = "nil"
        }

        fun receiver(base: Expr, call: Boolean) {
            val value = type(base) ?: return
            if (value == "nil" || value.endsWith('?')) {
                report(base.start, "接收者可能为 nil，请先判空")
            } else if (value in primitive && value != (if (call) "function" else "string")) {
                report(base.start, if (call) "不能调用 $value 类型的值" else "不能对 $value 类型的值取字段或下标")
            }
        }
        facts.index.visit { node ->
            when (node) {
                is Member -> if (node !in guarded) receiver(node.base, false)
                is Index -> receiver(node.base, false)
                is Call -> receiver(node.callee, true)
                is Binary -> {
                    val left = type(node.left)
                    val right = type(node.right)
                    if (left !in primitive || right !in primitive) return@visit
                    val bad = when (node.op) {
                        in arithmetic, ".." -> left !in setOf("number", "string") || right !in setOf("number", "string")
                        in order -> left != right || left != "number" && left != "string"
                        else -> false
                    }
                    if (bad) report(node.left.stop, "运算符 ${node.op} 不支持 $left 和 $right")
                }
                else -> Unit
            }
        }
    }
}
