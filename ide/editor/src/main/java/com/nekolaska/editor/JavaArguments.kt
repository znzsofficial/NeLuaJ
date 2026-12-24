package com.nekolaska.editor

import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.SemanticType
import com.nekolaska.language.LuaLexer
import com.nekolaska.rules.JavaArity
import com.nekolaska.rules.JavaIntegral

/** Only impossible conversions eliminate a candidate. Preference affects display order only. */
internal class JavaArguments(private val tokens: List<Token>, private val scopes: LuaScopes,
                             private val receiver: LuaJavaReceiver) {
    private val values = LuaLocalValues(tokens, scopes)
    private data class Evidence(val type: String?, val integer: Long? = null, val floating: Double? = null) {
        fun score(expected: String, direct: Boolean = false): Int {
            if (type == null) return 0
            // A single binding calls coerce directly (toJavaString / Lua truthiness).
            // Overload groups score before converting, even if only one arity fits.
            if (direct && type in scalars && expected in directScalarTargets) return 1
            if (expected.endsWith("[]")) return when {
                expected == "byte[]" && type == "java.lang.String" -> 4
                type in scalars -> -100
                else -> 0
            }
            val numeric = JavaIntegral.target(expected)
            if (numeric != null && (integer != null || floating != null)) {
                val cost = integer?.let(numeric::score) ?: numeric.scoreFloating(requireNotNull(floating))
                // A positive conversion cost (even truncation) is still viable. Keep
                // exact costs additive for mixed signatures instead of rounding per slot.
                return if (cost >= JavaIntegral.REJECT) -100 else 512 - cost
            }
            if (type == "nil") return if (numeric != null) -100 else 0
            if (type == expected) return 5
            if (numeric != null) return if (type == "number") 1 else if (type in scalars) -100 else 0
            if (expected == "boolean" || expected == "java.lang.Boolean")
                return if (type == "boolean") 4 else if (type in scalars) -100 else 0
            if (expected == "java.lang.String" && type in scalars) return -100
            if (expected == "java.lang.CharSequence" && type in scalars)
                return if (type == "java.lang.String") 1 else -100
            return 0
        }
    }

    private fun evidence(arg: Expr): Evidence {
        val first = tokens[arg.start]
        val last = tokens[arg.stop - 1]
        if (arg.stop == arg.start + 1 && first.text == "nil") return Evidence("nil")
        val negative = arg.stop == arg.start + 2 && first.text == "-"
        if ((negative || arg.stop == arg.start + 1) && last.kind == "number" && last.text.length <= 128) {
            val raw = last.text
            val hex = raw.startsWith("0x", true)
            val integer = if (hex) LuaLexer.hexInteger(raw) else raw.toLongOrNull()
            if (integer != null) return Evidence("number", if (negative) -integer else integer)
            // Lua hex fractions without an exponent have an implicit binary exponent of zero.
            val text = if (hex && !raw.contains('p', true)) raw + "p0" else raw
            text.toDoubleOrNull()?.let { return Evidence("number", floating = if (negative) -it else it) }
        }
        val simple = arg.stop == arg.start + 1 && first.kind == "name"
        val type = receiver.scalar(arg) ?: values.fieldType(arg)
        return Evidence(when (type) {
            "string", "java.lang.String" -> "java.lang.String"
            "integer", "float", "number", "int", "byte", "short", "long", "char", "double" -> "number"
            "boolean" -> type
            else -> if (simple) receiver.resolve(arg.start)?.takeUnless { it.static }?.name else null
        })
    }

    fun rank(entries: List<Member>, args: List<Expr>): List<Member> {
        val hints = args.take(8).map(::evidence)
        return entries.sortedByDescending { member ->
            hints.indices.sumOf { i ->
                val score = score(member, i, args.size, hints[i])
                if (score < 0) -JavaIntegral.REJECT else score
            }
        }
    }

    private fun score(member: Member, i: Int, count: Int, hint: Evidence, direct: Boolean = false): Int {
        val params = member.parameters ?: return 0
        if (!member.varargs || i < params.lastIndex) return params.getOrNull(i)?.let { hint.score(it, direct) } ?: 0
        val array = params.lastOrNull()?.takeIf { it.endsWith("[]") } ?: return 0
        val element = hint.score(array.dropLast(2), direct)
        // MemberSupport can consume one extra argument as a whole array. With an
        // unknown Lua tail, count is the minimum number of arguments supplied.
        return if (count == params.size) maxOf(element, hint.score(array)) else element
    }

    data class Match(val candidates: List<Member>, val count: Int, val rejectedAt: Int? = null) {
        val reason get() = if (rejectedAt == null) "参数数量不匹配" else "第 ${rejectedAt + 1} 个参数类型或数值范围不匹配"
    }

    fun match(entries: List<Member>, args: List<Expr>, expandTail: Boolean = true): Match {
        val tail = if (expandTail) args.lastOrNull()?.let(receiver::tailResults) else null
        val expandable = tail?.open == true
        val count = if (tail == null) args.size else args.lastIndex + tail.slots.size
        val direct = entries.size == 1
        var viable = entries.filter {
            val params = it.parameters ?: return@filter false
            if (expandable) it.varargs || params.size >= count
            else JavaArity.accepts(params.size, it.varargs, count)
        }
        if (viable.isEmpty()) return Match(viable, count)
        for (i in 0 until count) {
            val hint = if (tail == null || i < args.lastIndex) evidence(args[i]) else {
                val type = tail.slots[i - args.lastIndex]
                when (type) {
                    SemanticType.Nil -> Evidence("nil")
                    is SemanticType.Named -> when (type.name) {
                        "integer", "float", "number" -> Evidence("number")
                        "string" -> Evidence("java.lang.String")
                        "boolean" -> Evidence("boolean")
                        else -> Evidence(null)
                    }
                    // Keep the slot for arity; it does not prove a scalar conversion.
                    SemanticType.Unknown, is SemanticType.Nullable, is SemanticType.ListType,
                    is SemanticType.MapType, is SemanticType.Callback, is SemanticType.Tuple -> Evidence(null)
                }
            }
            viable = viable.filter { m -> score(m, i, count, hint, direct) >= 0 }
            if (viable.isEmpty()) return Match(viable, count, i)
        }
        return Match(viable, count)
    }

    private companion object {
        val directScalarTargets = setOf("java.lang.String", "boolean", "java.lang.Boolean")
        val scalars = setOf("number", "boolean", "java.lang.String")
    }
}
