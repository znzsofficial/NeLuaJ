package com.nekolaska.editor

import com.nekolaska.language.ApplicationNames
import com.nekolaska.language.ModernLua
import java.io.File

/** Worker only. Importing binds every free read of the name in this module. */
internal class JavaImportPlan private constructor(
    val name: String,
    val candidates: List<String>,
    val detail: String,
    val offset: Int,
    private val text: String,
    private val valid: (Map<File, String>) -> Boolean
) {
    fun insertion(selected: String, drafts: Map<File, String>): String? {
        if (selected !in candidates || !valid(drafts)) return null
        val newline = if (text.indexOf('\n').let { it > 0 && text[it - 1] == '\r' }) "\r\n" else "\n"
        val added = "import \"$selected\"$newline"
        if (text.length + added.length > LuaBufferTokens.MAX_UNITS) return null
        val projected = text.replaceRange(offset, offset, added)
        // Reuse the language's own header, reserved-name and declaration checks.
        return added.takeIf { ModernLua.analyze(projected).parsed != null }
    }

    companion object {
        fun find(api: AndroidApiIndex, root: String, path: String, text: String, start: Int, end: Int,
                 drafts: Map<File, String>, selected: AndroidApiIndex.Entry? = null): JavaImportPlan {
            require(text.length <= LuaBufferTokens.MAX_UNITS) { "当前文件过大，无法安全分析导入" }
            val parsed = requireNotNull(ModernLua.analyze(text).parsed) { "请先补全当前文件的语法" }
            val tokens = parsed.tokens
            val word = tokens.indexOfFirst { it.kind == "name" && start in it.start..it.end &&
                (start == end || start == it.start && end == it.end) }
            require(selected != null || word >= 0) { "请将光标放在完整的 Java 类名上" }
            val name = selected?.name?.substringAfterLast('.') ?: tokens[word].text
            require(name !in ApplicationNames.globals && name !in ApplicationNames.pageHooks &&
                name !in parsed.shapeNames) { "$name 是已有名称，需手动指定导入别名" }
            val index = LuaAstIndex(parsed.tree)
            var free = false
            var reads = 0
            LuaAstBindings.visit(tokens, parsed.tree) { use, owner, _ ->
                if (selected != null && owner >= 0 && tokens[use].text == name)
                    throw IllegalArgumentException("$name 已有绑定，需手动指定导入别名")
                if (tokens[use].text == name && owner == -1) {
                    require(index.role(use) == "R") { "$name 已有全局写入，需手动指定导入别名" }
                    reads++
                    if (use == word) free = true
                }
            }
            require(selected != null || free) { "$name 已有绑定或不是可导入的独立类名" }
            val imports = parsed.tree.statements.filterIsInstance<LuaAst.Import>()
            val imported = imports.flatMap { node ->
                node.paths.map { path ->
                    val value = tokens[path.start].literal as String
                    require(node.alias != null || value.substringAfterLast('.') != name) {
                        "$name 已有同名导入，请使用现有名称或指定别名"
                    }
                    value
                }
            }.toSet()
            val project = ProjectJavaHints.read(root, path, text, drafts)
            val check = requireNotNull(project.validate) { "无法确认当前工程或配置文件" }
            require(project.config != null) { "请先检查 nelua.json 工程配置" }
            val local = ProjectJavaHints.imports(root, path)
            val resources = if (name == "R") local.resources(project.config, drafts) else null
            val names = (api.classes(name, project.profile).map { it.name }.filter(project.profile::allowsClass) +
                local.names + listOfNotNull(resources?.name)).filter { it.substringAfterLast('.') == name }.distinct().sorted()
            require(names.isNotEmpty()) { "当前底包、工程源码和本地依赖中没有找到 $name" }
            val candidates = names.filter { it !in imported && (selected == null || it == selected.name) }
            if (selected != null) require(selected.name in names) { "所选类已不可用，请重新检查工程依赖" }
            require(candidates.isNotEmpty()) { "$name 对应的类已导入，请使用现有别名" }
            // Keep leading comments and existing indentation. Insert before the first
            // token, never between a multiline comment's opening and closing lines.
            var offset = tokens.firstOrNull()?.start ?: if (text.startsWith('\uFEFF')) 1 else 0
            while (offset > 0 && text[offset - 1] in " \t") offset--
            return JavaImportPlan(name, candidates, "${project.detail}，共 $reads 处引用", offset, text) {
                check(it) && local.validate() && resources?.validate(it) != false &&
                    (selected == null || api.validate(selected, it))
            }
        }
    }
}
