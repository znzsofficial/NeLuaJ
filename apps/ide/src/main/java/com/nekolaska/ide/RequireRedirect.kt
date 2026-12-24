package com.nekolaska.ide

import com.nekolaska.editor.LuaAnalysisSession
import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaChunk
import com.nekolaska.editor.LuaDefinitions
import com.nekolaska.io.EditorDocumentTree
import java.io.File

/** Redirect literal imports between two existing project modules. Neither path
 * is inferred from the caller. Ambiguous or caller-relative bindings stay put. */
internal class RequireRedirect(private val from: String, private val to: String) : ProjectTextSearch.Scope {
    private val source = path(from)
    private val destination = path(to)

    init {
        require(source != destination) { "请选择不同的模块" }
    }

    fun request() = ProjectReplacement(from, to, exact = true, word = false, restrict = this)

    private fun path(name: String): String {
        require(name.length in 1..240 && module.matches(name) && !name.endsWith(".lua")) {
            "请输入模块名，例如 app.tasks，不带 .lua 后缀"
        }
        return name.replace('.', '/') + ".lua"
    }

    override fun validate(root: File) {
        require(root.resolve(source) != root.resolve(destination)) { "请选择不同的模块" }
        for (path in listOf(source, destination)) {
            require(EditorDocumentTree.allowedPath(path) && LuaDefinitions.inProject(root.path, root.resolve(path).path)) {
                "工程中找不到可用模块 $path"
            }
        }
    }

    override fun accepts(file: File) = file.extension == "lua"

    override fun locations(root: File, file: File, text: String): Set<Int> {
        if ("require" !in text || from !in text) return emptySet()
        val session = LuaAnalysisSession.read(text) ?: return emptySet()
        val syntax = session.syntax ?: return emptySet()
        val names = syntax.names ?: return emptySet()
        val tokens = session.tokens
        if (tokens.any { it.text == "_ENV" || it.text == "_G" }) return emptySet()
        if (LuaDefinitions.moduleFile(root, file, from) != root.resolve(source) ||
            LuaDefinitions.moduleFile(root, file, to) != root.resolve(destination)) return emptySet()
        val chunk = LuaChunk(tokens)
        val starts = mutableSetOf<Int>()
        syntax.index.visit { node ->
            if (node !is LuaAst.Call || node.callee !is LuaAst.Name || names[node.callee.start] != -1)
                return@visit
            val arg = node.arguments.singleOrNull() as? LuaAst.Literal ?: return@visit
            if (LuaDefinitions.moduleAt(tokens, node.callee.start, chunk, allowSuffix = true) != from)
                return@visit
            val literal = tokens[arg.start]
            val quote = text[literal.start]
            if ((quote == '\'' || quote == '"') && literal.end - literal.start == from.length + 2 &&
                text.regionMatches(literal.start + 1, from, 0, from.length) && text[literal.end - 1] == quote)
                starts.add(literal.start + 1)
        }
        return starts
    }

    private companion object {
        val module = Regex("[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*")
    }
}
