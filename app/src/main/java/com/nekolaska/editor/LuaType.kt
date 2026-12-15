package com.nekolaska.editor

import com.nekolaska.editor.LuaAst.*

/** A finite set of proven alternatives. Unknown input never becomes a member
 * of the set. Only primitive values can be joined without retaining identity. */
internal class LuaType private constructor(private val alternatives: Set<String>) {
    val label get() = alternatives.joinToString(" | ")
    val scalar get() = alternatives.all { it in primitives }
    val nullable get() = "nil" in alternatives
    fun only(type: String) = alternatives.size == 1 && type in alternatives

    fun join(other: LuaType): LuaType? = when {
        alternatives == other.alternatives -> this
        scalar && other.scalar -> LuaType(alternatives + other.alternatives)
        else -> null
    }

    companion object {
        private val primitives = setOf("number", "boolean", "string", "nil")
        private val compare = setOf("==", "~=", "!=", "<", ">", "<=", ">=")
        private val arithmetic = setOf("+", "-", "*", "/", "//", "%", "^", "&", "|", "~", "<<", ">>")
        fun of(name: String) = LuaType(setOf(name))

        // Walk the expression itself, since the left operand often starts at
        // exactly the same token as the entire binary expression.
        fun infer(node: Expr, budget: Int, leaf: (Expr) -> LuaType?): LuaType? {
            if (budget <= 0) return null
            fun child(expr: Expr) = infer(expr, budget - 1, leaf)
            return when (node) {
                is Group -> child(node.value)?.takeIf { it.scalar }
                is Unary -> when (node.op) {
                    "not", "!" -> of("boolean")
                    "-", "~" -> child(node.operand)?.takeIf { it.only("number") }
                    "#" -> of("number").takeIf { child(node.operand)?.only("string") == true }
                    else -> null
                }
                is Binary -> {
                    if (node.op in compare) return of("boolean")
                    val a = child(node.left) ?: return null
                    val b = child(node.right) ?: return null
                    when (node.op) {
                        in arithmetic -> of("number").takeIf { a.only("number") && b.only("number") }
                        ".." -> of("string").takeIf { (a.only("number") || a.only("string")) &&
                            (b.only("number") || b.only("string")) }
                        "or", "||", "and", "&&" -> {
                            if (!a.scalar || !b.scalar) return null
                            val or = node.op == "or" || node.op == "||"
                            when {
                                a.only("nil") -> if (or) b else a
                                a.only("number") || a.only("string") -> if (or) a else b
                                else -> a.join(b)
                            }
                        }
                        else -> null
                    }
                }
                is Conditional -> {
                    val a = child(node.yes.singleOrNull() ?: return null) ?: return null
                    val b = child(node.no.singleOrNull() ?: return null) ?: return null
                    a.join(b)?.takeIf { it.scalar }
                }
                else -> leaf(node)
            }
        }
    }
}
