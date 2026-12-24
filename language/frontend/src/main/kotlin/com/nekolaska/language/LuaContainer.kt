package com.nekolaska.language

/** Shared table view for indexing, iteration and cross-module constructor checks. */
internal class LuaContainer private constructor(val key: SemanticType, val element: SemanticType) {
    val lookup get() = element.optional()

    companion object {
        private val integer = SemanticType.Named("integer")
        fun of(type: SemanticType?): LuaContainer? = when (val base = type?.narrowed(true)) {
            is SemanticType.ListType -> LuaContainer(integer, base.element)
            is SemanticType.MapType -> LuaContainer(base.key, base.element)
            else -> null
        }

        // A named shape belongs to its defining file. Never compare it by name across modules.
        fun portable(type: SemanticType): Boolean = when (type) {
            is SemanticType.Nullable -> portable(type.value)
            is SemanticType.ListType -> portable(type.element)
            is SemanticType.MapType -> portable(type.key) && portable(type.element)
            is SemanticType.Named -> LuaPrimitives.isBuiltin(type.name)
            else -> type === SemanticType.Nil
        }
    }
}
