package com.nekolaska.ide

import com.nekolaska.editor.LuaAnalysisSession
import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.editor.LuaChunk
import com.nekolaska.editor.LuaDefinitions
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.language.ApplicationModules
import java.io.File

/** The export key is distinct from the local function backing it. Prove the
 * identity of every importer before publishing any positions to the editor. */
internal class ExportRename(private val module: String, private val from: String, private val to: String) :
    ProjectTextSearch.Scope {
    private val relative = module.replace('.', '/') + ".lua"
    override val atomic = true

    init {
        require(ApplicationModules.name(relative) == module && EditorDocumentTree.allowedPath(relative)) {
            "请输入工程模块名，例如 app.tasks"
        }
        require(from != to && listOf(from, to).all {
            identifier.matches(it) && !LuaAstParser.reserved(it) && it !in reserved
        }) { "请输入两个不同的有效成员名" }
    }

    fun request() = ProjectReplacement(from, to, exact = true, word = false, restrict = this)

    override fun validate(root: File) {
        require(LuaDefinitions.inProject(root.path, root.resolve(relative).path)) { "找不到工程模块 $relative" }
        require(!root.resolve(relative.removeSuffix(".lua") + "/init.lua").exists()) { "模块 $module 存在同名入口" }
    }

    override fun accepts(file: File) = file.extension == "lua"

    override fun checkHits(root: File, hits: List<ProjectTextSearch.Hit>) {
        require(hits.any { it.location.path == root.resolve(relative).path }) { "未找到可修改的导出定义" }
    }

    override fun locations(root: File, file: File, text: String): Set<Int> {
        val source = root.resolve(relative)
        val provider = source == file
        fun reject(reason: String): Nothing =
            throw ProjectTextSearch.Unsafe("${file.relativeTo(root).invariantSeparatorsPath}：$reason")
        if (!provider && hazards.none { it in text } && "require" !in text) return emptySet()
        val session = LuaAnalysisSession.read(text) ?: reject("文件超出分析范围")
        val syntax = session.syntax ?: reject("无法完整解析模块引用")
        val names = syntax.names ?: reject("无法确认作用域")
        val tokens = session.tokens
        // The binder deliberately omits unresolved lookups through _ENV.
        if (tokens.any { it.text == "_ENV" }) reject("自定义 _ENV 可能绕过模块分析")
        val chunk = LuaChunk(tokens)
        val offsets = mutableSetOf<Int>()
        val bindings = mutableSetOf<Int>()
        val locals = mutableMapOf<Int, Int>()
        val writes = mutableSetOf<Int>()
        syntax.index.visit { node ->
            when (node) {
                is LuaAst.Local -> {
                    val call = node.values.singleOrNull() as? LuaAst.Call
                    if (call?.callee is LuaAst.Name && node.names.size == 1 && node.destructure.isEmpty() &&
                        !call.prefixAwait) locals[call.start] = node.names.single().start
                }
                is LuaAst.Assign -> node.targets.forEach { writes.add(it.start) }
                is LuaAst.FunctionDecl -> writes.add(node.target.start)
                else -> Unit
            }
        }
        var returned = -1
        var owner = -1
        var exports: LuaChunk.Exports? = null
        if (provider) {
            exports = chunk.exports()?.takeIf { it.complete } ?: reject("只支持无歧义、静态导出的函数表")
            val key = exports[from]?.key ?: reject("找不到导出函数 $from")
            if (exports[to] != null) reject("$to 已存在")
            offsets.add(key)
            val result = (syntax.tree.statements.lastOrNull() as? LuaAst.Return)?.values?.singleOrNull()
            if (result is LuaAst.Name) {
                returned = result.start
                owner = names[returned]
                if (owner < 0) reject("无法确认导出表")
                bindings.add(owner)
            } else if (result !is LuaAst.Table) reject("无法确认返回的模块表")
        }
        names.visit { i, id, _ ->
            val name = tokens[i].text
            if (id == -1 && name in hazards) reject("动态加载或环境访问可能绕过模块分析")
            if (id != -1 || name != "require") return@visit
            val spec = LuaDefinitions.moduleAt(tokens, i, chunk, allowSuffix = true)
                ?: reject("存在动态 require 或加载器别名")
            val normalized = spec.replace('/', '.')
            if (normalized != module && normalized.removeSuffix(".init") != module &&
                source !in LuaDefinitions.moduleCandidates(root, file, spec)) return@visit
            if (normalized != module || provider || LuaDefinitions.moduleFile(root, file, spec) != source)
                reject("存在同名、相对或循环模块引用")
            bindings.add(locals[i] ?: reject("请先用单个 local 变量接收 require 的结果"))
        }
        names.visit { i, id, _ ->
            if (id !in bindings || i == id || i == returned) return@visit
            val key = tokens.getOrNull(i + 2)
            if (tokens.getOrNull(i + 1)?.text != "." || key == null || key.kind != "name")
                reject("模块表存在别名、动态访问或逃逸")
            if (i in writes && (id != owner || exports?.get(key.text)?.key != key.start))
                reject("模块成员存在额外写入")
            if (key.text == to) reject("已有对新成员名 $to 的访问")
            if (key.text == from) offsets.add(key.start)
        }
        return offsets
    }

    private companion object {
        val identifier = Regex("[A-Za-z_][A-Za-z_0-9]{0,127}")
        val reserved = setOf("global", "async", "await", "import", "type")
        val hazards = setOf("_ENV", "_G", "package", "load", "loadfile", "dofile", "loadstring")
    }
}
