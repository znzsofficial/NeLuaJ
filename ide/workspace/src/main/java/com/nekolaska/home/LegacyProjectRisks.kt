package com.nekolaska.home

import com.nekolaska.config.ProjectConfig
import com.nekolaska.data.InitConfigContract
import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstIndex
import com.nekolaska.language.ApplicationNames
import com.nekolaska.language.LuaToken
import com.nekolaska.layout.RuntimeProfile

/** Advisory evidence only. Never grant permissions, load Java classes or rewrite application code. */
internal class LegacyProjectRisks {
    private val host = linkedMapOf<String, String>()
    private val actions = linkedMapOf<String, String>()
    private val classes = sortedMapOf<String, String>()
    private val uncertain = sortedMapOf<String, String>()

    /** When old syntax prevents binding, report only literal import candidates, never a resolved dependency. */
    fun unparsedImports(file: String, tokens: List<LuaToken>) {
        for ((i, token) in tokens.withIndex()) {
            if (uncertain.size >= 16) break
            if (token.text != "import" || tokens.getOrNull(i - 1)?.line == token.line) continue
            val arg = tokens.getOrNull(i + 1) ?: continue
            val name = arg.literal as? String ?: continue
            if (arg.line == token.line && name.length in 3..180 && className.matches(name) &&
                RuntimeProfile.values().none { it.allowsClass(name) })
                uncertain.putIfAbsent(name, "$file:${arg.line}")
        }
    }
    private val permissions = mutableListOf<String>()
    private var entry: String? = "main.lua 未能完整解析，请先修复语法，再核对页面入口。"
    private var nativePage: String? = null
    private var javaBridge: String? = null

    fun configuration(text: String, tokens: List<LuaToken>) {
        val declarations = tokens.filter { it.text == "user_permission" || it.literal == "user_permission" }
        val declaration = declarations.firstOrNull() ?: return
        val site = "init.lua:${declaration.line}"
        val names = try { InitConfigContract.read(text, "").values.userPermission }
        catch (_: IllegalArgumentException) { null }
        if (names == null || declarations.size != 1 ||
            names.any { InitConfigContract.normalizePermission(it) == null }) {
            permissions.add("$site：权限声明不明确，请手动核对 user_permission。")
            return
        }
        val (optional, other) = names.filterNot { it == "INTERNET" }.partition {
            "android.permission.$it" in ProjectConfig.OPTIONAL_PERMISSIONS
        }
        if (optional.isNotEmpty()) permissions.add("$site\n按需在 permissions 声明并申请以下权限\n" +
            optional.joinToString { "android.permission.$it" })
        if (other.isNotEmpty()) permissions.add("$site\n以下权限不在可选权限清单内，请核对替代方案\n" +
            other.joinToString(limit = 4) { it.take(72) })
    }

    fun source(file: String, tokens: List<LuaToken>, tree: LuaAst.Block) {
        val index = LuaAstIndex(tree)
        val ids = IntArray(tokens.size) { -2 }
        val changed = hashSetOf<Int>()
        LuaAstBindings.visit(tokens, tree) { at, id, _ ->
            ids[at] = id
            val name = tokens[at].text
            if (index.role(at) != "R") changed.add(id)
            if (id == -1 && index.role(at) != "W") {
                if (name in ApplicationNames.nativePage && nativePage == null)
                    nativePage = "$file:${tokens[at].line}\n$name"
                if (javaBridge == null && name in javaNames)
                    javaBridge = "$name（$file:${tokens[at].line}）"
                if (name == "xTask") actions.putIfAbsent("xTask",
                    "xTask（$file:${tokens[at].line}）\n全局 xTask 在后台计算，请用 return 返回结果，在回调中更新页面。Task.compat(\"page\") 仍不切换到 IO 线程。")
                val hint = when (name) {
                    "activity", "newActivity", "loadlayout", "loadlayout2", "loadbitmap" -> "布局与页面"
                    "task", "xTask", "thread", "timer", "Http" -> "异步与网络"
                    "luajava", "import", "loadDex", "loadLib" -> "Java 互操作"
                    "service", "this", "LuaService" -> "宿主上下文"
                    else -> return@visit
                }
                host.putIfAbsent(hint, "$name（$file:${tokens[at].line}）")
            }
        }
        if (file == "main.lua") entry = entryAdvice(tokens, tree, ids, changed)
        fun binder(expr: LuaAst.Expr?): Boolean = expr is LuaAst.Member && expr.base is LuaAst.Name &&
            ids[expr.start] == -1 && tokens[expr.start].text == "luajava" && tokens[expr.key.start].text == "bindClass"
        fun dependency(expr: LuaAst.Expr) {
            if (expr !is LuaAst.Literal) return
            val name = tokens[expr.start].literal as? String ?: return
            if (name.length !in 3..180 || !className.matches(name) ||
                name.startsWith("android.") || name.startsWith("java.") || name.startsWith("javax.")) return
            if (classes.size < 32) classes.putIfAbsent(name, "$file:${tokens[expr.start].line}")
        }
        index.visit { node ->
            if (node is LuaAst.Import) {
                if (javaBridge == null) javaBridge = "import（$file:${tokens[node.start].line}）"
                node.paths.forEach(::dependency)
            }
            if (node is LuaAst.Member && node.base is LuaAst.Name && ids[node.start] == -1) {
                val member = tokens[node.start].text + "." + tokens[node.key.start].text
                val advice = when (member) {
                    "saf.pickDocument" -> "请核对 file.pick 和 file.read，后者仅读取本页选取的 UTF-8 文本（上限 256 KiB）"
                    "saf.createDocument" -> "UTF-8 文本导出可用 await file.save(name, text)，二进制文件需单独迁移"
                    "activity.getContentResolver" -> "请检查文档授权和流的关闭，避免在页面任务中阻塞读写"
                    "res.raw" -> "请将所需文本放入 assets/ 并通过 asset.read 读取"
                    else -> null
                }
                if (advice != null) actions.putIfAbsent(member, "$member（$file:${tokens[node.start].line}）\n$advice")
            }
            if (node !is LuaAst.Call) return@visit
            val call = node.callee
            val id = ids[call.start]
            val alias = if (call is LuaAst.Name && id >= 0 && id !in changed) index.local(id) else null
            if (binder(call) || call is LuaAst.Name && id == -1 && tokens[call.start].text == "import" ||
                alias != null && alias.names.size == 1 && alias.destructure.isEmpty() && binder(alias.values.singleOrNull()))
                node.arguments.singleOrNull()?.let(::dependency)
        }
    }

