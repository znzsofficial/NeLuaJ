package com.nekolaska.ide

import com.nekolaska.config.ProjectConfig
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.editor.LibraryLink
import com.nekolaska.editor.ProjectJavaHints
import com.nekolaska.editor.ProjectSettingsDraft
import com.nekolaska.editor.SettingsEdit
import com.nekolaska.layout.RuntimeProfile
import java.io.File

/** One checked inventory. A namespace match never proves class or method availability. */
internal class ProjectDependencies(usage: NeLuaProject.DependencyUsage) {
    private val original = usage.config
    private val config = ProjectConfig.parse(original)
    val current = config.runtime
    val javaSources = usage.javaFiles
    val librarySummary = when {
        usage.libraryProblem != null -> usage.libraryProblem
        usage.libraryPaths.isEmpty() -> ""
        !config.trustedJava -> "本地库 ${usage.libraryPaths.size} 个，尚未授权 Java"
        else -> "本地库 ${usage.libraryPaths.size} 个，${usage.libraryNames.size} 个类，" +
            "${usage.libraryAssets} 份资产，${usage.libraryTables} 份资源表" +
            if (usage.pins.isEmpty()) "" else "，Maven 已锁定 ${usage.pins.size} 个"
    }
    private val profiles = RuntimeProfile.values()
    private val versions = usage.versions

    data class Entry(val name: String, val path: String, val line: Int, val offset: Int?,
                     val kind: String, val problem: String? = null, val required: RuntimeProfile? = null,
                     val link: LibraryLink? = null) {
        fun issue(selected: RuntimeProfile): String? = when {
            link != null -> link.warning(selected)
            required != null && !selected.allowsClass(name) -> "需要 ${required.id} 或更高档位"
            else -> problem
        }
        val origin get() = when {
            link != null -> "引用者 ${link.owner}"
            line == 0 -> path
            else -> "$path:$line"
        }
    }

    val entries = buildList<Entry> {
        val trust = if (!config.trustedJava) "Java 访问未启用，请在工程设置中确认可信后开启" else null
        for (path in usage.libraryPaths) {
            val problem = trust ?: usage.libraryProblem?.let { "本地库未通过校验" }
            add(Entry(usage.pins[path] ?: path.substringAfterLast('/'), path, 0, null,
                path.substringAfterLast('.').uppercase(), problem))
        }
        for (link in usage.libraryLinks) {
            add(Entry(link.name, link.owner, 0, null,
                if (link.inherited) "父类或接口" else "静态引用",
                required = link.required?.takeIf { link.inherited }, link = link))
        }
        for ((path, uses) in usage.uses) for (use in uses) {
            fun row(kind: String, problem: String? = null, required: RuntimeProfile? = null) {
                val name = if ("://" in use.name) "此处需要配置名称" else use.name
                add(Entry(name, path, use.line, use.offset, kind, problem, required))
            }
            val argument = use.argument
            when {
                argument != null -> row(argument.section, if (use.name in argument.keys(config)) null
                    else "未在 nelua.json 的 ${argument.section} 中声明")
                use.nativePage -> row("原生页面", if (config.experimentalSyncUi) null
                    else "请在工程设置中选择原生页面，仅对可信工程启用 Java")
                use.name in usage.libraryNames -> row("本地库类", trust)
                use.name in usage.projectNames -> row("工程类", trust)
                else -> {
                    val profile = profiles.firstOrNull { it.allowsClass(use.name) }
                    row("Java 类", if (profile == null) "内置包范围外，切换无法解决" else trust, profile)
                }
            }
        }
        for (path in usage.javaPaths) {
            val name = ProjectJavaHints.primary(path)
            add(Entry(name ?: path, path, 1, 0, "Java 源码",
                if (name == null) "类名无效或属于保留包，请检查源码路径" else trust))
        }
        for (path in usage.resourcePaths)
            add(Entry(path.substringAfterLast('/'), path, 1, 0, "资源表"))
        for (path in usage.androidResources) {
            val line = if (com.nekolaska.io.EditorDocumentTree.allowedPath(path)) 1 else 0
            add(Entry(path.substringAfterLast('/'), path, line, 0, "Android 资源"))
        }
    }
    val minimum = entries.mapNotNull { it.required }.maxOrNull() ?: RuntimeProfile.LITE

    fun search(selected: RuntimeProfile, query: String, problemsOnly: Boolean): List<Entry> {
        val prefix = query.trim()
        return entries.filter {
            (!problemsOnly || it.issue(selected) != null) && (prefix.isEmpty() || it.name.contains(prefix, true)
                || it.kind.contains(prefix, true) || it.path.contains(prefix, true))
        }.sortedBy { it.issue(selected) == null }
    }

    fun describe(profile: RuntimeProfile): String = buildString {
        val missing = entries.filter { it.required != null && profile.ordinal < it.required.ordinal }
        if (missing.isNotEmpty()) append("缺少 ${missing.size} 处依赖，建议选择 ${minimum.id}\n")
        entries.filter { it.kind == "Java 类" && it.issue(profile) != null }.take(8).forEach {
            append("${it.origin}：${it.name}，${it.issue(profile)}\n")
        }
        if (javaSources > 0) append("工程 Java 源码 $javaSources 个\n")
    }.trimEnd()

    /** Resolve only paths from the frozen inventory; unverified entries never jump by line alone. */
    fun targets(root: File, drafts: Map<File, String>): Map<String, NeLuaRun.Location> =
        entries.filter { it.line > 0 }.map { it.path }.distinct().associateWith { path ->
            val file = root.resolve(path)
            NeLuaRun.Location(file.path, 1, versions[file]).withDraft(drafts)
        }.filterValues { it.version != null || it.draft != null }

    fun edit(source: String, profile: RuntimeProfile): SettingsEdit? {
        require(source == original) { "配置已改变，请重新检查依赖" }
        val draft = ProjectSettingsDraft(source)
        return draft.edit(draft.initial.copy(runtime = profile))
    }
}
