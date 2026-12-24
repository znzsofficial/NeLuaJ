package com.nekolaska.home

import com.nekolaska.config.ProjectLibraries
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ResourceArchive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/** One bounded scan. Never open ignored credentials, histories, caches or build outputs. */
internal class ProjectInventory(
    private val directory: AuthorizedProjectDirectory,
    private val legacy: Boolean = false,
    private val active: () -> Unit = {}
) {
    var skipped = 0
        private set

    fun read(accept: ((String, ByteArray, String) -> Unit)? = null): Map<String, String> =
        scan(null, accept)

    /** Capture empty directories as well. Destructive actions cannot silently skip private files. */
    fun exact(entries: MutableMap<String, Any>): Map<String, String> =
        scan(entries) { name, bytes, _ -> ProjectContent.check(name, bytes) }

    private fun scan(identities: MutableMap<String, Any>?,
                     accept: ((String, ByteArray, String) -> Unit)?): Map<String, String> {
        skipped = 0
        directory.requireActive()
        val root = directory.root
        val directories = ArrayDeque<Path>()
        val names = hashSetOf<String>()
        val files = sortedMapOf<String, Pair<Path, Int>>()
        val budget = ProjectFileBudget(legacy)
        directories.add(root)
        var entries = 0
        while (directories.isNotEmpty()) {
            active()
            val folder = directories.removeFirst()
            FileMutationEngine.rejectLinks(folder)
            Files.newDirectoryStream(folder).use { stream ->
                for (child in stream) {
                    active()
                    require(++entries <= ApplicationModules.MAX_ENTRIES) { "工程目录超过扫描上限" }
                    val relative = root.relativize(child).joinToString("/")
                    val key = relative.lowercase(Locale.ROOT)
                    require(!legacy || key != "nelua.json") {
                        if (relative == "nelua.json") "已有 nelua.json，请直接打开工程并检查配置"
                        else "$relative 与 nelua.json 大小写冲突，请先整理配置文件"
                    }
                    val attributes = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    require(!attributes.isSymbolicLink && !attributes.isOther &&
                        (attributes.isRegularFile || attributes.isDirectory)) { "工程含链接或特殊文件：$relative" }
                    val name = child.fileName.toString()
                    if (ProjectEntryNames.ignored(name, attributes.isDirectory)) {
                        require(identities == null) { "含私有、密钥或临时路径，请先找回工程处理：$relative" }
                        skipped++
                        continue
                    }
                    require(relative.length <= 240 && ProjectTree.validName(name) && names.add(key)) {
                        "路径无效或存在大小写冲突：$relative"
                    }
                    if (identities != null) identities[relative] = attributes.fileKey() ?: attributes.creationTime()
                    if (attributes.isDirectory) directories.add(child) else {
                        budget.admit(relative, attributes.size())
                        files[relative] = child to attributes.size().toInt()
                    }
                }
            }
        }
        if (legacy) require("init.lua" in files && "main.lua" in files) { "旧工程需要根目录的 init.lua 和 main.lua 源文件" }
        else require("nelua.json" in files && "main.lua" in files) { "NeLua 工程缺少 main.lua 或 nelua.json" }
        val versions = linkedMapOf<String, String>()
        for ((name, file) in files) {
            active()
            val (path, limit) = file
            val snapshot = FileMutationEngine.inspect(path.toString(), directory, limit, allowDirectory = false)
            val bytes = requireNotNull(snapshot.bytes) { "文件已改变，请重新预览：$name" }
            require(bytes.size == limit) { "文件已改变，请重新预览：$name" }
            versions[name] = snapshot.version
            accept?.invoke(name, bytes, snapshot.version)
        }
        directory.requireActive()
        return versions
    }
}

/** The same limits apply before opening a local file and before inflating an archive member. */
internal class ProjectFileBudget(private val legacy: Boolean = false) {
    // Storage and backup never tokenize source. Keep the same overall extraction
    // bound as ProjectTree, even for data tables stored as Lua files.
    private var remaining = ApplicationModules.MAX_BYTES + RunSnapshot.TOTAL_ASSETS
    private var resourceBytes = RunSnapshot.TOTAL_ASSETS
    private var modules = 0
    private var resources = if (legacy) 1 else 0 // Reserve the generated nelua.json in migration copies.
    private var libraryBytes = RunSnapshot.LIBRARY_TOTAL
    private var libraries = 0
    private var javaBytes = RunSnapshot.TOTAL_JAVA
    private var javaFiles = 0
    private var androidBytes = RunSnapshot.ANDROID_RESOURCE_TOTAL
    private var androidFiles = 0

