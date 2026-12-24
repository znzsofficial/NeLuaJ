package com.nekolaska.editor

import com.nekolaska.language.ModernLua
import com.nekolaska.layout.LayoutClass

/** A layout module may have only imports before its returned table. The strict modern
 * parser has already checked aliases and import order. Never load a class to infer a widget. */
internal object LayoutImports {
    fun resolve(ast: ModernLua.Parsed, catalog: JavaCatalog? = null): Map<String, LayoutClass> {
        val statements = ast.tree.statements
        if (statements.lastOrNull() !is LuaAst.Return) return emptyMap()
        val result = linkedMapOf<String, LayoutClass>()
        val bindings = mutableSetOf<String>()
        for (i in 0 until statements.lastIndex) {
            val node = statements[i] as? LuaAst.Import ?: return emptyMap()
            val path = node.paths.singleOrNull() ?: return emptyMap()
            val name = ast.tokens[path.start].literal as? String ?: return emptyMap()
            val id = node.alias?.let { ast.tokens[it.start].text } ?: name.substringAfterLast('.')
            // An unknown import can still shadow a known widget under the same short name.
            if (!bindings.add(id)) return emptyMap()
            (LayoutClass.resolve(name) ?: catalog?.widget(name))?.let { result[id] = it }
        }
        return result
    }
}
