package com.nekolaska.io

import com.androlua.LuaUtil
import com.nekolaska.ktx.toLuaValue
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.progress.ProgressMonitor
import org.luaj.LuaFunction
import org.luaj.LuaTable
import org.luaj.lib.jse.JsePlatform
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.concurrent.thread
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readAttributes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.streams.asSequence
import kotlin.streams.toList as toKotlinList

object LuaFileUtil {
    fun create(path: String, content: String) {
        if (!replaceText(path, content)) {
            throw java.io.IOException("Failed to create $path")
        }
    }

    fun write(path: String, content: String): Boolean {
        return write(path, content, File(path))
    }

    /** 只覆盖已经存在的文件。不存在时返回 false，避免把一次失败的保存写成新文件。 */
    fun write(path: String, content: String, file: File): Boolean {
        if (!file.isFile) return false
        return replaceText(path, content)
    }

    /**
     * 写入文件；不存在则创建（含父目录）。
     * 内容和复制都先落到同目录临时文件，完成后再替换，避免写到一半把原文件截断。
     */
    fun writeOrCreate(path: String, content: String): Boolean = replaceText(path, content)

    /** 同一目录 fsync 后原子替换。 */
    fun replaceText(path: String, content: String): Boolean = AtomicFile.replaceText(path, content)

    fun read(path: String): String {
        return try {
            Paths.get(path).readText()
        } catch (_: Exception) {
            ""
        }
    }

