package com.nekolaska.ide

import com.nekolaska.home.ProjectContent
import com.nekolaska.home.ProjectInventory
import com.nekolaska.home.ProjectTree
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.util.concurrent.CancellationException

/** History only affects order. Search, export and copy use rows from the current scan. */
internal object ProjectShelf {
    data class Item(val project: ProjectWorkspace.Row, val resume: Boolean, val sameTitle: Boolean) {
        val name get() = if (sameTitle) project.root.name else project.title
        val alternate get() = when {
            project.root.name == project.title -> null
            sameTitle -> project.title
            else -> project.root.name
        }
    }
    private val spaces = Regex("\\s+")

    fun items(rows: List<ProjectWorkspace.Row>, recent: List<ProjectWorkspace.Row>,
              query: String, recentFirst: Boolean): List<Item> {
        val words = query.trim().split(spaces).filter { it.isNotEmpty() }.distinct()
        val matches = rows.filter { row -> words.all(row::matches) }.associateByTo(linkedMapOf()) { it.root }
        val promoted = if (recentFirst && words.isEmpty()) recent.mapNotNull { matches.remove(it.root) }
            else emptyList()
        val resume = promoted.firstOrNull { it.error == null && it.kind == ProjectWorkspace.Kind.NELUA }
        // Keep directory labels stable even when a search narrows a pair to one result.
        val titles = rows.groupingBy { it.title }.eachCount()
        return (promoted + matches.values).map { row ->
            Item(row, row === resume, titles.getValue(row.title) > 1)
        }
    }

    /** Read only the selected saved file. A changed file or unsaved draft has no reliable disk line. */
    fun resumeLocation(state: File, root: File): String? {
        val id = ProjectBindings(state).resolve(root, ProjectIdentity.stamp(root), register = false) ?: return null
        val hint = DeckHistory(state, root, id).load().firstOrNull { it.selected } ?: return null
        val file = FileMutationEngine.inspect(hint.file.path, AuthorizedProjectDirectory(root.path),
            maxBytes = 512 * 1024, allowDirectory = false)
        if (file.version != hint.fingerprint) return null
        val text = FileMutationEngine.decodeUtf8(file.bytes ?: return null) ?: return null
        if (hint.caret !in 0..text.length || hint.anchor !in 0..text.length) return null
        val line = text.take(hint.caret).count { it == '\n' } + 1
        return "${hint.file.name} 第 $line 行"
    }

    /** Copy a bounded disk snapshot to a fresh sibling. No ZIP or untracked draft is involved. */
    fun duplicate(parent: AuthorizedProjectDirectory, root: File, name: String,
                  cancelled: () -> Boolean): File {
        parent.requireActive()
        require(root.parentFile?.toPath() == parent.root && ProjectTree.validName(root.name)) {
            "工程不在当前目录"
        }
        val inventory = ProjectInventory(AuthorizedProjectDirectory(root.path)) {
            if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        lateinit var versions: Map<String, String>
        return ProjectTree.publish(parent, name, cancelled, verify = {
            check(inventory.read() == versions) { "复制期间工程已改变，请重试" }
        }) { stage ->
            versions = inventory.read { path, bytes, _ ->
                ProjectContent.check(path, bytes)
                stage.write(path, bytes)
            }
        }
    }
}
