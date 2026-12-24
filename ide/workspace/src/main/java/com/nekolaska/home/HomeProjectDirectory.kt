package com.nekolaska.home

import com.nekolaska.editor.NeLuaConfig
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Read-only IO for project pickers. No Activity, history store or Lua state is retained. */
object HomeProjectDirectory {
    class Entry(
        val name: String,
        val path: String,
        val mtime: Long,
        val modern: Boolean,
        val legacyStamp: String?,
        val legacyIcon: String?
    )

    // Exactly the temporary directory format from templates/FileWriter.lua.
    private val staging = Regex("""\.neluaj-stage-[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}""")

    class Scan(val status: String, private val entries: List<Entry> = emptyList(), private val root: File? = null) {
        val count = entries.size
        fun entryAt(index: Int): Entry = entries[index]
        fun recentSelection() = RecentSelection(requireNotNull(root), entries)

        fun displayOrder() = DisplayOrder(entries)

        /** Metadata is supplied by the caller; no IO takes place in the comparator. */
        fun sortedEntries(label: (Entry) -> String? = { null }): List<Entry> {
            val order = displayOrder()
            entries.forEachIndexed { index, item -> label(item)?.let { order.setLabel(index, it) } }
            return order.indices().map { entries[it] }
        }

        fun recentEntries(snapshot: HomeProjectHistory.Snapshot): List<Entry> {
            if (snapshot.error != null || root == null) return emptyList()
            val selection = recentSelection()
            val result = ArrayList<Entry>()
            for (record in snapshot.records) {
                val match = selection.include(record.path) ?: continue
                val row = match.index?.let { entries[it] } ?: entry(File(record.path)) ?: continue
                result.add(row)
                if (selection.full) break
            }
            return result
        }
    }

    /** Map a display index back to its immutable scan position. Lua can supply
     * the app names it already decoded without callbacks from a native sort. */
    class DisplayOrder internal constructor(private val entries: List<Entry>) {
        private val labels = Array(entries.size) { entries[it].name.lowercase() }

        fun setLabel(index: Int, label: String) {
            if (label.isNotEmpty()) labels[index] = label.lowercase()
        }

        fun indices(): IntArray = entries.indices.sortedWith(
            compareBy<Int> { labels[it] }.thenBy { entries[it].path }
        ).toIntArray()
    }

    class RecentEntry(val name: String, val index: Int?)

    /** Feed newest first. Direct children must belong to this scan, even during a concurrent
     * rename or template creation. Only explicitly opened outside folders need fresh IO. */
    class RecentSelection internal constructor(private val root: File, private val entries: List<Entry>) {
        private val positions = entries.indices.associateBy { File(entries[it].path) }
        private val accepted = HashSet<File>()
        val full get() = accepted.size >= 5

        fun include(path: String): RecentEntry? {
            val folder = File(path)
            if (full || folder in accepted) return null
            val index = positions[folder]
            val name = if (index != null) entries[index].name else {
                if (!folder.isAbsolute || folder.parentFile == root || !folder.isDirectory) return null
                folder.name.ifEmpty { path }
            }
            accepted.add(folder)
            return RecentEntry(name, index)
        }
    }

    private fun attributes(file: File): BasicFileAttributes? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) {
        null // A disappearing child must not replace the entire project list with an error.
    } catch (_: SecurityException) {
        null
    }

    /** File metadata is only a hint for the legacy list cache, never a write/version check. */
    private fun legacyStamp(folder: File): String? {
        val attrs = attributes(folder.resolve("init.lua")) ?: return null
        if (!attrs.isRegularFile || attrs.lastModifiedTime().toMillis() == 0L) return null
        return "${attrs.lastModifiedTime()}:${attrs.size()}:${attrs.fileKey()}"
    }

    private fun entry(folder: File): Entry? {
        val attrs = attributes(folder) ?: return null
        if (!attrs.isDirectory) return null
        val modern = NeLuaConfig.present(folder.path)
        val stamp = if (modern) null else legacyStamp(folder)
        val icon = if (modern) null else folder.resolve("icon.png").takeIf { attributes(it)?.isRegularFile == true }?.path
        return Entry(folder.name, folder.path, attrs.lastModifiedTime().toMillis(), modern, stamp, icon)
    }

    @JvmStatic fun scan(root: String): Scan = scan(root, Int.MAX_VALUE, Int.MAX_VALUE)

    /** Native home also parses a bounded config for each visible project.
     * Fail explicitly on overflow instead of silently hiding part of the workspace. */
    internal fun scan(root: String, childLimit: Int, projectLimit: Int): Scan {
        val directory = File(root)
        return try {
            if (!directory.exists()) return Scan("error")
            if (!directory.isDirectory) return Scan("root_not_directory")
            if (!directory.canRead()) return Scan("error")
            val entries = ArrayList<Entry>()
            var visited = 0
            Files.newDirectoryStream(directory.toPath()).use { stream ->
                for (child in stream) {
                    if (Thread.currentThread().isInterrupted) return Scan("error")
                    if (++visited > childLimit) return Scan("overflow")
                    val folder = child.toFile()
                    if (staging.matches(folder.name)) continue
                    val item = entry(folder) ?: continue
                    if (entries.size >= projectLimit) return Scan("overflow")
                    entries.add(item)
                }
            }
            Scan(if (entries.isEmpty()) "empty" else "ready", entries, directory)
        } catch (_: IOException) {
            Scan("error")
        } catch (_: java.nio.file.DirectoryIteratorException) {
            Scan("error")
        } catch (_: SecurityException) {
            Scan("error")
        }
    }

    /** Validate an explicitly chosen folder without materializing every child for navigation. */
    @JvmStatic fun chooseDirectory(input: String): String? {
        val path = input.trim()
        if ('\n' in path || '\r' in path || '\u0000' in path) return null
        val folder = File(path)
        if (!folder.isAbsolute) return null
        return try {
            val target = folder.canonicalFile
            if (!target.isDirectory || !target.canRead()) return null
            Files.newDirectoryStream(target.toPath()).use { it.iterator().hasNext() }
            target.path.takeUnless { '\n' in it || '\r' in it }
        } catch (_: IOException) {
            null
        } catch (_: java.nio.file.DirectoryIteratorException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