    fun remove(path: String): Boolean {
        return try {
            Files.delete(Paths.get(path))
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 递归删除文件或目录。路径不存在视为已成功。
     * 子项列举失败，或任一子项删不掉时返回 false，且不会假装父目录已经删掉。
     */
    fun removeTree(path: String): Boolean {
        return try {
            val root = Paths.get(path)
            // 无法访问和不存在不同；悬空链接本身也还是一个目录项。
            if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return true
            // 用 Kotlin 的 Stream.toList()，不要用同名的 Java 成员：
            // 成员方法优先于扩展，直接写 toList() 会编成 API 34 才有的 Stream.toList()。
            val ordered = Files.walk(root).use { it.toKotlinList() }.sortedByDescending { it.nameCount }
            for (child in ordered) Files.deleteIfExists(child)
            Files.notExists(root, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            false
        }
    }

    /** 手动粘贴：只在现有目录内创建新条目。返回 ok / exists / incomplete / failed。 */
    fun copyNewChild(src: String, directory: String, name: String): String {
        val created = linkedMapOf<Path, Any?>()
        fun record(path: Path) {
            created[path] = null
            created[path] = entryAttributes(path).fileKey()
        }

        return try {
            val source = pasteSource(src) ?: return "failed"
            val target = pasteTarget(directory, name) ?: return "failed"
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return "exists"
            if (isSameOrInside(source, target)) return "failed"

            // Android 的 Files.move 会先检查目标再 rename。这里用独占创建，
            // 防止在检查与实际创建之间出现的同名条目被覆盖。
            Files.walk(source).use { stream ->
                stream.forEachOrdered { child ->
                    val out = target.resolve(source.relativize(child))
                    val attrs = entryAttributes(child)
                    when {
                        attrs.isDirectory -> {
                            Files.createDirectory(out)
                            record(out)
                        }
                        attrs.isSymbolicLink -> {
                            Files.createSymbolicLink(out, Files.readSymbolicLink(child))
                            record(out)
                        }
                        attrs.isRegularFile -> {
                            Files.newInputStream(child, LinkOption.NOFOLLOW_LINKS).use { input ->
                                FileChannel.open(out, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                                    record(out)
                                    input.copyTo(Channels.newOutputStream(output))
                                    if (child == source) output.force(true)
                                }
                            }
                        }
                        else -> throw IOException("Unsupported file type: $child")
                    }
                }
            }
            "ok"
        } catch (error: Exception) {
            if (created.isEmpty()) return if (error is FileAlreadyExistsException) "exists" else "failed"
            // 只清理本次创建且仍能确认归属的条目，不递归清理已对外可见的目录。
            for ((path, key) in created.entries.toList().asReversed()) {
                try {
                    if (key != null && path.parent.toRealPath() == path.parent && entryAttributes(path).fileKey() == key) {
                        Files.deleteIfExists(path)
                    }
                } catch (_: Exception) { }
            }
            if (Files.notExists(created.keys.first(), LinkOption.NOFOLLOW_LINKS)) "failed" else "incomplete"
        }
    }

    /** 只删除已由目标副本覆盖的源。上次只删掉部分子项时，核对仍存在的子项即可继续。 */
    fun removeCopiedTree(src: String, directory: String, name: String): Boolean {
        return try {
            val source = pasteSource(src) ?: return false
            val target = pasteTarget(directory, name) ?: return false
            // The parents are already resolved. Compare entries here, not symlink referents.
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS) || target.startsWith(source)) return false
            if (Files.notExists(source, LinkOption.NOFOLLOW_LINKS)) return true

            val entries = Files.walk(source).use { it.toKotlinList() }.map { entry ->
                val destination = target.resolve(source.relativize(entry))
                val original = entryAttributes(entry)
                val copy = entryAttributes(destination)
                if (!matchesCopy(entry, destination, original, copy)) return false
                VerifiedCopy(entry, destination, original, copy)
            }
            // Never delete an unverified child added after the walk. Recheck each entry close
            // to removal; outside writers are not part of an atomic filesystem transaction.
            for (entry in entries.asReversed()) {
                if (!stillMatches(entry.target, entry.copy) || !stillMatches(entry.source, entry.original)) return false
                Files.deleteIfExists(entry.source)
            }
            Files.notExists(source, LinkOption.NOFOLLOW_LINKS) && Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            false
        }
    }

    private fun pasteSource(value: String): Path? {
        val path = Paths.get(value)
        val leaf = path.fileName ?: return null
        if (!path.isAbsolute || leaf.toString() == "." || leaf.toString() == "..") return null
        return path.parent.toRealPath().resolve(leaf)
    }

    private fun pasteTarget(directory: String, name: String): Path? {
        val parent = Paths.get(directory)
        val leaf = Paths.get(name)
        if (!parent.isAbsolute || leaf.parent != null || leaf.root != null || name.isEmpty() ||
            name == "." || name == ".." || leaf.toString() != name) return null
        val realParent = parent.toRealPath()
        if (!Files.isDirectory(realParent, LinkOption.NOFOLLOW_LINKS)) return null
        return realParent.resolve(leaf)
    }

    private fun entryAttributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

    private data class VerifiedCopy(
        val source: Path,
        val target: Path,
        val original: BasicFileAttributes,
        val copy: BasicFileAttributes,
    )

    private fun stillMatches(path: Path, expected: BasicFileAttributes): Boolean {
        if (path.parent.toRealPath() != path.parent) return false
        val actual = entryAttributes(path)
        if (actual.fileKey() != expected.fileKey()) return false
        if (expected.isDirectory) return actual.isDirectory
        return actual.isRegularFile == expected.isRegularFile && actual.isSymbolicLink == expected.isSymbolicLink &&
            actual.size() == expected.size() && actual.lastModifiedTime() == expected.lastModifiedTime()
    }

    private fun matchesCopy(source: Path, target: Path, from: BasicFileAttributes, to: BasicFileAttributes): Boolean {
        return when {
            from.isDirectory -> to.isDirectory
            from.isSymbolicLink -> to.isSymbolicLink && Files.readSymbolicLink(source) == Files.readSymbolicLink(target)
            from.isRegularFile -> to.isRegularFile && from.size() == to.size() && sameBytes(source, target, from.size())
            else -> false
        }
    }

    private fun sameBytes(source: Path, target: Path, size: Long): Boolean {
        DataInputStream(Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)).use { from ->
            DataInputStream(Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)).use { to ->
                val left = ByteArray(DEFAULT_BUFFER_SIZE)
                val right = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = size
                while (remaining > 0) {
                    val count = minOf(remaining, left.size.toLong()).toInt()
                    from.readFully(left, 0, count)
                    to.readFully(right, 0, count)
                    if (!left.contentEquals(right)) return false
                    remaining -= count
                }
                return from.read() == -1 && to.read() == -1
            }
        }
    }

    /** 复制单个文件。目标父目录不存在时创建。源不是文件、或源和目标是同一路径时返回 false。 */
    fun copyFile(src: String, dest: String): Boolean {
        return try {
            val input = Paths.get(src)
            if (!input.isRegularFile()) return false
            val output = Paths.get(dest)
            if (samePath(input, output)) return false
            AtomicFile.copyReplacing(input, output)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 递归复制文件或目录，不删除源。
     * 目标落在源目录内部时拒绝，避免复制到自己里面无限递归。
     */
    fun copyTree(src: String, dest: String): Boolean {
        return try {
            val source = Paths.get(src)
            if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return false
            val target = Paths.get(dest)
            // 用真实路径比较。只看绝对路径时，/sdcard 和 /storage/emulated/0 对不上，
            // 复制到自己内部的检查会漏掉。
            if (isSameOrInside(source, target)) return false
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                return copyInto(source, target)
            }
            val parent = target.parent ?: return false
            Files.createDirectories(parent)
            val staging = Files.createTempDirectory(parent, ".copy-")
            try {
                if (!copyInto(source, staging)) {
                    removeTree(staging.toString())
                    return false
                }
                try {
                    Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staging, target)
                }
                true
            } catch (failure: Exception) {
                removeTree(staging.toString())
                throw failure
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun copyInto(source: Path, target: Path): Boolean {
        return try {
            Files.walk(source).use { stream ->
                stream.asSequence().forEach { child ->
                    val out = target.resolve(source.relativize(child))
                    // walk 默认不进入符号链接。isDirectory() 却会跟着链接走，
                    // 指向目录的链接会被建成一个空目录。这里两边都不跟随。
                    if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                        out.createDirectories()
                    } else {
                        out.parent?.createDirectories()
                        Files.copy(
                            child,
                            out,
                            StandardCopyOption.REPLACE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS
                        )
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun samePath(a: Path, b: Path): Boolean {
        val left = canonical(a) ?: return true
        val right = canonical(b) ?: return true
        return left == right
    }

    /** 目标就是源，或落在源里面。解析不了真实路径时视为不安全，调用方应拒绝复制。 */
    private fun isSameOrInside(parent: Path, child: Path): Boolean {
        val base = canonical(parent) ?: return true
        val other = canonical(child) ?: return true
        return other == base || other.startsWith(base)
    }

    /**
     * 已存在的前缀用 toRealPath() 展开符号链接，后面尚未创建的部分再接回去。
     * 这样「目标还不存在」时也能和源的真实路径比较。
     */
    private fun canonical(path: Path): Path? {
        // 不能先 normalize()。link/.. 会被词法直接折掉，和内核「先跟链接再处理 ..」不一致，
        // 复制进自身的检查就能被绕开。
        val absolute = path.toAbsolutePath()
        val pending = ArrayList<String>()
        var current = absolute
        while (true) {
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                val real = try {
                    current.toRealPath()
                } catch (_: Exception) {
                    // 悬空链接本身还在。后面没有剩余路径时，它的位置就是这个目录项。
                    // 后面还有 .. 或其他分量时，无法证明落点，交给调用方拒绝。
                    if (pending.isNotEmpty()) return null
                    current.toAbsolutePath()
                }
                var resolved = real
                for (name in pending.asReversed()) {
                    resolved = resolved.resolve(name)
                }
                return resolved.normalize()
            }
            val name = current.fileName?.toString() ?: return null
            pending.add(name)
            current = current.parent ?: return null
        }
    }

    fun rename(oldPath: String, newPath: String): Boolean {
        return try {
            val source = Paths.get(oldPath)
            val target = Paths.get(newPath)
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return false
            if (target.parent == null || !Files.isDirectory(target.parent)) return false
            moveReplacing(source, target)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 父目录下的直接子路径。只接受单级名字，拒绝空、`.`、`..` 和分隔符。
     * 结果若不是 parent 的直接子项则返回 null。不创建任何目录。
     */
    fun child(parent: String, name: String): String? {
        val leaf = leafName(name) ?: return null
        if (parent.isBlank()) return null
        val base = Paths.get(parent).toAbsolutePath().normalize()
        val resolved = base.resolve(leaf).normalize()
        if (resolved.parent != base) return null
        return resolved.toString()
    }

    /** 在已存在的父目录里改名。不创建父目录。返回 ok / same / exists / bad_name / failed。 */
    fun renameWithin(source: String, newName: String): String {
        val leaf = leafName(newName) ?: return "bad_name"
        val from = Paths.get(source).toAbsolutePath().normalize()
        val parent = from.parent ?: return "failed"
        val to = parent.resolve(leaf).normalize()
        if (to.parent != parent) return "bad_name"
        if (from == to) return "same"
        if (!Files.exists(from, LinkOption.NOFOLLOW_LINKS)) return "failed"
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) return "exists"
        return if (rename(from.toString(), to.toString())) "ok" else "failed"
    }

    /** 在已存在的父目录里新建一级目录。不创建父目录。返回 ok / exists / bad_name / failed。 */
    fun mkdirChild(parent: String, name: String): String {
        val path = directChild(parent, name) ?: return "bad_name"
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return "exists"
        if (!Files.isDirectory(path.parent)) return "failed"
        return try {
            Files.createDirectory(path)
            "ok"
        } catch (_: Exception) {
            "failed"
        }
    }

    /** 在已存在的父目录里新建文件。不创建父目录。返回 ok / exists / bad_name / failed。 */
    @JvmOverloads
    fun createChild(parent: String, name: String, content: String = ""): String {
        val path = directChild(parent, name) ?: return "bad_name"
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return "exists"
        if (!Files.isDirectory(path.parent)) return "failed"
        return if (replaceText(path.toString(), content) && Files.isRegularFile(path)) "ok" else "failed"
    }

    private fun directChild(parent: String, name: String): Path? {
        val text = child(parent, name) ?: return null
        return Paths.get(text)
    }

    /** nio 会把分隔符和 .. 当成路径分量，所以单级文件名要先拒绝。空白不是路径语法，仍要 trim。 */
    private fun leafName(raw: String): String? {
        val name = raw.trim()
        if (name.isEmpty() || name == "." || name == "..") return null
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\u0000') >= 0) return null
        return name
    }

    private fun moveReplacing(source: Path, target: Path): Boolean {
        return try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target)
            true
        }
    }

    fun checkDirectory(path: String) {
        val p = Paths.get(path)
        if (!p.exists()) p.createDirectories()
    }

    fun extract(zipPath: String, outPath: String) {
        thread {
            ZipFile(zipPath).extractAll(outPath)
        }
    }

    fun extract(inFile: File, targetDir: File, callback: LuaFunction) {
        require(inFile.exists() && inFile.isFile) { "Invalid zip file: ${inFile.absolutePath}" }
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IllegalArgumentException("Failed to create target directory: ${targetDir.absolutePath}")
        }

        try {
            val zipFile = ZipFile(inFile)
            val totalSize = inFile.length() // ZIP 文件总大小
            val monitor = zipFile.progressMonitor

            zipFile.isRunInThread = true // 允许异步执行
            zipFile.extractAll(targetDir.absolutePath)

            thread {
                while (monitor.state != ProgressMonitor.State.READY) {
                    callback.call(monitor.workCompleted.toLuaValue(), totalSize.toLuaValue())
                    Thread.sleep(100) // 避免 CPU 负担过重
                }
                // 解压完成，确保回调 100% 进度
                callback.call(totalSize.toLuaValue(), totalSize.toLuaValue())
            }
        } catch (e: Exception) {
            throw RuntimeException("Failed to unzip file: ${e.message}", e)
        }
    }

    fun compress(srcFolderPath: String, destZipFilePath: String, fileName: String) {
        LuaUtil.zip(srcFolderPath, destZipFilePath, fileName)
    }

    fun loadLua(path: String) = JsePlatform.standardGlobals().apply {
        loadfile(path).call()
    } as LuaTable

    fun moveDirectory(src: String, dest: String): Boolean {
        if (!copyTree(src, dest)) return false
        return removeTree(src)
    }

    fun isEmpty(path: String): Boolean {
        val p = Paths.get(path)
        if (!p.isDirectory()) return false
        return try {
            // 不要在 forEachDirectoryEntry 里 return：那是内联 lambda 的非局部返回，
            // 读目录失败时也会直接把异常抛出去。
            Files.newDirectoryStream(p).use { stream -> !stream.iterator().hasNext() }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 目录条目元信息：一次返回 name/isDir/mtime/size。
     * Lua 侧拿到的直接是 LuaTable 数组，免去逐项构造 File 对象与多次 JNI 往返。
     */
    fun listMeta(path: String): LuaTable {
        val result = LuaTable()
        val dir = Paths.get(path)
        if (!Files.isDirectory(dir)) return result
        Files.newDirectoryStream(dir).use { stream ->
            var index = 1
            for (child in stream) {
                try {
                    val attrs = child.readAttributes<BasicFileAttributes>()
                    val entry = LuaTable()
                    entry.set("name", child.fileName.toString().toLuaValue())
                    entry.set("isDir", attrs.isDirectory.toLuaValue())
                    entry.set("mtime", attrs.lastModifiedTime().toMillis().toLuaValue())
                    entry.set("size", attrs.size().toLuaValue())
                    result.set(index, entry)
                    index++
                } catch (_: Exception) {
                    // 单个条目读属性失败时跳过，不让整次列举失败
                }
            }
        }
        return result
    }

    /** 只列子目录名，按最近修改优先。 */
    fun listDirs(path: String): LuaTable {
        val result = LuaTable()
        val dir = Paths.get(path)
        if (!Files.isDirectory(dir)) return result
        val dirs = Files.newDirectoryStream(dir).use { stream ->
            stream.filter { it.isDirectory() }
                .sortedByDescending { it.getLastModifiedTime().toMillis() }
                .toList()
        }
        var index = 1
        for (child in dirs) {
            result.set(index, child.fileName.toString().toLuaValue())
            index++
        }
        return result
    }

    /** 最近修改时间（毫秒）；不存在返回 0。 */
    fun lastModified(path: String): Long {
        val p = Paths.get(path)
        if (!p.exists()) return 0L
        return try {
            p.getLastModifiedTime().toMillis()
        } catch (_: Exception) {
            0L
        }
    }

    private val SKIP_DIRS = setOf(
        ".git", ".svn", ".hg", ".idea", ".gradle", "build", "dist",
        "target", "node_modules", "bin", "obj", ".cxx"
    )

    /**
     * 递归列出目录树，返回相对路径数组（目录带 / 后缀，逐层按名称排序）。
     * [filter] 为空白时不过滤；跳过版本控制与构建目录。
     */
    fun listTree(path: String, filter: String?, maxItems: Int, maxDepth: Int): LuaTable {
        val result = LuaTable()
        val root = Paths.get(path)
        if (!root.isDirectory()) return result
        val flt = (filter ?: "").trim()
        var count = 0

        fun walk(dir: Path, prefix: String, depth: Int) {
            if (count >= maxItems || depth > maxDepth) return
            val entries = Files.newDirectoryStream(dir).use { it.toList() }
                .sortedBy { it.fileName.toString() }
            for (child in entries) {
                if (count >= maxItems) return
                val name = child.fileName.toString()
                val isDir = child.isDirectory()
                val rel = prefix + name + (if (isDir) "/" else "")
                if (flt.isEmpty() || rel.contains(flt) || name.contains(flt)) {
                    count++
                    result.set(count, rel.toLuaValue())
                }
                if (isDir && name !in SKIP_DIRS) {
                    walk(child, rel, depth + 1)
                }
            }
        }
        walk(root, "", 0)
        return result
    }

    /**
     * 在目录树内做文本搜索（子串匹配，非正则）。
     * 返回 { matches = { "路径:行号: 内容" }, scanned = 已扫描文件数 }。
     * 跳过版本控制与构建目录、超过 [maxFileKB] 的文件与二进制文件（NUL 检测）。
     */
    fun searchInFiles(
        root: String,
        pattern: String,
        ignoreCase: Boolean,
        maxResults: Int,
        maxFileKB: Int
    ): LuaTable {
        val result = LuaTable()
        val matches = LuaTable()
        result.set("matches", matches)
        result.set("scanned", 0.toLuaValue())
        val rootDir = Paths.get(root)
        if (pattern.isEmpty() || !rootDir.isDirectory()) return result
        var scanned = 0
        var found = 0
        val maxBytes = maxFileKB.coerceAtLeast(1) * 1024L
        val maxScanFiles = 2000
        val maxDepth = 8

        fun walk(dir: Path, depth: Int) {
            if (found >= maxResults || scanned >= maxScanFiles || depth > maxDepth) return
            val entries = Files.newDirectoryStream(dir).use { it.toList() }
                .sortedBy { it.fileName.toString() }
            for (child in entries) {
                if (found >= maxResults || scanned >= maxScanFiles) return
                val name = child.fileName.toString()
                if (child.isDirectory()) {
                    if (name !in SKIP_DIRS) walk(child, depth + 1)
                    continue
                }
                scanned++
                val length = child.fileSize()
                if (length !in 1..maxBytes) continue
                try {
                    val bytes = Files.readAllBytes(child)
                    // 二进制嗅探：含 NUL 跳过（与原 Lua 实现一致）
                    if (bytes.any { it == 0.toByte() }) continue
                    val content = String(bytes, Charsets.UTF_8)
                    content.lineSequence().forEachIndexed { index, line ->
                        if (found >= maxResults) return
                        if (line.contains(pattern, ignoreCase)) {
                            found++
                            matches.set(
                                found,
                                (child.toAbsolutePath()
                                    .toString() + ":" + (index + 1) + ": " + line).toLuaValue()
                            )
                            if (found >= maxResults) return
                        }
                    }
                } catch (_: Exception) {
                    // 单个文件读取/解码失败不影响整体搜索
                }
            }
        }
        walk(rootDir, 0)
        result.set("matches", matches)
        result.set("scanned", scanned.toLuaValue())
        return result
    }
}
