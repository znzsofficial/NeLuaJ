package com.nekolaska.ide

import com.nekolaska.data.InitConfigContract
import com.nekolaska.editor.NeLuaConfig
import com.nekolaska.home.HomeProjectDirectory
import com.nekolaska.home.HomeProjectHistory
import com.nekolaska.home.LegacyProjectCopy
import com.nekolaska.home.ProjectContent
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.AuthorizedProjectDirectory
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Only a selection from the current workspace can open an editor. Neither an
 * exported Intent nor an old history record is a grant to another directory. */
internal class ProjectWorkspace(
    val folder: File,
    private val history: HomeProjectHistory,
    private val legacyHistory: HomeProjectHistory? = null,
    private val state: File
) {
    val moves = ProjectMoves(state, history)
    data class Row(val root: File, val title: String, val detail: String,
                   val kind: Kind, val error: String? = null, val icon: String? = null,
                   val source: ProjectMoves.Source? = null) {
        fun matches(query: String) = title.contains(query, true) || detail.contains(query, true) ||
            root.name.contains(query, true)
    }
    enum class Kind { NELUA, BOTH, LEGACY, FOLDER }
    data class Index(val rows: List<Row>, val recent: List<Row>, val historyError: Boolean,
                     val directory: AuthorizedProjectDirectory, val openedAt: Map<File, Long> = emptyMap(),
                     val archived: List<ProjectMoves.Archived> = emptyList(), val moveIssue: String? = null)
    sealed interface Destination {
        data class Edit(val root: File, val notice: String?, val repair: Boolean) : Destination
        data class Migrate(val preview: LegacyProjectCopy.Preview) : Destination
    }

    fun scan(): Index {
        val base = FileMutationEngine.path(folder.path)
        Files.createDirectories(base)
        val directory = AuthorizedProjectDirectory(folder.path)
        val moveIssue = try { moves.recover(directory); null }
        catch (e: Exception) { e.message?.take(480) ?: "移动记录暂时不可读" }
        val scan = HomeProjectDirectory.scan(folder.path, childLimit = 8192, projectLimit = 2000)
        require(scan.status != "overflow") { "工程目录过大，请将工程分组存放（最多 2000 个目录、8192 个条目）" }
        require(scan.status in setOf("empty", "ready")) { "无法读取工程目录，请检查文件权限" }
        val entries = linkedMapOf<File, Row>()
        val archived = mutableListOf<ProjectMoves.Archived>()
        for (i in 0 until scan.count) {
            val root = File(scan.entryAt(i).path)
            val saved = ProjectMoves.archiveName(root.name)
            val row = row(root)
            if (saved != null && row.source != null) {
                archived.add(ProjectMoves.Archived(row.source, saved.first, saved.second))
            } else entries[root] = row
        }
        val ordered = scan.sortedEntries { entries[File(it.path)]?.title }.mapNotNull { entries[File(it.path)] }
        val opened = history.list()
        val previous = legacyHistory?.list()
        // Only use direct children in this snapshot. Legacy history is read-only.
        val times = linkedMapOf<File, Long>()
        val bindings = ProjectBindings(state)
        for (record in opened.records) {
            val row = entries[File(record.path)] ?: continue
            times.putIfAbsent(row.root, record.openedAt)
        }
        for (record in previous?.records.orEmpty()) {
            val row = entries[File(record.path)] ?: continue
            if (!bindings.known(row.root)) times.putIfAbsent(row.root, record.openedAt)
        }
        val recent = times.keys.take(5).map(entries::getValue)
        directory.requireActive()
        return Index(ordered, recent, opened.error != null || previous?.error != null, directory, times,
            archived.sortedByDescending { it.time }, moveIssue)
    }

    private fun row(root: File): Row {
        if (Files.isSymbolicLink(root.toPath())) return Row(root, root.name, "不支持链接", Kind.FOLDER)
        val legacy = Files.isRegularFile(root.resolve("init.lua").toPath(), NOFOLLOW_LINKS)
        val stamp = try { ProjectIdentity.stamp(root) } catch (_: Exception) { null }
        val config = NeLuaConfig.read(root.path)
        val source = if (stamp != null && config?.version != null) ProjectMoves.Source(root, stamp, config.version) else null
        if (config != null) return Row(root, config.appName ?: root.name, config.packageName ?: "检查 nelua.json",
            if (legacy) Kind.BOTH else Kind.NELUA, config.error, config.icon, source)
        return if (legacy) Row(root, root.name, "可创建迁移副本", Kind.LEGACY)
            else Row(root, root.name, "缺少工程配置", Kind.FOLDER)
    }

    fun destination(root: File): Destination {
        require(root.parentFile == folder && root.name !in listOf(".", "..") && ProjectMoves.archiveName(root.name) == null) { "工程不在当前目录" }
        val base = FileMutationEngine.path(root.path)
        require(Files.isDirectory(base, NOFOLLOW_LINKS)) { "工程目录已改变，请刷新" }
        val config = NeLuaConfig.read(root.path)
        if (config == null) {
            require(Files.isRegularFile(root.resolve("init.lua").toPath(), NOFOLLOW_LINKS)) {
                "未找到 nelua.json 或 init.lua"
            }
            return Destination.Migrate(LegacyProjectCopy.inspect(root))
        }
        val legacy = root.resolve("init.lua")
        val present = !Files.notExists(legacy.toPath(), NOFOLLOW_LINKS)
        val problem = config.error
        if (problem != null) {
            val guidance = if (present) "\n保留 init.lua 原文。请修复 nelua.json，旧配置不会自动接管。" else ""
            return Destination.Edit(root, "nelua.json 需要修复\n$problem$guidance", true)
        }
        val notice = if (present) compare(legacy, config) else null
        return Destination.Edit(root, notice, false)
    }

    private fun compare(legacy: File, config: NeLuaConfig.Info): String {
        val heading = "应用配置使用 nelua.json。保留 init.lua 原文，不会执行它来读取配置。"
        if (!Files.isRegularFile(legacy.toPath(), NOFOLLOW_LINKS))
            return "$heading\ninit.lua 不是普通文件，请检查工程路径。"
        val old = try {
            val bytes = FileMutationEngine.readFileBytes(FileMutationEngine.path(legacy.path),
                InitConfigContract.MAX_SOURCE_BYTES)
            if (ProjectContent.luaBytecode(bytes)) return "$heading\ninit.lua 是旧字节码，请从 Legacy 工程找回源码。"
            InitConfigContract.literalMetadata(requireNotNull(FileMutationEngine.decodeUtf8(bytes)))
        } catch (_: Exception) { return "$heading\n无法静态读取旧配置。" }
        if (old.isEmpty()) return "$heading\ninit.lua 未提供可静态比较的配置字段。"
        val modern = listOf(Triple("app_name", "应用名", config.appName),
            Triple("package_name", "包名", config.packageName), Triple("ver_name", "版本名", config.versionName),
            Triple("ver_code", "版本码", config.versionCode))
        fun label(value: String) = value.take(150).map { if (it.isISOControl()) ' ' else it }.joinToString("")
        return buildString {
            append(heading)
            var differences = 0
            for ((key, title, value) in modern) {
                val previous = old[key] ?: continue
                if (previous == value) continue
                if (differences++ == 0) append("\n\n配置差异（旧值 → 当前值）")
                append("\n${title}：${label(previous)} → ${value?.let(::label) ?: "未设置"}")
            }
            if (differences == 0) append("\n可静态比较的 ${old.size} 项配置一致。")
        }
    }
}
