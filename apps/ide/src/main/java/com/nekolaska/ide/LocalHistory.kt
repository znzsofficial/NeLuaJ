package com.nekolaska.ide

import com.nekolaska.home.ProjectContent
import com.nekolaska.io.AtomicFile
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Private save history, separate from draft recovery. Only the IDE's serial IO queue calls this. */
internal class LocalHistory(state: File, private val root: File, identity: ProjectIdentity) {
    companion object {
        const val PER_FILE = 6
        const val PER_PROJECT = 32
        const val MAX_BYTES = 256 * 1024
        private val lock = Any()
        private val pattern = Regex("""([0-9]{13})-([0-9a-f]{64})-([0-9a-f]{64})\.txt""")
    }

    data class Version(val time: Long, val pathKey: String, val digest: String) {
        val name get() = "$time-$pathKey-$digest.txt"
    }

    private val directory = FileMutationEngine.path(state.path).resolve("local-history").resolve(identity.key)
    init {
        val project = FileMutationEngine.path(root.path)
        require(!directory.startsWith(project) && !project.startsWith(directory))
    }

    private fun key(file: File): String {
        val path = file.relativeTo(root).invariantSeparatorsPath
        require(EditorDocumentTree.allowedPath(path) && root.resolve(path) == file) { "无效的历史路径" }
        return DeckHistory.digest(path)
    }

    private fun path(version: Version) = FileMutationEngine.path(directory.resolve(version.name).toString())

    private fun entries(): List<Version> {
        FileMutationEngine.rejectLinks(directory)
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(directory).use { stream ->
            stream.take(PER_PROJECT + 16).mapNotNull { child ->
                val parts = pattern.matchEntire(child.fileName.toString())?.groupValues ?: return@mapNotNull null
                require(Files.isRegularFile(child, NOFOLLOW_LINKS)) { "本地历史含异常文件" }
                Version(parts[1].toLong(), parts[2], parts[3])
            }.also { check(it.size <= PER_PROJECT) { "本地历史超过上限" } }.sortedByDescending { it.time }
        }
    }

    fun list(file: File) = synchronized(lock) {
        val key = key(file)
        entries().filter { it.pathKey == key }
    }

    fun load(file: File, version: Version): String = synchronized(lock) {
        check(version in list(file)) { "本地历史已变化，请重新打开" }
        val data = FileMutationEngine.readFileBytes(path(version), MAX_BYTES)
        val text = checkNotNull(FileMutationEngine.decodeUtf8(data)) { "历史内容无法解码" }
        check(DeckHistory.digest(text) == version.digest) { "历史内容已损坏" }
        text
    }

    // A cache failure must never report a committed save or file operation as failed.
    fun record(file: File, text: String) {
        if (text.length > MAX_BYTES) return
        try {
            val key = key(file)
            val data = text.toByteArray()
            if (data.size > MAX_BYTES || text.contains("PRIVATE KEY-----", ignoreCase = true)) return
            ProjectContent.check(file.name, data)
            val digest = DeckHistory.digest(text)
            synchronized(lock) {
                val all = entries()
                val matching = all.filter { it.pathKey == key }
                if (matching.firstOrNull()?.digest == digest) return
                val time = maxOf(System.currentTimeMillis(), (all.firstOrNull()?.time ?: 0L) + 1)
                val victim = when {
                    matching.size >= PER_FILE -> matching.last()
                    all.size >= PER_PROJECT -> all.last()
                    else -> null
                }
                if (victim != null) Files.delete(path(victim))
                AtomicFile.replaceBytesOrThrow(path(Version(time, key, digest)).toString(), data)
            }
        } catch (_: Exception) { }
    }

    fun clear(file: File, expected: List<Version>) = synchronized(lock) {
        val current = list(file)
        check(current == expected) { "本地历史已变化，请重新打开" }
        current.forEach { Files.delete(path(it)) }
    }

    fun forget(file: File) {
        try { synchronized(lock) { list(file).forEach { Files.delete(path(it)) } } }
        catch (_: Exception) { }
    }

    fun clearProject() = synchronized(lock) {
        entries().forEach { Files.delete(path(it)) }
        Files.deleteIfExists(directory)
        Unit
    }
}
