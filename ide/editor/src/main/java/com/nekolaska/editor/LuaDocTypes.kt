package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.LuaTypeHints
import com.nekolaska.language.ModernLua

internal class LuaDocTypes(source: String, tokens: List<Token>, annotations: List<ModernLua.Annotation> = emptyList(),
                           shapes: Map<String, Map<String, String>> = emptyMap(),
                           patternTypes: Map<Int, String> = emptyMap()) {
    private val patterns = if (patternTypes.isEmpty()) emptyMap() else tokens.indices.mapNotNull { i ->
        patternTypes[tokens[i].start]?.let { i to it }
    }.toMap()
    fun isPattern(id: Int) = id in patterns
    private val hints = LuaTypeHints(source, tokens, annotations, shapes)
    fun typeOf(id: Int) = patterns[id] ?: hints.typeOf(id)
    fun returnType(id: Int) = hints.returnType(id)
    fun fields(type: String) = hints.fields(type.removeSuffix("?"))

    // Match a call against its lexical function, not another declaration of
    // the same spelling. Never transport a hint across an arbitrary expression.
    fun hint(id: Int, scopes: LuaScopes): String? {
        if (!scopes.stable(id)) return null
        typeOf(id)?.let { return it }
        if (!hints.hasReturns) return null
        val local = scopes.syntax.local(id) ?: return null
        if (local.names.size != 1) return null
        val call = local.values.singleOrNull() as? LuaAst.Call ?: return null
        val target = call.callee as? LuaAst.Name ?: return null
        val owner = scopes.binding(target.start) ?: return null
        val fn = scopes.flow.function(owner) ?: return null
        if (fn.end >= id) return null
        return returnType(owner)
    }
}
