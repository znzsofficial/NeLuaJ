package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.language.ApplicationNames
import com.nekolaska.language.ModernLua
import com.nekolaska.language.TaskApi
import com.nekolaska.layout.RuntimeProfile

/** Completion and project checks resolve the same literal request arguments. */
internal enum class ProjectArgument(val section: String) {
    PAGE("pages"), ENDPOINT("endpoints"), PERMISSION("permissions");

    fun keys(config: ProjectConfig): Set<String> = when (this) {
        PAGE -> config.pages.keys
        ENDPOINT -> config.endpoints.keys
        PERMISSION -> config.permissions
    }

    companion object {
        fun forCall(owner: String, method: String?) = when (owner) {
            "page" -> if (method == "open") PAGE else null
            "http" -> if (method == "get" || method == "cancel") ENDPOINT else null
            "permission" -> if (method == "request") PERMISSION else null
            else -> null
        }
    }
}

/** Cache only unshadowed uses. Recheck each snapshot's config. */
internal object RuntimeReferences {
    private val nativeCommands = setOf("loadlayout", "drawable", "themeColor")
    class Use(val name: String, val line: Int, val nativePage: Boolean = false,
              val argument: ProjectArgument? = null, val offset: Int? = null)

    private fun declarationAt(parsed: ModernLua.Parsed, offset: Int): Int? {
        for (stmt in parsed.tree.statements) {
            if (stmt !is LuaAst.FunctionDecl || stmt.local || stmt.target !is LuaAst.Name) continue
            val token = parsed.tokens[stmt.target.start]
            if (offset in token.start..token.end && token.text in ApplicationNames.syncHooks) return stmt.target.start
        }
        return null
    }

    fun syncHookAt(parsed: ModernLua.Parsed, offset: Int): ApplicationNames.SyncHook? {
        val index = declarationAt(parsed, offset) ?: return null
        var global = false
        LuaAstBindings.visit(parsed.tokens, parsed.tree) { i, binding, _ -> if (i == index) global = binding == -1 }
        return if (global) ApplicationNames.syncHooks[parsed.tokens[index].text] else null
    }

    /** Parse the unfinished declaration once, even when `function on` matches every hook. */
    fun hookCandidates(before: String, prefix: String): List<ApplicationNames.SyncHook> {
        val matches = ApplicationNames.syncHooks.values.filter { it.name.startsWith(prefix) }
        val probe = matches.firstOrNull() ?: return emptyList()
        val parsed = ModernLua.analyze(before + probe.signature + " end").parsed ?: return emptyList()
        val index = declarationAt(parsed, before.length) ?: return emptyList()
        var visible = false
        val locals = LuaAstBindings.visibleAt(parsed.tokens, parsed.tree, index, "on") { i, _, _ ->
            if (i == index) visible = true
        }
        return if (visible) matches.filterNot { it.name in locals } else emptyList()
    }

    fun collect(parsed: ModernLua.Parsed): List<Use> {
        val tokens = parsed.tokens
        val found = mutableListOf<Use>()
        fun literal(at: Int) {
            val token = tokens.getOrNull(at) ?: return
            val name = token.literal as? String ?: return
            if (found.size < 32 && name.length in 1..256) found.add(Use(name, token.line, offset = token.start))
        }
        for (statement in parsed.tree.statements) if (statement is LuaAst.Import)
            statement.paths.forEach { literal(it.start) }
        if (tokens.none { it.text == "nativeView" || it.text == "bind" || it.text == "ui" ||
                it.text == "Task" || it.text == "page" || it.text == "http" || it.text == "permission" ||
                it.text in ApplicationNames.nativePage || it.text in ApplicationNames.pageHooks }) return found
        val nativeUses = mutableSetOf<String>()
        val endpoints = HttpRequestOptions.endpoints(parsed)
        fun at(i: Int) = tokens.getOrNull(i)?.text
        LuaAstBindings.visit(tokens, parsed.tree) { i, binding, _ ->
            if (binding != -1 || found.size >= 32) return@visit
            val name = tokens[i].text
            val native = when {
                name in ApplicationNames.nativePage -> name
                name in ApplicationNames.pageHooks && at(i - 1) == "function" && at(i + 1) == "(" -> name
                name == "ui" && at(i + 1) == "." && at(i + 2) in nativeCommands -> "ui.${at(i + 2)}"
                name in TaskApi.namespaces && at(i + 1) == "." &&
                    TaskApi.named(at(i + 2) ?: "", name)?.nativeOnly == true -> "$name.${at(i + 2)}"
                else -> null
            }
            if (native != null && nativeUses.add(native)) found.add(Use(native, tokens[i].line, true, offset = tokens[i].start))
            val endpoint = endpoints[i]
            if (endpoint != null) {
                val token = tokens[endpoint]
                val key = token.literal as? String ?: return@visit
                if (key.length <= 128 && key.none { it.isISOControl() })
                    found.add(Use(key, token.line, argument = ProjectArgument.ENDPOINT, offset = token.start))
                return@visit
            }
            if (at(i + 1) != "." || at(i + 3) != "(") return@visit
            val argument = ProjectArgument.forCall(name, at(i + 2))
            if (argument != null) {
                if (at(i + 5) != ")" && !(argument == ProjectArgument.PAGE && at(i + 5) == ",")) return@visit
                val token = tokens[i + 4]
                val key = token.literal as? String ?: return@visit
                if (key.length <= 128 && key.none { it.isISOControl() })
                    found.add(Use(key, token.line, argument = argument, offset = token.start))
                return@visit
            }
            when {
                at(i) == "java" && at(i + 2) == "bind" && at(i + 5) == ")" -> literal(i + 4)
                at(i) == "ui" && at(i + 2) == "nativeView" && at(i + 5) == "," &&
                    at(i + 7) == "," && at(i + 9) == ")" -> literal(i + 8)
            }
        }
        return found
    }

    fun report(files: Map<String, List<Use>>, config: ProjectConfig?, advice: MutableList<String>,
               projectNames: Set<String>) {
        val profile = config?.runtime ?: RuntimeProfile.LITE
        for ((path, uses) in files) for (use in uses) {
            if (advice.size >= 32) return
            val argument = use.argument
            if (argument != null) {
                if (config != null && use.name !in argument.keys(config)) {
                    val label = if (use.name.contains("://")) "此处需要配置名称" else "未声明「${use.name}」"
                    advice.add("$path:${use.line}：nelua.json 的 ${argument.section}，$label")
                }
                continue
            }
            val reason = when {
                use.nativePage && config?.experimentalSyncUi != true ->
                    "原生页面需要 experimentalSyncUi 和 trustedJava，仅对可信工程开启"
                use.nativePage -> continue
                use.name !in projectNames && !profile.allowsClass(use.name) -> {
                    val alternative = RuntimeProfile.values().firstOrNull { it.allowsClass(use.name) }
                    if (alternative == null) "当前 Runtime 未提供该类所在的依赖"
                    else "工程设置中选择 ${alternative.id} Runtime"
                }
                config?.trustedJava != true -> "需要 trustedJava，仅对可信工程开启"
                else -> continue
            }
            advice.add("$path:${use.line}：${use.name}，$reason")
        }
    }
}
