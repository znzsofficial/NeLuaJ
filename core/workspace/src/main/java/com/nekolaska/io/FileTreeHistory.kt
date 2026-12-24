package com.nekolaska.io

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID

enum class TreeAction(val label: String) { COPY("复制"), MOVE("移动"), REMOVE("移除") }
class TreeItem internal constructor(val file: File, internal val source: EditorFileOperation.Source?, val error: String?)
data class TreeResult(val file: File, val destination: File?, val removed: Boolean, val error: String?,
                      val undo: TreeUndo? = null)
class TreeUndo internal constructor(internal val id: String, val action: TreeAction, val source: String, val target: String?)

/** Relative names survive project renames. Never evict a removed file to make room. */
internal class FileTreeHistory(storage: String) {
    private val dir = requireNotNull(File(storage).parentFile).resolve("tree-undo")
    private val perFile = 3 * 1024 * 1024
    private fun records(): List<File> {
        val path = FileMutationEngine.path(dir.path)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(path).use { stream ->
            EditorDocumentTree.boundedChildren(stream).map { it.toFile() }.filter { it.extension == "json" }
        }
    }

    private fun digest(data: String) = MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun read(file: File): JSONObject {
        val raw = String(FileMutationEngine.readFileBytes(FileMutationEngine.path(file.path), perFile), Charsets.UTF_8)
        val data = raw.substringAfter('\n')
        check(raw.substringBefore('\n') == digest(data)) { "撤销记录损坏，已保留原件" }
        return JSONObject(data)
    }

    private data class Record(val item: TreeUndo, val pending: Boolean)

    fun requireSettled() {
        check(records().none { decode(it).pending }) { "仍有文件操作待确认，请先找回工程" }
    }

    private fun decode(file: File): Record {
        require(file.name.matches(Regex("[a-f0-9-]{36}\\.json")))
        val obj = read(file)
        val action = TreeAction.valueOf(obj.getString("action"))
        val source = obj.getString("source")
        val target = obj.getString("target").ifEmpty { null }
        require(EditorDocumentTree.allowedPath(source) && (target == null) == (action == TreeAction.REMOVE))
        require(target == null || EditorDocumentTree.allowedPath(target))
        require(obj.getString("version").isNotEmpty())
        val pending = obj.has("pending") && obj.getBoolean("pending")
        if (action == TreeAction.REMOVE) {
            require(!pending)
            java.util.Base64.getDecoder().decode(obj.getString("content"))
        } else {
            require(obj.getString("content").isEmpty() && source != target)
        }
        return Record(TreeUndo(file.name, action, source, target), pending)
    }

    // Unreadable records stay in place and count towards the storage limit.
    private fun readable(file: File): Record? = try { decode(file) }
    catch (e: Exception) {
        if (e is java.util.concurrent.CancellationException || e is InterruptedException) throw e
        null
    }

    fun list() = records().sortedByDescending { it.lastModified() }.mapNotNull { file ->
        readable(file)?.takeUnless { it.pending }?.item
    }

    private fun makeRoom(size: Int) {
        val files = records()
        var count = files.size
        var total = files.sumOf { it.length() } + size
        fun fits() = count < 100 && total <= 16L * 1024 * 1024
        if (fits()) return
        val discard = mutableListOf<File>()
        for (file in files.sortedBy { it.lastModified() }) {
            val record = readable(file) ?: continue
            if (record.item.action == TreeAction.REMOVE) continue
            discard.add(file)
            count--
            total -= file.length()
            if (fits()) break
        }
        check(fits()) { "找回空间已满，请先找回已移除的文件" }
        for (file in discard) {
            check(decode(file).item.action != TreeAction.REMOVE)
            Files.delete(FileMutationEngine.path(file.path))
        }
    }

    private fun write(file: File, obj: JSONObject, reserve: Boolean) {
        val data = obj.toString()
        val bytes = (digest(data) + "\n" + data).toByteArray()
        check(bytes.size <= perFile) { "单条找回记录过大" }
        if (reserve) makeRoom(bytes.size)
        AtomicFile.replaceBytesOrThrow(FileMutationEngine.path(file.path).toString(), bytes)
    }

    fun prepare(action: TreeAction, source: EditorFileOperation.Source, target: String?, content: String = ""): () -> TreeUndo {
        val data = JSONObject().put("action", action.name).put("source", source.relative).put("target", target ?: "")
            .put("version", source.version).put("content", content)
        val file = dir.resolve("${UUID.randomUUID()}.json")
        if (action != TreeAction.REMOVE) data.put("pending", true)
        return {
            write(file, data, reserve = true)
            TreeUndo(file.name, action, source.relative, target)
        }
    }

    // An interrupted intent is never promoted by comparing live bytes: another writer
    // may have created an identical file. Only the publishing transaction can arm it.
    fun confirm(item: TreeUndo) {
        val file = dir.resolve(item.id)
        val record = read(file)
        check(record.getBoolean("pending") && item.action != TreeAction.REMOVE)
        record.remove("pending")
        write(file, record, reserve = false)
    }

    fun find(item: TreeUndo): JSONObject {
        require(item.id.matches(Regex("[a-f0-9-]{36}\\.json")))
        val record = read(dir.resolve(item.id))
        require(!record.has("pending")) { "文件操作未确认" }
        require(record.getString("source") == item.source && record.getString("target") == item.target.orEmpty() &&
            record.getString("action") == item.action.name)
        return record
    }

    fun consume(item: TreeUndo) {
        find(item)
        Files.delete(FileMutationEngine.path(dir.resolve(item.id).path))
    }
}