    // Only the first result reaches require. Never infer a function from an arbitrary call.
    private fun entryAdvice(tokens: List<LuaToken>, tree: LuaAst.Block, ids: IntArray, changed: Set<Int>): String? {
        val exit = tree.statements.firstOrNull { it is LuaAst.Return } as? LuaAst.Return
        val line = (exit ?: tree.statements.firstOrNull())?.let { tokens[it.start].line }
        val site = if (line == null) "main.lua" else "main.lua:$line"
        var value = exit?.values?.firstOrNull()
            ?: return "$site：未见直接返回的入口函数。默认协程页面请将初始化放入 return function() … end，并核对各分支。"
        while (value is LuaAst.Group) value = value.value
        if (value is LuaAst.FunctionExpr) return null
        if (value is LuaAst.Name) {
            val id = ids[value.start]
            if (id >= 0 && id !in changed) {
                val function = tree.statements.any { statement ->
                    when (statement) {
                        is LuaAst.FunctionDecl -> statement.local && statement.target.start == id
                        is LuaAst.Local -> statement.names.singleOrNull()?.start == id &&
                            statement.destructure.isEmpty() && statement.values.singleOrNull() is LuaAst.FunctionExpr
                        else -> false
                    }
                }
                if (function) return null
            }
        }
        return when {
            value is LuaAst.Table -> "$site：首项返回了表。布局表可移到布局模块，在页面入口函数内调用 ui.inflate 或 ui.render。"
            value is LuaAst.Literal && tokens[value.start].text != "..." ->
                "$site：首项返回了常量，默认协程页面需要返回入口函数。"
            else -> "$site：请核对首个返回值是否为函数，静态检查无法确定其类型。"
        }
    }

    fun warnings(modules: Set<String>) = buildList {
        entry?.let { add(it) }
        nativePage?.let {
            add("$it 只在原生同步页面提供。默认协程页面请改用 ui.inflate 等接口。可信工程保留原生顶层写法时，" +
                "需在 nelua.json 同时启用 trustedJava 与 experimentalSyncUi。")
        }
        javaBridge?.let {
            add("$it\n请核对 Java 调用和类名。仅可信工程可启用 trustedJava，该选项不会恢复旧 luajava 或引入依赖。")
        }
        for ((group, site) in host) add("旧宿主的$group\n$site")
        addAll(actions.values)
        val local = classes.filterKeys { it in modules }
        if (local.isNotEmpty()) add("工程内模块请改用 require：" +
            local.entries.joinToString(limit = 4) { "${it.key}（${it.value}）" })
        val groups = classes.entries.filterNot { it.key in modules }.groupBy { item ->
            RuntimeProfile.values().firstOrNull { it.allowsClass(item.key) }
        }
        for ((profile, items) in groups) {
            val advice = if (profile == null) "现有 Runtime 未提供，需替换或迁移"
                else "可先核对 ${profile.id} 档位及实际类名"
            add("外部 Java 依赖\n$advice\n" + items.joinToString(limit = 4) { "${it.key}（${it.value}）" })
        }
        if (uncertain.isNotEmpty()) add("旧语法未完整解析，以下 import 可能依赖额外的类或旧宿主，请人工核对：" +
            uncertain.entries.joinToString(limit = 4) { "${it.key}（${it.value}）" })
        for ((name, replacement) in mapOf("com.androlua.LuaDrawable" to "ui.drawable(function(canvas, width, height) ... end)",
            "github.daisukiKaffuChino.utils.LuaThemeUtil" to "ui.themeColor(\"primaryContainer\")")) {
            val site = classes[name] ?: uncertain[name] ?: continue
            add("$site：原生页面可移除 $name 的导入，改用 $replacement")
        }
        addAll(permissions)
    }

    private companion object {
        val javaNames = setOf("java", "luajava", "import")
        val className = Regex("""[A-Za-z_][A-Za-z_0-9$]*(?:\.[A-Za-z_][A-Za-z_0-9$]*)+(?:\.\*)?""")
    }
}
