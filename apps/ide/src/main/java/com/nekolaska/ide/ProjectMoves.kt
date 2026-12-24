package com.nekolaska.ide

import com.nekolaska.editor.NeLuaConfig
import com.nekolaska.home.HomeProjectHistory
import com.nekolaska.home.ProjectInventory
import com.nekolaska.home.ProjectTree
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.RunSnapshot
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** A project moves as one directory. No recursion, filtering or copy/delete fallback.
 * The private intent is durable before the rename; only its identity and history are replayed. */
internal class ProjectMoves(private val state: File, private val history: HomeProjectHistory) {
    private val bindings = ProjectBindings(state)

    data class Source(val root: File, val stamp: String, val config: String)
    data class Archived(val source: Source, val name: String, val time: Long)
    class Deletion(val item: Archived, val id: ProjectIdentity, val parent: AuthorizedProjectDirectory,
                   val entries: Map<String, Any>, val versions: Map<String, String>)
    class Lease(val identity: ProjectIdentity, private val path: String) : AutoCloseable {
        private var closed = false
        override fun close() = synchronized(editors) {
            if (!closed) {
                closed = true
                val count = editors.getValue(path)
                if (count == 1) editors.remove(path) else editors[path] = count - 1
            }
        }
    }

    /** Entry and relocation are mutually exclusive. A lease lives until the editor queue has drained. */
    fun enter(root: File, expected: String? = null): Lease = synchronized(gate) {
        val parent = AuthorizedProjectDirectory(requireNotNull(root.parentFile).path)
        recover(parent, root.name)
        require(archiveName(root.name) == null) { "工程已归档" }
        val stamp = ProjectIdentity.stamp(root)
        require(expected == null || stamp == expected) { "工程目录已更换，请从首页重新打开" }
        val id = requireNotNull(bindings.resolve(root, stamp, register = true))
        val path = FileMutationEngine.path(root.path).toString()
        synchronized(editors) { editors[path] = (editors[path] ?: 0) + 1 }
        Lease(id, path)
    }

    fun archive(parent: AuthorizedProjectDirectory, source: Source, recent: Long?): File {
        require(validName(source.root.name)) { "原目录名不适合归档" }
        val time = System.currentTimeMillis().toString().padStart(13, '0')
        val name = "$PREFIX$time-${UUID.randomUUID()}-${source.root.name}"
        return move(parent, source, name, recent) { }
    }

    fun rename(parent: AuthorizedProjectDirectory, source: Source, name: String, recent: Long?,
               checkpoint: (String) -> Unit = {}): File {
        require(validName(name)) { "目录名无效或超过 180 字节" }
        require(!source.root.name.equals(name, true)) { "新目录名与原名相同" }
        return move(parent, source, name, recent, checkpoint)
    }

    private fun move(parent: AuthorizedProjectDirectory, source: Source, name: String, recent: Long?,
                     checkpoint: (String) -> Unit): File = synchronized(gate) {
        parent.requireActive()
        recover(parent)
        val root = source.root
        val folder = File(parent.scopeId)
        val target = folder.resolve(name)
        require(root.parentFile == folder && allowed(root.name) && allowed(name)) { "工程不在当前目录" }
        val from = parent.path(root.path)
        val to = parent.path(target.path)
        require(from.parent == parent.root && to.parent == parent.root && from != to)
        check(synchronized(editors) { from.toString() !in editors && to.toString() !in editors }) {
            "工程仍在编辑中，关闭工程后可重试"
        }
        fun verify() {
            parent.requireActive()
            require(Files.notExists(to, NOFOLLOW_LINKS)) { "同名目录已存在，或目标不可用" }
            check(ProjectIdentity.stamp(root) == source.stamp && NeLuaConfig.read(root.path)?.version == source.config) {
                "工程目录或配置已变化，请刷新后重试"
            }
        }
        verify()
        val identity = requireNotNull(bindings.resolve(root, source.stamp, register = true))
        // File transactions refer to absolute paths. Settle them under the old grant before moving it.
        EditorDocuments(state, root, identity.key).files.recover()
        val token = FileMutationEngine.tryAcquire("project-move", parent)
        check(token.isNotEmpty()) { "有文件正在写入，稍后可重试" }
        try {
            val snapshot = history.list()
            check(snapshot.error == null) { "最近记录不可读，工程尚未移动" }
            val opened = snapshot.records.firstOrNull { File(it.path) == root }?.openedAt ?: recent
            val pending = Pending(root.name, name, source.stamp, identity, opened, ProjectIdentity.stamp(folder))
            val intent = journal(parent)
            ProjectBindings.write(intent, pending.encode())
            checkpoint("prepared")
            try {
                verify()
                Files.move(from, to)
            } catch (failure: Exception) {
                if (matches(root, source.stamp)) Files.deleteIfExists(intent.toPath())
                throw failure
            }
            checkpoint("moved")
            finish(parent, pending, checkpoint)
            target
        } finally { FileMutationEngine.release(token) }
    }

