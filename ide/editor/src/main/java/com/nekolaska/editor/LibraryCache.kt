package com.nekolaska.editor

import com.nekolaska.config.LibraryIndex
import com.nekolaska.config.ProjectLibraries
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.CancellationException

/** A weak file stamp is sufficient for display only. Inserting a suggestion always
 * rechecks all byte versions. Cache immutable metadata, never class bytes or loaders. */
internal object LibraryCache {
    private data class Stamp(val key: Any?, val size: Long, val modified: FileTime)
    private data class Entry(val stamps: Map<String, Stamp>, val versions: Map<String, String>,
                             val index: LibraryIndex, val resources: Set<ProjectR.Symbol>,
                             val attrs: Map<String, Map<String, String>>)
    private val cache = LinkedHashMap<File, Entry>(2, 0.75f, true)

    private fun inventory(root: File): Map<String, Stamp> {
        require(root.isAbsolute && root.toPath().normalize() == root.toPath())
        val folder = FileMutationEngine.path(root.resolve("libs").path)
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return emptyMap()
        require(Files.isDirectory(folder, NOFOLLOW_LINKS))
        val entries = sortedMapOf<String, Stamp>()
        var remaining = RunSnapshot.LIBRARY_TOTAL
        var visited = 0
        Files.newDirectoryStream(folder).use { paths ->
            for (path in paths) {
                require(++visited <= ApplicationModules.MAX_ENTRIES)
                val file = path.fileName.toString()
                if (ProjectEntryNames.ignored(file, false) ||
                    !file.endsWith(".jar", true) && !file.endsWith(".aar", true)) continue
                val name = "libs/$file"
                val attr = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                require(attr.isRegularFile && !attr.isSymbolicLink && RunSnapshot.library(name))
                require(entries.size < RunSnapshot.LIBRARIES &&
                    attr.size() in 1L..minOf(remaining, RunSnapshot.LIBRARY_LIMIT).toLong())
                remaining -= attr.size().toInt()
                entries[name] = Stamp(attr.fileKey(), attr.size(), attr.lastModifiedTime())
            }
        }
        return entries
    }

    /** Used by explicit project checks with already verified and decompressed inputs. */
    fun index(root: File, contents: ProjectLibraries, versions: Map<String, String>,
              onSymbols: (Set<ProjectR.Symbol>) -> Unit = {}): LibraryIndex {
        val existing = synchronized(cache) { cache[root] }
        val reusable = existing?.takeIf { it.versions == versions }
        val index = reusable?.index ?: LibraryIndex.read(contents.classes())
        val groups = mutableMapOf<String, MutableSet<String>>()
        val formats = mutableMapOf<String, String>()
        val resources = reusable?.resources ?: buildSet<ProjectR.Symbol> {
            for ((path, bytes) in contents.androidResources()) {
                if (size >= 8192) break
                addAll(ProjectR.declarations(path, attributes = { owner, key, format ->
                    if (owner != null) groups.getOrPut(owner) { sortedSetOf() }.add(key)
                    if (format != null) formats[key] = if (formats.getOrDefault(key, format) == format) format else ""
                }) {
                    if (bytes.size <= 256 * 1024) bytes.decodeToString(throwOnInvalidSequence = true) else null
                })
            }
        }
        onSymbols(resources)
        val attrs = reusable?.attrs ?: groups.mapValues { (_, keys) ->
            keys.associateWith { formats[it].orEmpty() }
        }
        val stamps = inventory(root)
        if (stamps.keys == versions.keys) synchronized(cache) {
            cache[root]?.takeIf { it.versions == versions }?.let {
                if (stamps != it.stamps) cache[root] = it.copy(stamps = stamps)
                return it.index
            }
            if (cache.size >= 2 && root !in cache) cache.remove(cache.keys.first())
            cache[root] = Entry(stamps, versions, index, resources, attrs)
        }
        return index
    }

    fun symbols(root: File, index: LibraryIndex): Set<ProjectR.Symbol>? =
        synchronized(cache) { cache[root]?.takeIf { it.index === index }?.resources }

    fun attributes(root: File, index: LibraryIndex, widget: String): Map<String, String>? {
        if (widget !in index.names()) return null
        val name = widget.substringAfterLast('.')
        if (index.names().any { it != widget && it.substringAfterLast('.') == name }) return null
        return synchronized(cache) { cache[root]?.takeIf { it.index === index }?.attrs?.get(name) }
    }

    fun load(root: File): LibraryIndex? {
        return try {
            val stamps = inventory(root)
            if (stamps.isEmpty()) {
                synchronized(cache) { cache.remove(root) }
                return null
            }
            synchronized(cache) { cache[root] }?.takeIf { it.stamps == stamps }?.let { return it.index }
            val versions = mutableMapOf<String, String>()
            val data = stamps.mapValues { (path, stamp) ->
                val disk = FileMutationEngine.inspect(root.resolve(path).path, null, stamp.size.toInt(), false)
                versions[path] = disk.version
                requireNotNull(disk.bytes)
            }
            val contents = ProjectLibraries.read(data) { Thread.currentThread().isInterrupted }
            index(root, contents, versions).takeIf { inventory(root) == stamps }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    fun validate(root: File, index: LibraryIndex): Boolean {
        val entry = synchronized(cache) { cache[root] } ?: return false
        if (entry.index !== index) return false
        val valid = try {
            val reader = FileMutationEngine.FileVersions()
            entry.stamps == inventory(root) && entry.versions.all { (path, version) ->
                reader.read(root.resolve(path).path, entry.stamps.getValue(path).size.toInt()) == version
            } && entry.stamps == inventory(root)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        return synchronized(cache) {
            if (cache[root] !== entry) false else {
                if (!valid) cache.remove(root)
                valid
            }
        }
    }
}
