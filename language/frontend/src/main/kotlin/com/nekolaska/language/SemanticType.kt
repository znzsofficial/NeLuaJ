package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser

/** Immutable contracts. Named leaves are resolved in the declaring unit, never expanded recursively.
 * A Tuple is an exact return contract, not a Lua table or an open result sequence. */
sealed class SemanticType {
    object Unknown : SemanticType()
    object Nil : SemanticType()
    @ConsistentCopyVisibility data class Named internal constructor(val name: String) : SemanticType()
    @ConsistentCopyVisibility data class Nullable internal constructor(val value: SemanticType) : SemanticType()
    @ConsistentCopyVisibility data class ListType internal constructor(val element: SemanticType) : SemanticType()
    @ConsistentCopyVisibility data class MapType internal constructor(val key: SemanticType, val element: SemanticType) : SemanticType()
    @ConsistentCopyVisibility data class Tuple internal constructor(val slots: List<SemanticType>) : SemanticType()
    @ConsistentCopyVisibility
    data class Callback internal constructor(val parameters: List<SemanticType>, val returns: List<SemanticType>) : SemanticType() {
        val arity: IntRange get() = (parameters.indexOfLast { it !== Nil && it !is Nullable } + 1)..parameters.size

        internal fun rejectsSignature(actual: Callback): Boolean =
            arity.first < actual.arity.first || parameters.size > actual.parameters.size ||
                returns.size != actual.returns.size ||
                parameters.indices.any { actual.parameters[it].rejects(parameters[it]) } ||
                returns.indices.any { returns[it].rejects(actual.returns[it]) }
    }

    val canonical: String? get() = when (this) {
        Unknown -> null
        Nil -> "nil"
        is Named -> name
        else -> buildString { render(this) }
    }

    private fun render(out: StringBuilder) {
        fun tuple(items: List<SemanticType>) {
            out.append('(')
            for ((index, item) in items.withIndex()) {
                if (index != 0) out.append(',')
                item.render(out)
            }
            out.append(')')
        }
        when (this) {
            Unknown -> error("Unknown is not an annotation")
            Nil -> out.append("nil")
            is Named -> out.append(name)
            is Nullable -> { value.render(out); out.append('?') }
            is ListType -> { element.render(out); out.append("[]") }
            is MapType -> {
                out.append("Map<")
                key.render(out)
                out.append(',')
                element.render(out)
                out.append('>')
            }
            is Callback -> { tuple(parameters); out.append("->"); tuple(returns) }
            is Tuple -> tuple(slots)
        }
    }

    internal fun optional() = if (this is Nullable || this === Nil || this === Unknown) this else Nullable(this)
    internal fun narrowed(nonNil: Boolean) = if (nonNil && this is Nullable) value else this
    private val container get() = this is ListType || this is MapType
    private val builtin get() = this === Nil || this is Named && LuaPrimitives.isBuiltin(name)

    internal fun rejects(actual: SemanticType): Boolean {
        if (this === Unknown || actual === Unknown) return false
        if (actual === Nil) return this !== Nil && this !is Nullable
        if (actual is Nullable && this !is Nullable) return true
        val a = narrowed(true)
        val b = actual.narrowed(true)
        if (a == b) return false
        // Mutable containers are invariant. Plain table literals need a separate field check.
        return when {
            a is Callback && b is Callback -> a.rejectsSignature(b)
            a is Callback -> b.container || b.builtin && b.canonical != "function"
            b is Callback -> a.container || a.builtin && a.canonical != "function"
            a.container -> b.container || b.builtin && b.canonical != "table"
            b.container -> a.builtin && a.canonical != "table"
            a is Tuple || b is Tuple -> false // slot adjustment belongs to the caller
            else -> LuaPrimitives.incompatibleAtoms(requireNotNull(a.canonical), requireNotNull(b.canonical))
        }
    }

    companion object {
        /** Adapter for LuaDoc, inferred names and existing string boundaries. Source annotations
         * are constructed directly by LuaAstParser using the original token stream. */
        fun of(raw: String?): SemanticType {
            if (raw.isNullOrEmpty()) return Unknown
            if (raw.startsWith('(') || raw.startsWith("Map<") || '[' in raw) {
                return LuaAstParser.contract(raw) ?: Unknown
            }
            val name = raw.removeSuffix("?")
            if (name == "nil") return Nil
            val base = Named(LuaPrimitives.canonical(name))
            return if (raw.endsWith('?')) Nullable(base) else base
        }
    }
}
