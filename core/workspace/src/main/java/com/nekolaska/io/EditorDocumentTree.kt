package com.nekolaska.io

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.CancellationException

/** Shared names for passive migration and the editor. Never traverse private or generated trees. */
object ProjectEntryNames {
    private val reserved = Regex("""(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])""")
    private val excludedDirectories = setOf(
        "build", "bin", "out", "cache", "tmp", "temp", "history", "backup", "backups", "keystore", "keys"
    )
    private val excludedFiles = setOf(
        "keystore", "id_rsa", "id_ed25519", "credentials.json", "key.properties", "local.properties",
        "keystore.properties", "signing.properties", "secrets.properties"
    )
    private val excludedExtensions = setOf(
        "p12", "pfx", "p8", "pk8", "jks", "bks", "keystore", "pem", "key", "der", "crt", "cer",
        "bak", "orig", "old", "tmp", "swp", "log", "partial", "hprof"
    )

    fun reservedName(name: String): Boolean = reserved.matches(name.substringBefore('.'))

    fun valid(name: String): Boolean = name.isNotEmpty() && !name.startsWith('.') && !name.endsWith('.') &&
        name == name.trim() && !reservedName(name) && name.none { it.isISOControl() || it in "\\/:*?\"<>|" } &&
        Charsets.UTF_8.newEncoder().canEncode(name)

    fun ignored(name: String, directory: Boolean): Boolean {
        val key = name.lowercase(Locale.ROOT)
        return key.startsWith('.') || key.endsWith('~') || if (directory) key in excludedDirectories
            else key in excludedFiles || key.substringAfterLast('.', "") in excludedExtensions
    }
}

/** One requested folder at a time. Enumeration reads metadata, never the contents of children. */
class EditorDocumentTree internal constructor(val root: File, private val scope: AuthorizedProjectDirectory) {
    data class Entry(val file: File, val relative: String, val directory: Boolean)
    internal data class Target(val file: File, val path: Path, val relative: String)
    private data class Folder(val target: Target, val key: Any)
    private var displayed: Folder? = null

    internal fun target(file: File, folder: Boolean = false): Target {
        scope.requireActive()
        val path = scope.path(file.path, allowRoot = folder)
        if (path == scope.root) return Target(root, path, "")
        val relative = scope.root.relativize(path).joinToString("/")
        require(allowedPath(relative, folder)) {
            "文件名无效、路径过深，或文件不支持编辑"
        }
        // Preserve the IDE's spelling of shared storage for NeLuaProject snapshots.
        return Target(root.resolve(relative), path, relative)
    }

    private fun readFolder(file: File): Folder {
        val target = target(file, folder = true)
        val info = Files.readAttributes(target.path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!info.isDirectory || info.isOther || info.isSymbolicLink) throw IOException("工程子目录不可用")
        return Folder(target, info.fileKey() ?: info.creationTime())
    }

    private fun verify(parent: Folder) {
        if (readFolder(parent.target.file) != parent) throw EditorDocumentConflict("目录已改变，请重新打开")
    }

    private fun children(path: Path) = Files.newDirectoryStream(path).use { boundedChildren(it) }

    /** A destination preview must count even hidden, oversized and unsupported siblings as occupied.
     * It must not replace the identity of the directory displayed in the source tree. */
    internal class Destination(val key: Any, val directories: List<Entry>, val occupied: Set<String>)

    internal fun destination(folder: File): Destination {
        val parent = readFolder(folder)
        val children = children(parent.target.path)
        val entries = entries(parent, children)
        return Destination(parent.key, entries.filter { it.directory },
            children.mapTo(hashSetOf()) { it.fileName.toString().lowercase(Locale.ROOT) })
    }

    fun list(folder: File = root): List<Entry> {
        val parent = readFolder(folder)
        val result = entries(parent, children(parent.target.path))
        displayed = parent
        return result
    }

