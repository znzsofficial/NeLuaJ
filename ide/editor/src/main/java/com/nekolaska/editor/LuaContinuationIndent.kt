package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaAst.*

/** Hanging indents for complete expressions, independent of selection and
 * existing whitespace. A newline alone never joins two statements. */
internal object LuaContinuationIndent {
    fun compute(tokens: List<Token>, scopes: LuaScopes, index: LuaAstIndex): IntArray {
        val ends = IntArray(tokens.size)
        val headers = IntArray(tokens.size)
        val expressions = IntArray(tokens.size)
        fun mark(start: Int, stop: Int) {
            if (start in 1 until stop && tokens[start - 1].line < tokens[start].line)
                ends[start] = maxOf(ends[start], stop)
        }
        fun values(list: List<Expr>) {
            for (expr in list) mark(expr.start, expr.stop)
        }
        fun header(test: Expr) {
            headers[test.start] = test.stop
        }
        index.visit { node ->
            // The outer expression starts at the same token as its first
            // operand. Keep a continued method's arguments and closer with it.
            if (node is Expr) expressions[node.start] = maxOf(expressions[node.start], node.stop)
            when (node) {
                is Local -> values(node.values)
                is Assign -> values(node.values)
                is Return -> if (tokens[node.start].text == "return") values(node.values)
                is Field -> if (node.key != null) mark(node.value.start, node.stop)
                is Binary -> {
                    mark(node.left.stop, node.stop)
                    mark(node.right.start, node.stop)
                }
                is Unary -> mark(node.operand.start, node.stop)
                is Member -> mark(node.base.stop, expressions[node.start])
                is Index -> mark(node.base.stop, expressions[node.start])
                is Branch -> node.test?.let(::header)
                is Loop -> if (tokens[node.start].text != "repeat") node.inputs.forEach(::header)
                else -> Unit
            }
        }

        // Union overlapping intervals at the same scope depth so chains and
        // operator precedence do not produce a staircase. Nested calls can
        // still have their own continuations. No rescanning expression bodies.
        val covered = IntArray(tokens.size + 1)
        val delta = IntArray(tokens.size + 1)
        for (i in tokens.indices) {
            val depth = scopes.depthAt(i)
            // The scope reader already indents if/while/for headers once.
            if (headers[i] > i) covered[depth] = maxOf(covered[depth], headers[i])
            val start = maxOf(i, covered[depth])
            if (ends[i] > start) {
                delta[start]++
                delta[ends[i]]--
                covered[depth] = ends[i]
            }
            if (i > 0) delta[i] += delta[i - 1]
        }
        return delta
    }
}