    fun admit(name: String, size: Long) {
        if (!legacy && RunSnapshot.androidResource(name)) {
            require(++androidFiles <= RunSnapshot.ANDROID_RESOURCES &&
                size in 1L..minOf(androidBytes, RunSnapshot.ANDROID_RESOURCE_LIMIT).toLong()) {
                "Android 资源超过数量或大小限制：$name"
            }
            androidBytes -= size.toInt()
            return
        }
        if (!legacy && RunSnapshot.library(name)) {
            require(++libraries <= RunSnapshot.LIBRARIES &&
                size in 1L..minOf(libraryBytes, RunSnapshot.LIBRARY_LIMIT).toLong()) {
                "本地库超过数量或大小限制：$name"
            }
            libraryBytes -= size.toInt()
            return
        }
        // Use the dedicated Java allocation first. Source files that do not fit
        // are still eligible for the original passive backup allowance below.
        if (!legacy && RunSnapshot.javaSource(name) && javaFiles < RunSnapshot.JAVA_FILES &&
            size in 0L..minOf(javaBytes, RunSnapshot.JAVA_FILE_BYTES).toLong()) {
            javaFiles++
            javaBytes -= size.toInt()
            return
        }
        require(size in 0L..minOf(remaining, RunSnapshot.ASSET_BYTES).toLong()) {
            "工程文件超过复制上限（单文件 4 MiB，合计 18 MiB）：$name"
        }
        remaining -= size.toInt()
        if (name.startsWith("assets/")) {
            require(RunSnapshot.asset(name) && !name.equals("assets/" + ResourceArchive.NAME, true)) {
                "与新运行时资源路径冲突：$name"
            }
        }
        if (name.endsWith(".lua", ignoreCase = true)) {
            require(++modules <= ApplicationModules.MAX_MODULES) { "Lua 模块超过 128 个" }
            if (legacy && name == "init.lua") require(size <= LuaLexer.MAX_BYTES) { "旧配置过大，无法安全检查 init.lua" }
        } else {
            require(++resources <= RunSnapshot.ASSETS) { "资源和附属文件过多" }
            val max = if (name == "nelua.json") 65536 else RunSnapshot.ASSET_BYTES
            require(size >= 0L && size <= minOf(resourceBytes, max)) { "资源超过限制：$name" }
            resourceBytes -= size.toInt()
        }
    }
}

/** Inspect data only. Migration retains its stricter policy on unknown binary formats and key hints. */
internal object ProjectContent {
    private val chunks = setOf("luac", "lc", "ljbc")
    private val executable = setOf("dex", "odex", "jar", "aar", "class", "so", "dll", "exe", "apk", "aab")
    private val signatures = listOf("\u007fELF", "dex\n", "PK\u0003\u0004",
        "\u00ca\u00fe\u00ba\u00be", "\u00fe\u00ed\u00fe\u00ed")
    private val media = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "avif", "ttf", "otf",
        "woff", "woff2", "mp3", "wav", "ogg", "mp4", "webm", "m4a", "aac")
    private val privateKey = Regex("""(?i)-----(BEGIN|END) (?:[A-Z0-9 ]{1,32} )?PRIVATE KEY-----""")
    private val payload = Regex("""[A-Za-z0-9+/]{32,}""")

    // Reject a binary chunk even if the file was renamed to a media extension.
    // Allow for a UTF-8 BOM or an interpreter line before the signature.
    fun luaBytecode(bytes: ByteArray): Boolean {
        var at = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() &&
            bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0
        if (bytes.getOrNull(at) == '#'.code.toByte()) {
            while (at < bytes.size && bytes[at] != 10.toByte() && bytes[at] != 13.toByte()) at++
            while (at < bytes.size && (bytes[at] == 10.toByte() || bytes[at] == 13.toByte())) at++
        }
        return bytes.getOrNull(at) == 27.toByte() && bytes.getOrNull(at + 1) == 'L'.code.toByte() &&
            (bytes.getOrNull(at + 2) == 'J'.code.toByte() ||
                bytes.getOrNull(at + 2) == 'u'.code.toByte() && bytes.getOrNull(at + 3) == 'a'.code.toByte())
    }

    fun check(name: String, bytes: ByteArray, legacy: Boolean = false): String? {
        if (!legacy && RunSnapshot.library(name)) {
            // Only the compiler's strict class/resource reader can exempt an archive
            // from the ordinary ban on binary project content.
            ProjectLibraries.read(mapOf(name to bytes)) { Thread.currentThread().isInterrupted }
            return null
        }
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        require(!luaBytecode(bytes) && extension !in chunks) {
            "发现旧字节码：$name。请使用 Legacy 打开原工程，找回 Lua 源码后再迁移"
        }
        val header = String(bytes, 0, minOf(8, bytes.size), Charsets.ISO_8859_1)
        require(extension !in executable && signatures.none { header.startsWith(it) }) {
            "含旧字节码或二进制程序，请先找回源码：$name"
        }
        if (legacy && extension in media) {
            require(!header.startsWith("-----BEG")) { "疑似密钥文件，请先移出工程：$name" }
            return null
        }
        val text = if (legacy || EditorDocumentTree.allowed(name.substringAfterLast('/'), false)) {
            val decoded = FileMutationEngine.decodeUtf8(bytes)
            require(decoded != null && '\u0000' !in decoded && !decoded.startsWith('\u001b') &&
                !decoded.startsWith("\ufeff\u001b")) { "需可读的 UTF-8 源文件：$name" }
            decoded
        } else null
        // Ordinary binary resources should not require a second multi-megabyte string.
        if (text == null && !hasDelimiter(bytes)) return null
        val sample = text ?: String(bytes, Charsets.ISO_8859_1)
        var start = -1
        for (marker in privateKey.findAll(sample)) {
            if (marker.groupValues[1].equals("BEGIN", true)) {
                require(!legacy) { "疑似含私钥，请先移出工程：$name" }
                start = marker.range.last + 1
            } else if (start >= 0) {
                require(!payload.containsMatchIn(sample.substring(start, marker.range.first))) {
                    "疑似含私钥，请先移出工程：$name"
                }
                start = -1
            }
        }
        return text
    }

    private fun hasDelimiter(bytes: ByteArray): Boolean {
        var hyphens = 0
        for (byte in bytes) {
            hyphens = if (byte == '-'.code.toByte()) hyphens + 1 else 0
            if (hyphens == 5) return true
        }
        return false
    }
}
