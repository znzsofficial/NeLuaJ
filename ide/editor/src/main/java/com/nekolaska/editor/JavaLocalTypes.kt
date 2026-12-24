package com.nekolaska.editor

import com.nekolaska.language.ModernLua
import com.nekolaska.language.SemanticModel

/** Resolve only the declaration selected by the original binder, never a same-named local. */
internal class JavaLocalTypes(text: String, private val syntax: ModernLua.Result,
                              catalog: JavaCatalog, syncUi: Lazy<Boolean>) {
    private val java by lazy(LazyThreadSafetyMode.NONE) {
        LuaAnalysisSession.read(EditorCompletion.javaProjection(text, syntax))?.let { session ->
            session.tokens to LuaJavaReceiver(session.tokens, LuaScopes(session.tokens), catalog, syncUi, syntax)
        }
    }

    fun type(symbol: SemanticModel.Symbol): String? {
        symbol.displayType?.let { return it }
        val parsed = syntax.parsed ?: return null
        val offset = symbol.declaration.first
        val id = parsed.tokens.binarySearchBy(offset) { it.start }
        if (id < 0) return null
        val value = parsed.index.local(id)?.values?.singleOrNull()
        if (value != null && value !is LuaAst.Call && value !is LuaAst.Member && value !is LuaAst.Index) return null
        val (tokens, receiver) = java ?: return null
        val mapped = tokens.binarySearchBy(offset) { it.start }
        return if (mapped >= 0) receiver.declarationType(mapped) else null
    }
}