    fun previewDeletion(parent: AuthorizedProjectDirectory, item: Archived): Deletion = synchronized(gate) {
        parent.requireActive()
        val (root, stamp, config) = item.source
        require(root.parentFile == File(parent.scopeId) && parent.path(root.path).parent == parent.root &&
            archiveName(root.name) == (item.name to item.time)) { "只能删除当前目录内已归档的工程" }
        check(ProjectBindings.read(journal(parent)) == null) { "仍有工程移动待恢复" }
        val target = parent.path(root.path)
        check(synchronized(editors) {
            editors.keys.none { path ->
                val open = File(path).toPath()
                open.startsWith(target) || target.startsWith(open)
            }
        }) { "工程仍在编辑中" }
        check(ProjectIdentity.stamp(root) == stamp && NeLuaConfig.read(root.path)?.version == config) {
            "归档目录或配置已变化，请刷新后重试"
        }
        val id = checkNotNull(if (bindings.known(root)) bindings.resolve(root, stamp, register = false) else null) {
            "无法确认本机归档身份，请先找回工程"
        }
        check(!DraftCopies(state, root, id).pending()) { "仍有待恢复副本，请先找回工程处理" }
        EditorDocuments.requireNoDrafts(state, root, id.key)
        val entries = linkedMapOf<String, Any>()
        val versions = ProjectInventory(AuthorizedProjectDirectory(root.path)).exact(entries)
        Deletion(item, id, parent, entries, versions)
    }

    fun deleteArchived(parent: AuthorizedProjectDirectory, plan: Deletion, confirmation: String) = synchronized(gate) {
        require(plan.parent === parent && confirmation == plan.item.name) { "归档目录或确认名称不符" }
        val token = FileMutationEngine.tryAcquire("project-delete", parent)
        check(token.isNotEmpty()) { "有文件正在写入，稍后可重试" }
        try {
            val root = plan.item.source.root
            val grant = AuthorizedProjectDirectory(root.path)
            val current = previewDeletion(parent, plan.item)
            check(current.id == plan.id && current.entries == plan.entries && current.versions == plan.versions) {
                "归档内容已变化，请重新确认"
            }
            check(history.relocate(root.path, root.path, null) == null) { "最近记录无法更新，尚未删除工程" }
            LocalHistory(state, root, current.id).clearProject()
            // Never enumerate again to delete new files. Reverse breadth-first order keeps directories
            // behind their children, with entry and config last so an interrupted archive stays visible.
            val last = listOf("main.lua", "nelua.json")
            for (name in current.entries.keys.reversed().filterNot { it in last } + last) {
                parent.requireActive()
                grant.requireActive()
                val path = grant.path(grant.root.resolve(name).toString())
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                val version = current.versions[name]
                check(!attrs.isSymbolicLink && !attrs.isOther &&
                    (attrs.fileKey() ?: attrs.creationTime()) == current.entries.getValue(name) &&
                    (if (version == null) attrs.isDirectory else attrs.isRegularFile &&
                        FileMutationEngine.inspect(path.toString(), grant, RunSnapshot.ASSET_BYTES, false).version == version)) {
                    "归档内容已变化，已停止删除：$name"
                }
                Files.delete(path)
            }
            parent.requireActive()
            grant.requireActive()
            Files.delete(grant.root)
            bindings.vacate(root)
        } finally { FileMutationEngine.release(token) }
    }

