package com.nekolaska.io

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

/** Private recovery records. A clean buffer stores only the cursor and its disk baseline. */
internal class EditorDocumentStore(stateDir: File, root: Path, stateKey: String? = null) {
    // Two editors may independently type A, B, A. Equal text alone never authorizes deleting B's successor.
    data class Record(val version: String, val cursor: Int, val draft: String?,
                      val revision: String = UUID.randomUUID().toString()) {
        fun sameContent(other: Record?) = other != null &&
            version == other.version && cursor == other.cursor && draft == other.draft
    }

    private val directory: Path

    init {
        val parent = FileMutationEngine.path(stateDir.path)
        require(!parent.startsWith(root) && !root.startsWith(parent)) { "编辑器状态目录必须与工程分开" }
        // A managed rename changes the authorization root, never the private document namespace.
        require(stateKey == null || stateKey.matches(Regex("[0-9a-f]{64}")))
        directory = parent.resolve(stateKey ?: key(root.toString()))
    }

    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun file(name: String) = FileMutationEngine.path(directory.resolve(name).toString())
    fun transactionDirectory(): String = file("file-operations").toString()
    private fun record(relative: String) = file(key(relative) + ".json")
    private val journal by lazy { DraftJournal(::file, ::load, ::put, ::read, ::writeRecord, ::readRecord) }

    fun recoverBatch() = journal.recover()
    fun batchHints() = journal.hints()
    fun acknowledgeBatch(id: String) = journal.acknowledge(id)
    fun putBatch(rows: List<DraftJournal.Change>, afterWrite: (Int) -> Unit = {}) = journal.publish(rows, afterWrite)

    private fun read(path: Path, limit: Int): String? {
        val bytes = try {
            FileMutationEngine.readFileBytes(path, limit)
        } catch (_: NoSuchFileException) {
            return null
        }
        return FileMutationEngine.decodeUtf8(bytes) ?: throw IOException("编辑器状态编码损坏")
    }

    fun last(): String? = read(file("last"), 4096)

    fun focus(relative: String) {
        // Losing a navigation hint must never turn a completed save into a failed save.
        try {
            if (last() != relative) AtomicFile.replaceBytesOrThrow(file("last").toString(), relative.toByteArray())
        } catch (_: Exception) { }
    }

    fun load(relative: String): Record? = readRecord(record(relative), relative)

    /** A removed or renamed file may still have a draft outside the project inventory. */
    fun requireNoDrafts() {
        FileMutationEngine.rejectLinks(directory)
        if (Files.notExists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        val recordName = Regex("[0-9a-f]{64}\\.json")
        Files.newDirectoryStream(directory).use { stream ->
            for (entry in EditorDocumentTree.boundedChildren(stream)) {
                val name = entry.fileName.toString()
                FileMutationEngine.rejectLinks(entry)
                if (name == "last" || name == "file-operations" || name == "tree-undo") continue
                check(recordName.matches(name)) { "仍有待恢复的草稿，请先找回工程" }
                val record = readRecord(entry, null)
                check(record != null && record.draft == null) { "仍有未保存草稿，请先找回工程处理" }
            }
        }
        FileTreeHistory(transactionDirectory()).requireSettled()
    }

    private fun readRecord(path: Path, relative: String?): Record? {
        // JSON escaping can expand a control character to six ASCII bytes.
        val raw = read(path, 6 * FileMutationEngine.MAX_BYTES + 16384) ?: return null
        try {
            val data = JSONObject(raw)
            val name = data.getString("file")
            if (data.getInt("schema") != 1 || (relative != null && name != relative) ||
                (relative == null && record(name) != path))
                throw IOException("编辑器状态与文件不匹配")
            val version = data.getString("version")
            if (!version.matches(Regex("[0-9a-f]{64}"))) throw IOException("草稿基线损坏")
            val draft = if (data.has("text")) data.get("text") as? String ?: throw IOException("草稿损坏") else null
            return Record(version, data.getInt("cursor"), draft, data.optString("revision", ""))
        } catch (e: JSONException) {
            throw IOException("草稿文件损坏，已保留原件", e)
        }
    }

    /** Called under the document lock after the new file has been confirmed on disk. */
    fun forgetCopiedDraft(relative: String, prior: Record?) {
        if (prior?.draft == null) return
        try {
            if (load(relative) == prior) put(relative, null)
        } catch (_: Exception) {
            // Keep unreadable or unremovable recovery data. Never report a committed copy as failed.
        }
    }

    fun put(relative: String, state: Record?) {
        val path = record(relative)
        if (state == null) {
            Files.deleteIfExists(path)
            return
        }
        writeRecord(path, relative, state)
    }

    private fun writeRecord(path: Path, relative: String, state: Record) {
        val data = JSONObject().put("schema", 1).put("file", relative)
            .put("revision", state.revision)
            .put("version", state.version).put("cursor", state.cursor)
        state.draft?.let { data.put("text", it) }
        AtomicFile.replaceBytesOrThrow(path.toString(), data.toString().toByteArray())
    }
}