    private fun entries(parent: Folder, children: List<Path>): List<Entry> {
        val base = parent.target
        val prefix = if (base.relative.isEmpty()) "" else base.relative + "/"
        val depth = prefix.count { it == '/' }
        val entries = mutableListOf<Entry>()
        for (child in children) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("已取消读取目录")
            val name = child.fileName.toString()
            if (name.startsWith('.') || depth >= MAX_DEPTH || prefix.length + name.length > MAX_PATH) continue
            val info = try {
                Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) { continue }
            if (info.isSymbolicLink || info.isOther || !allowed(name, info.isDirectory)) continue
            if (!info.isDirectory && (!info.isRegularFile || info.size() > FileMutationEngine.MAX_BYTES)) continue
            entries.add(Entry(base.file.resolve(name), prefix + name, info.isDirectory))
        }
        verify(parent)
        return entries.sortedWith(compareByDescending<Entry> { it.directory }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.name }.thenBy { it.file.name })
    }

    internal fun parentKey(file: File): Any {
        val parent = readFolder(file.parentFile ?: throw IOException("缺少父目录"))
        val previous = displayed
        if (previous != null && previous.target.path == parent.target.path && previous.key != parent.key)
            throw EditorDocumentConflict("目录已改变，请先刷新列表")
        return parent.key
    }

    /** The mobile snapshot also rejects case-only aliases on case-sensitive volumes. */
    internal fun available(child: Target): Any {
        val key = parentKey(child.file)
        val entries = children(child.path.parent)
        val folded = child.file.name.lowercase(Locale.ROOT)
        if (entries.any { it.fileName.toString().lowercase(Locale.ROOT) == folded } ||
            !Files.notExists(child.path, NOFOLLOW_LINKS))
            throw EditorDocumentConflict("名称已占用或不可用")
        if (entries.size == MAX_CHILDREN) throw IOException("该目录已达 $MAX_CHILDREN 项上限")
        if (key != parentKey(child.file)) throw EditorDocumentConflict("目标目录已改变")
        return key
    }

    private fun child(parent: File, name: String, directory: Boolean): Target {
        require(allowed(name, directory)) { "请输入有效的单个名称，不能使用保留路径或不支持的扩展名" }
        val child = target(parent.resolve(name), directory)
        available(child)
        return child
    }

    fun newFile(folder: File, name: String): File = child(folder, name, directory = false).file

    fun createDirectory(folder: File, name: String): File {
        val token = FileMutationEngine.tryAcquire("native-editor-folder", scope)
        if (token.isEmpty()) throw IOException("文件操作进行中，请稍后重试")
        try {
            val child = child(folder, name, directory = true)
            Files.createDirectory(child.path)
            readFolder(child.file)
            return child.file
        } finally { FileMutationEngine.release(token) }
    }

    companion object {
        internal const val MAX_CHILDREN = 1024
        /** Charge all entries before filtering, including hidden files and unsupported formats. */
        internal fun boundedChildren(stream: Iterable<Path>): List<Path> {
            val result = mutableListOf<Path>()
            for (child in stream) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("已取消读取目录")
                if (result.size >= MAX_CHILDREN) throw IOException("单个目录超过 $MAX_CHILDREN 项，请缩小范围")
                result.add(child)
            }
            return result
        }

        private const val MAX_PATH = 1024
        private const val MAX_DEPTH = 64
        private val plainNames = setOf("readme", "license", "notice", "changelog", "makefile", "dockerfile")
        private val source = setOf(
            "lua", "aly", "json", "jsonc", "md", "markdown", "txt", "properties", "ini", "cfg", "toml",
            "yaml", "yml", "xml", "svg", "html", "htm", "java", "kt", "kts", "gradle", "groovy", "js",
            "ts", "css", "c", "h", "cpp", "hpp", "sh", "bat", "py", "rs", "go", "jsx", "tsx", "sql", "csv"
        )

        fun allowedPath(relative: String, directory: Boolean = false): Boolean {
            if (relative.length !in 1..MAX_PATH) return false
            val parts = relative.split('/')
            return parts.size <= MAX_DEPTH &&
                parts.indices.all { index -> allowed(parts[index], directory || index != parts.lastIndex) }
        }

        fun allowed(name: String, directory: Boolean): Boolean {
            if (!ProjectEntryNames.valid(name) || name.toByteArray().size > 255 ||
                ProjectEntryNames.ignored(name, directory)) return false
            if (directory) return true
            val key = name.lowercase(Locale.ROOT)
            return key in plainNames || key.substringAfterLast('.', "") in source
        }
    }
}