    private fun journal(parent: AuthorizedProjectDirectory) =
        state.resolve("moves/${DeckHistory.digest(parent.root.toString())}.pending")

    fun recover(parent: AuthorizedProjectDirectory, opening: String? = null) = synchronized(gate) {
        parent.requireActive()
        val intent = journal(parent)
        val record = ProjectBindings.read(intent) ?: return@synchronized
        val pending = Pending.decode(record)
        // A third project needs neither of these names. It can still be edited while an external
        // replacement prevents settlement, but no second relocation can take the journal slot.
        if (opening != null && opening != pending.old && opening != pending.new) return@synchronized
        val folder = File(parent.scopeId)
        check(ProjectIdentity.stamp(folder) == pending.parent) { "工程目录已更换，移动记录已保留" }
        val source = folder.resolve(pending.old)
        val target = folder.resolve(pending.new)
        when {
            matches(source, pending.stamp) && !matches(target, pending.stamp) -> Files.delete(intent.toPath())
            matches(target, pending.stamp) && !matches(source, pending.stamp) -> finish(parent, pending) { }
            else -> error("无法确认工程位置，移动记录已保留：${pending.old} → ${pending.new}")
        }
    }

    private fun matches(root: File, stamp: String) = Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) &&
        ProjectIdentity.stamp(root) == stamp

    private fun finish(parent: AuthorizedProjectDirectory, pending: Pending, checkpoint: (String) -> Unit) {
        parent.requireActive()
        val folder = File(parent.scopeId)
        val source = folder.resolve(pending.old)
        val destination = folder.resolve(pending.new)
        check(matches(destination, pending.stamp)) { "移动后的工程目录已变化，记录已保留" }
        bindings.bind(destination, pending.stamp, pending.identity)
        checkpoint("bound")
        bindings.vacate(source)
        check(history.relocate(source.path, destination.path, pending.opened) == null) {
            "目录已移动，最近记录将在刷新时重试"
        }
        checkpoint("recorded")
        Files.delete(journal(parent).toPath())
    }

    private data class Pending(val old: String, val new: String, val stamp: String,
                               val identity: ProjectIdentity, val opened: Long?, val parent: String) {
        fun encode() = listOf("move1", old, new, stamp, identity.key, identity.runtime,
            opened ?: "-", parent).joinToString("\t")

        companion object {
            fun decode(value: String): Pending {
                val parts = value.split('\t')
                require(parts.size == 8 && parts[0] == "move1" && parts[1] != parts[2] &&
                    allowed(parts[1]) && allowed(parts[2]) && ProjectIdentity.HASH.matches(parts[3]) &&
                    ProjectIdentity.HASH.matches(parts[7])) { "工程移动记录损坏，已保留原件" }
                val time = parts[6].takeUnless { it == "-" }?.toLong()?.also { require(it >= 0) }
                return Pending(parts[1], parts[2], parts[3], ProjectIdentity(parts[4], UUID.fromString(parts[5])),
                    time, parts[7])
            }
        }
    }

    companion object {
        private val gate = Any()
        private val editors = mutableMapOf<String, Int>()
        private const val PREFIX = ".nelua-archive-"
        private val archived = Regex("\\.nelua-archive-([0-9]{13})-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}-(.+)")
        private fun validName(name: String) = ProjectTree.validName(name) && name.toByteArray().size <= 180
        private fun allowed(name: String) = validName(name) || archiveName(name) != null
        fun archiveName(name: String): Pair<String, Long>? {
            val match = archived.matchEntire(name) ?: return null
            val original = match.groupValues[2]
            if (!validName(original)) return null
            return original to match.groupValues[1].toLong()
        }
    }
}
