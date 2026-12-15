package com.nekolaska.language

import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstIndex
import com.nekolaska.editor.LuaAstParser

/** Shared APPLICATION naming, independent of the legacy IDE's relative module lookup. */
object ApplicationModules {
    const val MAX_MODULES = 128
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRIES = 4096
    private val path = Regex("""[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\.lua""")

    @JvmStatic fun name(relative: String?): String? {
        if (relative == null || relative.length > 240 || !path.matches(relative)) return null
        return relative.dropLast(4).replace('/', '.').removeSuffix(".init")
    }

    data class Import(val module: String?, val line: Int, val offset: Int)

    /** Use the original modern tree, including calls inside default expressions and arrows. */
    fun imports(parsed: ModernLua.Parsed): List<Import> = imports(parsed.tokens, parsed.tree)

    /** A null module is an unresolved dynamic call. */
    fun imports(text: String): List<Import>? {
        val tokens = LuaLexer.tokenize(text)
        val tree = LuaAstParser.parse(tokens) ?: return null
        return imports(tokens, tree)
    }

    private fun imports(tokens: List<LuaToken>, tree: LuaAst.Block): List<Import> {
        val global = BooleanArray(tokens.size)
        LuaAstBindings.visit(tokens, tree) { index, binding, _ -> global[index] = binding == -1 }
        val imports = mutableListOf<Import>()
        LuaAstIndex(tree).visit { node ->
            if (node !is LuaAst.Call) return@visit
            var name = node.callee
            while (name is LuaAst.Group) name = name.value
            if (name !is LuaAst.Name || !global[name.start] || tokens[name.start].text != "require") return@visit
            val arg = node.arguments.singleOrNull() as? LuaAst.Literal
            val module = arg?.let { tokens[it.start].literal as? String }
            imports.add(Import(module, tokens[name.start].line, tokens[name.start].start))
        }
        return imports.sortedBy { it.offset }
    }
}
