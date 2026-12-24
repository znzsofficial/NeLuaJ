package com.nekolaska.language

/** Compact spelling adapter for remaining string consumers. */
internal data class LuaSignature(val parameters: List<String>, val returns: List<String>) {
    val arity: IntRange get() = (parameters.indexOfLast { it != "nil" && !it.endsWith('?') } + 1)..parameters.size

    companion object {
        fun of(type: String?): LuaSignature? {
            if (type == null || !type.startsWith('(')) return null
            val fn = SemanticType.of(type).narrowed(true) as? SemanticType.Callback ?: return null
            return LuaSignature(names(fn.parameters), names(fn.returns))
        }

        fun tuple(type: String?): List<String>? {
            if (type == null || !type.startsWith('(')) return null
            return (SemanticType.of(type) as? SemanticType.Tuple)?.let { names(it.slots) }
        }

        private fun names(types: List<SemanticType>) = types.map { requireNotNull(it.canonical) }
    }
}
