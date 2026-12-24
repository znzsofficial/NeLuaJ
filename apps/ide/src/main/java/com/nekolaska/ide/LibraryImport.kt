package com.nekolaska.ide

import com.nekolaska.config.ProjectLibraries
import com.nekolaska.editor.MavenLock
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.CancellationException

/** A project-bound import, serialized with the editor and other file mutations.
 * Validate the complete library set without loading its classes or touching the config. */
internal class LibraryImport(root: File) {
    private val scope = AuthorizedProjectDirectory(root.path)
    private val libs = scope.root.resolve("libs")

    companion object {
        fun validName(name: String) = name.length <= 255 && ProjectEntryNames.valid(name) &&
            name.toByteArray().size <= 255 && ProjectLibraries.path("libs/$name")

        fun read(input: InputStream, active: () -> Unit = {}): ByteArray {
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(32 * 1024)
            while (true) {
                active()
                val n = input.read(chunk)
                if (n < 0) break
                require(n > 0 && out.size() + n <= RunSnapshot.LIBRARY_LIMIT) { "依赖读取失败或超过 4 MiB" }
                out.write(chunk, 0, n)
            }
            require(out.size() > 0) { "依赖文件为空" }
            return out.toByteArray()
        }
    }

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw CancellationException()
        scope.requireActive()
    }

    private fun key(path: Path, directory: Boolean): Any {
        FileMutationEngine.rejectLinks(path)
        val info = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(if (directory) info.isDirectory else info.isRegularFile) { "依赖路径不可用" }
        return info.fileKey() ?: info.creationTime()
    }

    private fun directory(): Any? {
        active()
        var entries = 0
        var found: Any? = null
        Files.newDirectoryStream(scope.root).use { children ->
            for (child in children) {
                require(++entries <= ApplicationModules.MAX_ENTRIES) { "工程根目录条目过多" }
                if (!child.fileName.toString().equals("libs", ignoreCase = true)) continue
                require(child.fileName.toString() == "libs") { "依赖目录必须使用小写 libs" }
                found = key(child, true)
            }
        }
        return found
    }

    fun add(name: String, bytes: ByteArray): File {
        return install(mapOf("libs/$name" to bytes), emptyMap()) {}.single()
    }

    fun addMaven(files: Map<String, ByteArray>, lockName: String, lockBytes: ByteArray,
                 beforePublish: (String) -> Unit = {}): List<File> {
        val path = "libs/$lockName"
        require(MavenLock.isPath(path) && lockBytes.size in 1..MavenLock.LIMIT) { "依赖锁文件无效" }
        return install(files, mapOf(path to lockBytes), beforePublish)
    }

    private fun install(files: Map<String, ByteArray>, requested: Map<String, ByteArray>,
                        beforePublish: (String) -> Unit): List<File> {
        require(files.size in 1..RunSnapshot.LIBRARIES && files.all { (name, bytes) ->
            name.startsWith("libs/") && validName(name.removePrefix("libs/")) &&
                bytes.size in 1..RunSnapshot.LIBRARY_LIMIT
        }) { "本地依赖名称、数量或大小无效" }
        val pending = (files.toSortedMap() + requested).toMutableMap()
        val names = pending.keys.associateBy { it.lowercase() }.toMutableMap()
        require(names.size == pending.size) { "本地依赖文件名大小写冲突" }
        if (requested.isNotEmpty()) require(MavenLock.verify(requested, files).keys == files.keys) {
            "依赖文件与锁定清单不一致"
        }
        val token = FileMutationEngine.tryAcquire("native-library", scope)
        check(token.isNotEmpty()) { "有其他文件操作正在进行，请稍后再试" }
        try {
            val before = directory()
            val all = files.toMutableMap()
            val locks = requested.toMutableMap()
            var total = files.values.sumOf { it.size }
            require(total <= RunSnapshot.LIBRARY_TOTAL) { "本地依赖总大小超过 8 MiB" }
            if (before != null) {
                Files.newDirectoryStream(libs).use { children ->
                    for (path in children) {
                        active()
                        val file = path.fileName.toString()
                        val relative = "libs/$file"
                        val lock = MavenLock.isPath(relative)
                        require(lock || validName(file)) { "libs 中存在不支持的条目 $file" }
                        val previous = names.put(relative.lowercase(), relative)
                        require(previous == null || previous == relative && requested.isNotEmpty()) {
                            "已存在同名依赖 $file"
                        }
                        key(path, false)
                        val limit = if (lock) MavenLock.LIMIT else RunSnapshot.LIBRARY_LIMIT
                        val data = FileMutationEngine.readFileBytes(path, limit)
                        val reuse = pending.remove(relative)
                        if (reuse != null) require(reuse.contentEquals(data)) { "已有 $file 与下载内容不一致" }
                        else if (lock) {
                            require(locks.size < MavenLock.COUNT) { "依赖锁文件过多" }
                            locks[relative] = data
                        } else {
                            require(all.size < RunSnapshot.LIBRARIES) { "本地依赖最多 16 个" }
                            total += data.size
                            require(total <= RunSnapshot.LIBRARY_TOTAL) { "本地依赖总大小超过 8 MiB" }
                            all[relative] = data
                        }
                    }
                }
            }
            if (locks.isNotEmpty()) MavenLock.verify(locks, all)
            val checked = ProjectLibraries.read(all) { Thread.currentThread().isInterrupted }
            for (binary in checked.classes().keys)
                requireAbsent("java/${binary.replace('.', '/')}.java")
            for (path in checked.assets().keys + checked.resources().keys + checked.androidResources().keys)
                requireAbsent(path)
            active()
            if (before == null) Files.createDirectory(libs)
            val parent = before ?: key(libs, true)
            check(directory() == parent) { "依赖目录已改变" }
            // Locks are last. Rollback owns only the exact new files from this
            // operation, never reused files or a replacement made by another app.
            val added = linkedMapOf<Path, Any>()
            try {
                for ((name, bytes) in pending) {
                    beforePublish(name)
                    active()
                    check(key(libs, true) == parent) { "依赖目录已改变" }
                    val target = scope.root.resolve(name)
                    added[target] = publish(target, parent, bytes)
                }
                if (requested.isNotEmpty()) {
                    // The editor lock cannot serialize external writers. Recheck
                    // every pinned file, including reused artifacts, before success.
                    for ((name, bytes) in (all + locks)) {
                        active()
                        val path = scope.root.resolve(name)
                        check(key(libs, true) == parent)
                        key(path, false)
                        check(FileMutationEngine.readFileBytes(path, bytes.size).contentEquals(bytes)) {
                            "导入期间文件发生变化：$name"
                        }
                    }
                }
                return added.keys.map { it.toFile() }
            } catch (failure: Throwable) {
                val interrupted = Thread.interrupted()
                for ((path, created) in added.entries.toList().asReversed()) runCatching {
                    scope.requireCurrentDirectory()
                    check(key(libs, true) == parent && key(path, false) == created)
                    val bytes = pending.getValue("libs/${path.fileName}")
                    check(FileMutationEngine.readFileBytes(path, bytes.size).contentEquals(bytes))
                    Files.delete(path)
                }.onFailure(failure::addSuppressed)
                if (before == null) runCatching {
                    scope.requireCurrentDirectory()
                    if (key(libs, true) == parent) Files.delete(libs)
                }.onFailure(failure::addSuppressed)
                if (interrupted) Thread.currentThread().interrupt()
                throw failure
            }
        } finally { FileMutationEngine.release(token) }
    }

    private fun requireAbsent(relative: String) {
        active()
        val path = scope.path(scope.root.resolve(relative).toString())
        require(Files.notExists(path, NOFOLLOW_LINKS)) { "与工程文件冲突或路径不可用：$relative" }
    }

    private fun publish(target: Path, parent: Any, bytes: ByteArray): Any {
        val stage = libs.resolve(".library-${UUID.randomUUID()}.tmp")
        var created: Any? = null
        try {
            FileChannel.open(stage, WRITE, CREATE_NEW, NOFOLLOW_LINKS).use { channel ->
                created = key(stage, false)
                val data = ByteBuffer.wrap(bytes)
                while (data.hasRemaining()) {
                    active()
                    check(channel.write(data) > 0) { "写入依赖失败" }
                }
                channel.force(true)
            }
            active()
            val identity = requireNotNull(created)
            check(key(libs, true) == parent && key(stage, false) == identity) { "依赖临时文件已改变" }
            // Publish a fully synced inode without ever replacing an existing target.
            try {
                Files.createLink(target, stage)
            } catch (exists: FileAlreadyExistsException) {
                throw exists
            } catch (unsupported: Exception) {
                if (unsupported !is UnsupportedOperationException && unsupported !is FileSystemException) throw unsupported
                // Emulated external storage may prohibit links. Keep both names in
                // the same directory and retain the provider's no-replace guard.
                active()
                check(key(libs, true) == parent && key(stage, false) == created) { "依赖临时文件已改变" }
                Files.move(stage, target)
                created = null
            }
            return identity
        } finally {
            if (created != null) runCatching {
                scope.requireCurrentDirectory()
                if (key(libs, true) == parent && key(stage, false) == created) Files.delete(stage)
            }
        }
    }
}
