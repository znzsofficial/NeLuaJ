package com.nekolaska.ide

import com.nekolaska.editor.ProjectResources
import com.nekolaska.home.ProjectFileBudget
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ImageAsset
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.CancellationException

/** Disk side only. Decode and check bitmap dimensions before calling add, off the UI thread. */
internal class ProjectImages(root: File) {
    companion object {
        fun importName(input: String, decodedExtension: String): String {
            val base = when (input.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "png", "jpg", "jpeg", "webp" -> input.substringBeforeLast('.')
                else -> input
            }
            return "$base.$decodedExtension"
        }
    }

    data class Image(val path: String, val bytes: ByteArray, val version: String)

    private val scope = AuthorizedProjectDirectory(root.path)
    private val assets = scope.root.resolve("assets")
    private var folders = emptyMap<Path, Any>()

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("已取消图片操作")
    }

    private fun attributes(path: Path): BasicFileAttributes {
        val info = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(!info.isSymbolicLink && !info.isOther && (info.isDirectory || info.isRegularFile)) {
            "资源中含链接或特殊文件"
        }
        return info
    }

    private fun BasicFileAttributes.key(): Any = fileKey() ?: creationTime()

    private fun verify(directory: Path, expected: Any) {
        FileMutationEngine.rejectLinks(directory)
        val info = attributes(directory)
        check(info.isDirectory && info.key() == expected) { "资源目录已改变，请重新打开" }
    }

    /** Read only directory metadata. Count all assets plus nelua.json before admitting a new file. */
    private fun scan(pending: String? = null, size: Int = 0): Map<String, Any> {
        active()
        scope.requireActive()
        val names = hashSetOf<String>()
        val images = sortedMapOf<String, Any>()
        val budget = ProjectFileBudget()
        val dirs = linkedMapOf<Path, Any>()
        val queue = ArrayDeque<Path>()
        queue.add(scope.root)
        var entries = 0
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (dir != scope.root) verify(dir, dirs.getValue(dir))
            Files.newDirectoryStream(dir).use { stream ->
                for (child in stream) {
                    active()
                    require(++entries <= ApplicationModules.MAX_ENTRIES) { "资源超过目录扫描上限" }
                    val name = child.fileName.toString()
                    if (dir == scope.root && !name.equals("assets", true) && !name.equals("nelua.json", true)) continue
                    val info = attributes(child)
                    if (ProjectEntryNames.ignored(name, info.isDirectory)) continue
                    val path = scope.root.relativize(child).joinToString("/")
                    require(path.length <= 240 && ProjectEntryNames.valid(name) && names.add(path.lowercase(Locale.ROOT))) {
                        "资源路径无效或有大小写冲突\n$path"
                    }
                    if (dir == scope.root) require(if (info.isDirectory) name == "assets" else name == "nelua.json") {
                        "assets 需要为目录，nelua.json 需要为文件，注意大小写"
                    }
                    if (info.isDirectory) {
                        dirs[child] = info.key()
                        queue.add(child)
                    } else {
                        budget.admit(path, info.size())
                        if (ImageAsset.valid(path) && info.size() > 0) images[path] = info.key()
                    }
                }
            }
        }
        active()
        scope.requireActive()
        for ((dir, key) in folders) check(dirs[dir] == key) { "资源目录已改变，请重新打开" }
        if (pending != null) {
            require(pending.lowercase(Locale.ROOT) !in names) { "图片名称已占用" }
            require(entries + (if (assets in dirs) 1 else 2) <= ApplicationModules.MAX_ENTRIES) { "资源目录已满" }
            budget.admit(pending, size.toLong())
        }
        folders = dirs
        return images
    }

    @Synchronized fun list(): List<String> = scan().keys.toList()

    @Synchronized fun read(path: String): Image {
        require(ProjectResources.imageAllowed(path) && RunSnapshot.asset(path)) { "图片路径无效" }
        val key = requireNotNull(scan()[path]) { "图片不存在或不可用" }
        return inspect(path, key)
    }

    private fun inspect(path: String, key: Any): Image {
        val file = scope.path(scope.root.resolve(path).toString())
        val observed = FileMutationEngine.inspect(file.toString(), scope, ImageAsset.MAX_BYTES, allowDirectory = false)
        val bytes = requireNotNull(observed.bytes) { "图片不可用" }
        verify(file.parent, folders.getValue(file.parent))
        check(attributes(file).key() == key && bytes.isNotEmpty()) { "图片已改变" }
        active()
        return Image(path, bytes, observed.version)
    }

    fun current(image: Image): Boolean = try {
        val disk = read(image.path)
        disk.version == image.version && disk.bytes.contentEquals(image.bytes)
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }

    @Synchronized fun add(name: String, bytes: ByteArray): Image {
        active()
        val path = "assets/$name"
        require(ProjectEntryNames.valid(name) && name.toByteArray().size <= 255 &&
            ProjectResources.imageAllowed(path) && RunSnapshot.asset(path)) {
            "请输入有效的 PNG、JPG 或 WebP 文件名"
        }
        require(bytes.size in 1..ImageAsset.MAX_BYTES) { "图片为空或超过 4 MiB" }
        val token = FileMutationEngine.tryAcquire("native-image", scope)
        check(token.isNotEmpty()) { "有其他文件操作正在进行，请稍后重试" }
        try {
            scan(path, bytes.size)
            if (assets !in folders) {
                Files.createDirectory(assets)
                folders = mapOf(assets to attributes(assets).key())
            }
            val parent = folders.getValue(assets)
            verify(assets, parent)
            val target = scope.path(assets.resolve(name).toString())
            var created: Any? = null
            try {
                active()
                Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                    created = attributes(target).key()
                    output.write(bytes)
                }
                val image = inspect(path, requireNotNull(created))
                check(image.bytes.contentEquals(bytes)) { "写入后图片已改变" }
                return image
            } catch (failure: Exception) {
                // Remove only the file this call created, never an external replacement.
                val interrupted = Thread.interrupted()
                try { created?.let { rollback(target, parent, it, bytes) } }
                catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                finally { if (interrupted) Thread.currentThread().interrupt() }
                throw failure
            }
        } finally { FileMutationEngine.release(token) }
    }

    private fun rollback(target: Path, parent: Any, created: Any, bytes: ByteArray) {
        scope.requireCurrentDirectory()
        verify(assets, parent)
        if (attributes(target).key() != created) return
        val saved = FileMutationEngine.readFileBytes(target, bytes.size)
        if (saved.indices.all { saved[it] == bytes[it] } && attributes(target).key() == created)
            Files.delete(target)
    }
}
