package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ImageAsset
import com.nekolaska.layout.ResourceArchive
import com.nekolaska.layout.ResourceCatalog
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Background only. Preview and completion never traverse the rest of the project. */
internal object ProjectResources {
    fun source(path: String): Boolean = (path.startsWith("res/values/") ||
        path.startsWith("res/values-") && '/' in path.substringAfter("res/")) && !RunSnapshot.androidResource(path)

    fun references(root: File, overlays: Map<File, String> = emptyMap()): Set<String> = try {
        load(root, overlays = overlays).references()
    } catch (_: Exception) { emptySet() }

    /** In-memory text is authoritative for the active file. Never encode replacement bytes. */
    fun encode(name: String, text: String, limit: Int): ByteArray {
        require(text.length <= limit && '\u0000' !in text && !text.startsWith('\u001b') &&
            !text.startsWith("\ufeff\u001b") && Charsets.UTF_8.newEncoder().canEncode(text)) {
            "资源不是有效文本或超过大小限制：$name"
        }
        return text.toByteArray().also { require(it.size <= limit) { "资源超过大小限制：$name" } }
    }

    fun imageAllowed(path: String): Boolean {
        if (!ImageAsset.valid(path)) return false
        val parts = path.split('/')
        return parts.indices.none { index -> ProjectEntryNames.ignored(parts[index], index < parts.lastIndex) }
    }

    private fun tables(root: File, overlays: Map<File, String>, current: File? = null,
                       buffer: String? = null): MutableMap<String, String> {
        require((current == null) == (buffer == null))
        val base = root.toPath()
        require(base.isAbsolute && base.normalize() == base)
        require(EditorDocuments.fits(overlays, current)) {
            "编辑快照超过 ${EditorDocuments.MAX_OPEN} 个文件"
        }
        // Only consume a draft after finding the corresponding regular file below.
        // Unrelated editor tabs must not trigger reads outside the resource tree.
        val pending = mutableMapOf<String, String>()
        fun draft(file: File, text: String) {
            val path = file.toPath()
            require(path.startsWith(base) && path.normalize() == path && path != base) { "编辑文件不在工程内" }
            val name = file.relativeTo(root).invariantSeparatorsPath
            if (file != current && !source(name.lowercase())) return
            val previous = pending.put(name, text)
            require(previous == null || previous == text) { "当前资源表有两个不同的编辑版本" }
        }
        overlays.forEach { (file, text) -> draft(file, text) }
        if (current != null) draft(current, requireNotNull(buffer))
        return pending
    }

    /** Fingerprint draft inputs without touching disk. load() validates inventory and aggregate size. */
    fun drafts(root: File, overlays: Map<File, String>): Map<File, String> =
        tables(root, overlays).entries.associate { (name, text) ->
            root.resolve(name) to LuaDefinitions.draftVersion(encode(name, text, ResourceCatalog.MAX_FILE))
        }

    fun load(root: File, current: File? = null, buffer: String? = null,
             overlays: Map<File, String> = emptyMap(),
             onTable: ((path: String, diskVersion: String?) -> Unit)? = null): ResourceCatalog {
        val pending = tables(root, overlays, current, buffer)
        val base = root.toPath()
        require(!Files.isSymbolicLink(base))
        val res = base.resolve("res")
        val files = linkedMapOf<String, ByteArray>()
        if (Files.notExists(res, NOFOLLOW_LINKS)) {
            require(pending.isEmpty()) { "当前资源表不在工程内" }
            return ResourceCatalog.parse(files)
        }
        require(Files.isDirectory(res, NOFOLLOW_LINKS)) { "res 必须是工程内的目录" }
        val real = base.toRealPath()
        var budget = ResourceCatalog.MAX_TOTAL
        var entries = 0
        Files.newDirectoryStream(res).use { dirs ->
            for (dir in dirs) {
                require(++entries <= 2048) { "资源目录过大" }
                if (!source("res/${dir.fileName}/")) continue
                require(Files.isDirectory(dir, NOFOLLOW_LINKS)) { "资源目录不可用：${dir.fileName}" }
                Files.newDirectoryStream(dir).use { children ->
                    for (path in children) {
                        require(++entries <= 2048) { "资源目录过大" }
                        val key = path.toFile().relativeTo(root).invariantSeparatorsPath
                        require(!Files.isSymbolicLink(path)) { "资源表不允许链接：$key" }
                        if (RunSnapshot.androidResource(key) && Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                        if (ProjectEntryNames.ignored(path.fileName.toString(), Files.isDirectory(path, NOFOLLOW_LINKS))) continue
                        require(files.size < ResourceArchive.MAX_FILES && ResourceCatalog.accepts(key) &&
                            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == real.resolve(key)) {
                            "资源表无效或过多：$key"
                        }
                        val limit = minOf(budget, ResourceCatalog.MAX_FILE)
                        val edited = pending.remove(key)
                        val bytes = if (edited != null) {
                            onTable?.invoke(key, null)
                            encode(key, edited, limit)
                        } else {
                            val data = FileMutationEngine.inspect(path.toString(), null, limit, allowDirectory = false)
                            requireNotNull(data.bytes) { "资源表过大或不可读：$key" }.also {
                                onTable?.invoke(key, data.version)
                            }
                        }
                        budget -= bytes.size
                        files[key] = bytes
                    }
                }
            }
        }
        require(pending.isEmpty()) { "当前资源表不在工程内：${pending.keys.first()}" }
        val catalog = ResourceCatalog.parse(files)
        for (image in catalog.images()) {
            require(imageAllowed(image) && Files.isRegularFile(
                FileMutationEngine.path(base.resolve(image).toString()), NOFOLLOW_LINKS)) { "缺少图片：$image" }
        }
        return catalog
    }
}
