package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token
import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.rules.JavaIntegral

/** Rank, never discard, plausible overloads. Lua conversions and runtime
 * dispatch can still select another signature. Only finished slots count. */
internal class LuaSignatureHints(
    private val tokens: List<Token>, private val scopes: LuaScopes, private val receiver: LuaJavaReceiver,
    open: Int, last: Int, private val skip: Int
) {
    private val values = LuaLocalValues(tokens, scopes)

    // If the active argument is still empty the AST cannot supply a full
    // argument list. Preserve its position using only same-depth commas.
    private val slots = buildList {
        val args = scopes.syntax.call(open)?.arguments
        if (args != null) {
            for (arg in args.dropLast(1)) if (arg.stop <= last) add(arg)
        } else {
            var first = open + 1
            for (i in first..last) {
                if (tokens[i].text != "," || scopes.depthAt(i) != scopes.depthAt(open) + 1) continue
                add(Expr(first, i))
                first = i + 1
            }
        }
    }
    val active = slots.size + 1 - skip

    fun rank(entries: List<Member>): List<Member> {
        if (entries.size < 2 || slots.size <= skip) return entries
        val args = slots.drop(skip).take(8)
        val integers = args.map(::integer)
        val hints = args.mapIndexed { i, expr -> if (integers[i] == null) hint(expr.start, expr.stop) else null }
        if (hints.none { it != null } && integers.none { it != null }) return entries
        return entries.sortedByDescending { member ->
            val parameters = member.parameters.orEmpty()
            var score = 0
            for (i in hints.indices) {
                val expected = parameters.getOrNull(i) ?: continue
                val n = integers[i]
                if (n != null) {
                    // Rank only. Runtime-dependent conversions and unknown arguments
                    // cannot justify removing a signature or proving its return type.
                    val cost = JavaIntegral.target(expected)?.score(n) ?: continue
                    score += when (cost) {
                        JavaIntegral.REJECT -> -100
                        in 0..3 -> 5 - cost
                        else -> 1
                    }
                    continue
                }
                val type = hints[i] ?: continue
                if (type == expected) score += 5
                else if (type == "number" && expected in numbers) score++
                else if (type == "java.lang.String" && expected == "java.lang.CharSequence") score++
            }
            score
        }
    }

    // A minus is a separate token. Reject overflowing magnitudes even for Long.MIN_VALUE:
    // the lexer may already have converted the positive literal to a floating-point number.
    private fun integer(arg: Expr): Long? {
        val negative = arg.stop == arg.start + 2 && tokens[arg.start].text == "-"
        if (!negative && arg.stop != arg.start + 1) return null
        val token = tokens[arg.stop - 1]
        if (token.kind != "number" || token.text.length > 19 || token.text.any { it !in '0'..'9' }) return null
        val magnitude = token.text.toLongOrNull() ?: return null
        return if (negative) -magnitude else magnitude
    }

    private fun hint(start: Int, stop: Int): String? {
        if (start >= stop) return null
        return when (val type = values.fieldType(Expr(start, stop))) {
            "string" -> "java.lang.String"
            "number", "boolean" -> type
            null -> if (stop == start + 1 && tokens[start].kind == "name")
                receiver.resolve(start)?.takeUnless { it.static }?.name else null
            else -> null
        }
    }

    private companion object {
        val numbers = setOf("byte", "short", "int", "long", "float", "double")
    }
}
