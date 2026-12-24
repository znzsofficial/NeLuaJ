package com.nekolaska.home

import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException

/** A new directory and only the children this operation has exclusively created. */
internal class ProjectTree private constructor(private val root: Path, private val active: () -> Unit) : AutoCloseable {
    private class Entry(val key: Any, val directory: Boolean, var digest: ByteArray? = null)
    private val owned = linkedMapOf<Path, Entry>()
    private val files = linkedMapOf<String, String>()
    private var remaining = ApplicationModules.MAX_BYTES + RunSnapshot.TOTAL_ASSETS + RunSnapshot.TOTAL_JAVA +
        RunSnapshot.LIBRARY_TOTAL + RunSnapshot.ANDROID_RESOURCE_TOTAL
    private var closed = false

    init { createDirectory(root) }

    private fun identity(path: Path, directory: Boolean): Any {
        FileMutationEngine.rejectLinks(path)
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(!attrs.isOther && (if (directory) attrs.isDirectory else attrs.isRegularFile)) {
            "迁移目录或文件已被替换：$path"
        }
        return attrs.fileKey() ?: attrs.creationTime()
    }

    private fun createDirectory(path: Path) {
        FileMutationEngine.rejectLinks(path)
        Files.createDirectory(path)
        owned[path] = Entry(identity(path, true), true)
    }

    private fun checkOwned(path: Path, entry: Entry): ByteArray? {
        check(identity(path, entry.directory) == entry.key) { "迁移路径已被替换：$path" }
        return entry.digest?.let { expected ->
            val bytes = FileMutationEngine.readFileBytes(path, RunSnapshot.ASSET_BYTES)
            check(MessageDigest.getInstance("SHA-256").digest(bytes).contentEquals(expected)) {
                "迁移文件已被修改：$path"
            }
            bytes
        }
    }

    fun write(relative: String, bytes: ByteArray) {
        active()
        require(relative.length <= 240 && relative.split('/').all(::validName) &&
            files.put(relative.lowercase(Locale.ROOT), relative) == null) { "无效或冲突的工程路径：$relative" }
        remaining -= bytes.size
        require(files.size <= ApplicationModules.MAX_MODULES + RunSnapshot.ASSETS + RunSnapshot.JAVA_FILES +
            RunSnapshot.LIBRARIES + RunSnapshot.ANDROID_RESOURCES &&
            bytes.size <= RunSnapshot.ASSET_BYTES && remaining >= 0) { "工程超过复制上限" }
        val file = root.resolve(relative)
        require(file.startsWith(root) && file.normalize() == file)
        var parent = root
        checkOwned(root, owned.getValue(root))
        if (file.parent != root) for (segment in root.relativize(file.parent)) {
            parent = parent.resolve(segment)
            val entry = owned[parent]
            if (entry == null) createDirectory(parent) else checkOwned(parent, entry)
        }
        Files.newOutputStream(file, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
            owned[file] = Entry(identity(file, false), false)
            output.write(bytes)
        }
        owned.getValue(file).digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private fun read(relative: String): ByteArray {
        active()
        val file = root.resolve(relative)
        return requireNotNull(checkOwned(file, owned.getValue(file)))
    }

    private fun commit() {
        for ((path, entry) in owned) {
            active()
            checkOwned(path, entry)
            if (entry.directory) Files.newDirectoryStream(path).use { children ->
                for (child in children) check(child in owned) { "迁移目录有其他文件写入：$child" }
            }
        }
        closed = true
    }

    override fun close() {
        if (closed) return
        closed = true
        var failure: Exception? = null
        for ((path, entry) in owned.entries.toList().asReversed()) {
            try {
                if (Files.notExists(path, NOFOLLOW_LINKS)) continue
                checkOwned(path, entry)
                Files.delete(path)
            } catch (problem: Exception) {
                // Never recurse into a foreign subtree, even if it prevents rollback.
                if (failure == null) failure = problem
            }
        }
        if (failure != null) throw IOException("有内容无法安全清理，请检查 $root", failure)
    }

    companion object {
        fun reservedName(name: String): Boolean = ProjectEntryNames.reservedName(name)
        fun validName(name: String): Boolean = ProjectEntryNames.valid(name)

        fun create(parent: File, folderName: String, files: Map<String, ByteArray>,
                   cancelled: () -> Boolean = { false }): File =
            publish(parent, folderName, cancelled) { stage ->
                for ((path, bytes) in files) stage.write(path, bytes)
            }

        // A platform rename can replace an existing empty directory. Reserve with mkdir,
        // publish the config first and the entry point last, always using CREATE_NEW.
        internal fun publish(parent: File, folderName: String, cancelled: () -> Boolean,
                             verify: () -> Unit = {}, seed: (ProjectTree) -> Unit): File =
            publish(AuthorizedProjectDirectory(parent.path), folderName, cancelled, verify, seed = seed)

        internal fun publish(directory: AuthorizedProjectDirectory, folderName: String, cancelled: () -> Boolean,
                             verify: () -> Unit = {}, legacy: Boolean = false, seed: (ProjectTree) -> Unit): File {
            fun active() {
                if (Thread.currentThread().isInterrupted || cancelled()) throw CancellationException("已取消创建工程")
            }
            active()
            require(validName(folderName) && folderName.toByteArray().size <= 180) {
                "请输入有效的同级文件夹名"
            }
            directory.requireActive()
            val target = directory.root.resolve(folderName)
            require(Files.notExists(target, NOFOLLOW_LINKS)) { "目标已存在或不可用，请更换目录名" }
            val token = FileMutationEngine.tryAcquire("create-project")
            check(token.isNotEmpty()) { "有其他文件操作正在进行，请稍后重试" }
            try {
                directory.requireActive()
                val staging = directory.root.resolve(".neluaj-stage-" + UUID.randomUUID())
                ProjectTree(staging, ::active).use { stage ->
                    seed(stage)
                    val paths = stage.files.values
                    val config = if (legacy) "init.lua" else "nelua.json"
                    require("main.lua" in paths && config in paths) { "工程缺少 main.lua 或 $config" }
                    require(!legacy || "nelua.json" !in paths) { "旧工程不能覆盖已有 NeLua 配置" }
                    active()
                    directory.requireActive()
                    ProjectTree(target, ::active).use { copy ->
                        copy.write(config, stage.read(config))
                        for (name in paths) if (name != config && name != "main.lua")
                            copy.write(name, stage.read(name))
                        copy.write("main.lua", stage.read("main.lua"))
                        stage.close()
                        verify()
                        directory.requireActive()
                        copy.commit()
                    }
                }
            } finally {
                FileMutationEngine.release(token)
            }
            return target.toFile()
        }
    }
}
