package com.nekolaska.io

import com.nekolaska.io.EditorDocumentStore.Record
import com.nekolaska.io.EditorDocumentTree.Target
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException

class EditorDocumentConflict(message: String = "文件已改变，请重新读取或另存为") : IOException(message)

/** A UI snapshot. The baseline belongs to this open, never to the most recent disk read. */
class EditorDocument internal constructor(
    val file: File,
    val text: String,
    val version: String,
    val cursor: Int,
    val conflict: Boolean,
    val original: String?,
    internal val parentKey: Any?,
    internal val owner: EditorDocuments,
    internal var checkpoint: Record?
) {
    val dirty: Boolean = isDirty(text)
    fun isDirty(buffer: String): Boolean = conflict || buffer != original
    internal var retired = false
}

/**
 * Open one instance per project on the editor IO queue. Bundle only the path.
 * The process lock serializes private draft compare-and-write across recreated screens.
 * FileMutationEngine owns project authorization, version checks and publication.
 */
class EditorDocuments @JvmOverloads constructor(stateDir: File, private val root: File, stateKey: String? = null) {
    private val directory = AuthorizedProjectDirectory(root.path)
    private val store = EditorDocumentStore(stateDir, directory.root, stateKey)
    init { synchronized(lock) { store.recoverBatch() } }
    private var hintId: String? = null

    fun batchDrafts(): List<File> = synchronized(lock) {
        val hints = store.batchHints()
        hintId = hints?.id
        hints?.names.orEmpty().map { root.resolve(it) }
    }

    fun acknowledgeBatch() = synchronized(lock) {
        hintId?.let { store.acknowledgeBatch(it) }
        hintId = null
    }
    val tree = EditorDocumentTree(root, directory)
    val files = EditorFileOperation(tree, directory, store, lock)

    private fun requireOpen(doc: EditorDocument) {
        require(doc.owner === this) { "文件不属于当前工程会话" }
        if (doc.retired) throw EditorDocumentConflict("文件已切换，请重新打开")
    }

    private fun current(doc: EditorDocument): Target {
        requireOpen(doc)
        val target = tree.target(doc.file)
        if (doc.checkpoint != store.load(target.relative))
            throw EditorDocumentConflict("其他会话已更新文件或草稿，请重新打开")
        return target
    }

    fun resumeFile(): File? = synchronized(lock) {
        try {
            val name = store.last() ?: return@synchronized null
            val target = tree.target(root.resolve(name))
            target.file.takeIf { name == target.relative &&
                (Files.isRegularFile(target.path, NOFOLLOW_LINKS) || store.load(name)?.draft != null) }
        } catch (_: Exception) { null }
    }

    fun open(file: File, expectedVersion: String? = null): EditorDocument = synchronized(lock) {
        val target = tree.target(file)
        load(target, store.load(target.relative), expectedVersion, discard = false)
    }

    /** Explicitly abandon local edits only after the replacement disk file has been read. */
    fun reload(doc: EditorDocument): EditorDocument = synchronized(lock) {
        load(current(doc), doc.checkpoint, null, discard = true).also { doc.retired = true }
    }

    private fun load(target: Target, state: Record?, expected: String?, discard: Boolean): EditorDocument {
        val draft = state?.draft?.takeUnless { discard }?.also(::validate)
        val parentKey = try {
            tree.parentKey(target.file)
        } catch (e: NoSuchFileException) {
            if (draft == null) throw e
            null
        }
        val snapshot = try {
            FileMutationEngine.inspect(target.path.toString(), directory, allowDirectory = false)
        } catch (e: FileMutationFailure) {
            // A replaced, unreadable file must not make a previous private draft unrecoverable.
            if (draft == null || e.code !in replacements) throw e
            null
        }
        val disk = snapshot?.bytes?.let(FileMutationEngine::decodeUtf8)?.takeUnless(::binary)
        val dirty = draft != null && draft != disk
        if (expected != null && (disk == null || expected != snapshot?.version || dirty))
            throw EditorDocumentConflict("定位依据已失效，请重新检查源码")
        if (disk == null && !dirty) {
            if (snapshot?.kind == "missing") throw NoSuchFileException(target.relative)
            throw IOException("仅支持 UTF-8 文本文件")
        }
        val text = draft ?: requireNotNull(disk)
        val version = if (dirty) requireNotNull(state).version else requireNotNull(snapshot).version
        val conflict = dirty && (disk == null || parentKey == null || snapshot?.version != version)
        val cursor = position(text, state?.cursor ?: 0)
        // A crash after publication can leave a draft identical to the committed bytes.
        val checkpoint = if (!dirty && state?.draft != null) {
            Record(version, cursor, null).also { store.put(target.relative, it) }
        } else state
        store.focus(target.relative)
        return EditorDocument(target.file, text, version, cursor, conflict, disk, parentKey, this, checkpoint)
    }

    /** Compare private recovery bytes without changing ownership, cursor or last-file hints. */
    fun recoveryMatches(doc: EditorDocument, text: String): Boolean = synchronized(lock) {
        requireOpen(doc)
        val saved = store.load(tree.target(doc.file).relative)
        saved != null && saved.draft == text && saved.version == doc.version
    }

    /** Persist a debounced buffer or cursor change. Never writes the project. */
    fun draft(doc: EditorDocument, text: String, cursor: Int) = synchronized(lock) {
        val target = current(doc)
        validate(text)
        checkpoint(target, doc, Record(doc.version, position(text, cursor),
            text.takeIf { doc.conflict || it != doc.original }))
        store.focus(target.relative)
    }

    /** Explicit discard. A changed recovery record always wins. */
    fun discard(doc: EditorDocument) = synchronized(lock) {
        val target = current(doc)
        store.put(target.relative, null)
        doc.retired = true
    }

    fun save(doc: EditorDocument, text: String, cursor: Int): EditorDocument = synchronized(lock) {
        val target = current(doc)
        validate(text)
        val at = position(text, cursor)
        // Survive rejection, a busy editor, or process death between stage and rename.
        checkpoint(target, doc, Record(doc.version, at, text))
        if (doc.conflict) throw EditorDocumentConflict()
        publish(target, text, at, doc, doc.checkpoint).also { doc.retired = true }
    }

    /** The source may have disappeared or acquired a newer draft. Only the destination is written. */
    fun saveAs(doc: EditorDocument, file: File, text: String, cursor: Int): EditorDocument = synchronized(lock) {
        requireOpen(doc)
        val source = doc.file.relativeTo(root).invariantSeparatorsPath
        val destination = tree.target(file)
        if (destination.relative.equals(source, ignoreCase = true))
            throw EditorDocumentConflict("另存为需要与原文件不同的路径")
        val saved = create(destination, text, cursor)
        doc.retired = true
        store.forgetCopiedDraft(source, doc.checkpoint)
        saved
    }

    /** Parent directories must already exist. Never adopt an existing file. */
    fun create(file: File, text: String = "", cursor: Int = 0): EditorDocument = synchronized(lock) {
        create(tree.target(file), text, cursor)
    }

    private fun create(target: Target, text: String, cursor: Int): EditorDocument {
        validate(text)
        val prior = store.load(target.relative)
        if (prior?.draft != null) throw EditorDocumentConflict("目标有待恢复的草稿，请选择其他文件名")
        return publish(target, text, position(text, cursor), null, prior)
    }

    private fun checkpoint(target: Target, doc: EditorDocument, state: Record) {
        if (!state.sameContent(doc.checkpoint)) {
            store.put(target.relative, state)
            doc.checkpoint = state
        }
    }

    private fun publish(target: Target, text: String, cursor: Int, base: EditorDocument?, prior: Record?): EditorDocument {
        val token = FileMutationEngine.tryAcquire("native-editor", directory)
        if (token.isEmpty()) throw IOException("文件操作进行中，请稍后重试")
        val (parentKey, version) = try {
            val parent = if (base == null) tree.available(target) else tree.parentKey(target.file)
            if (base != null && parent != base.parentKey) throw EditorDocumentConflict("文件所在目录已被替换")
            val path = target.path.toString()
            val before = FileMutationEngine.inspect(path, directory, allowDirectory = false)
            if (base == null && before.kind != "missing")
                throw EditorDocumentConflict("目标已存在，请选择其他文件名")
            if (base != null && (before.kind != "file" || before.version != base.version))
                throw EditorDocumentConflict()
            val committed = if (before.bytes?.contentEquals(text.toByteArray()) == true) before.version else {
                val result = JSONObject(FileMutationEngine.saveText(token, path, text, before.version))
                if (base == null && result.optString("outcome") == "partial")
                    confirmCreation(result, target, parent, text)
                else committedVersion(result)
            }
            parent to committed
        } catch (e: NoSuchFileException) {
            if (base != null) throw EditorDocumentConflict()
            throw e
        } catch (e: FileMutationFailure) {
            if (e.code in replacements) throw EditorDocumentConflict()
            throw e
        } finally {
            FileMutationEngine.release(token)
        }
        val clean = Record(version, cursor, null)
        val state = try {
            store.put(target.relative, clean)
            clean
        } catch (_: Exception) {
            // Publication succeeded. Reopening will recognize the matching recovery bytes.
            prior
        }
        store.focus(target.relative)
        return EditorDocument(target.file, text, version, cursor, false, text, parentKey, this, state)
    }

    /** A late error after rename must not leave the user guessing which copy to edit. */
    private fun confirmCreation(result: JSONObject, target: Target, parent: Any, text: String): String {
        val observed = FileMutationEngine.inspect(target.path.toString(), directory, allowDirectory = false)
        if (result.optString("commitState") == "COMMITTED" &&
            result.optString("observedVersion") == observed.version &&
            observed.bytes?.contentEquals(text.toByteArray()) == true && tree.parentKey(target.file) == parent)
            return observed.version
        throw EditorDocumentConflict("新文件发布后内容已改变，请先核对目标文件")
    }

    private fun committedVersion(result: JSONObject): String {
        val error = result.optJSONObject("error")
        return when (result.getString("outcome")) {
            "committed" -> result.getString("version")
            "partial" -> throw EditorDocumentConflict("保存后磁盘状态未能确认，草稿已保留，请重新打开")
            else -> if (error?.optString("code") == "CONFLICT") throw EditorDocumentConflict()
                else throw IOException(error?.optString("message") ?: "保存失败")
        }
    }

    /** Pin even a clean, unopened file without adopting a private draft or moving recovery focus. */
    class DraftPin internal constructor(internal val parent: Any, internal val revision: String?)

    fun pinDraft(file: File, open: EditorDocument?): DraftPin = synchronized(lock) {
        val target = tree.target(file)
        val state = store.load(target.relative)
        val parent = tree.parentKey(file)
        if (open == null) {
            if (state?.draft != null) throw EditorDocumentConflict("${file.name} 有私有草稿，请先打开核对")
        } else {
            requireOpen(open)
            if (open.file != target.file || open.conflict || open.parentKey != parent || open.checkpoint != state)
                throw EditorDocumentConflict("${file.name} 或草稿已变化，请重新打开")
        }
        DraftPin(parent, state?.revision)
    }

    class DraftChange(val file: File, val open: EditorDocument?, val pin: DraftPin, val version: String,
                      val before: String?, val edit: (String, Int) -> Pair<String, Int>)

    /** Stage the entire batch first. Only private records are published; every successful
     * document gets a fresh binding so a late onStop cannot write the previous buffer back. */
    fun changeDrafts(changes: List<DraftChange>): List<EditorDocument> = synchronized(lock) {
        require(changes.size in 1..MAX_OPEN && changes.distinctBy { it.file }.size == changes.size)
        class Stage(val target: Target, val prior: Record?, val next: Record, val doc: EditorDocument)
        val stages = changes.map { change ->
            val file = change.file
            val target = tree.target(file)
            val state = store.load(target.relative)
            val parent = tree.parentKey(file)
            val open = change.open
            if (open != null) requireOpen(open)
            val disk = FileMutationEngine.inspect(target.path.toString(), directory, allowDirectory = false)
            val original = disk.bytes?.let(FileMutationEngine::decodeUtf8)?.takeUnless(::binary)
            if (original == null || disk.version != change.version || parent != change.pin.parent ||
                state?.revision != change.pin.revision || (open == null && state?.draft != null) ||
                (open != null && (open.conflict || open.file != target.file || open.parentKey != parent ||
                    open.version != disk.version || open.checkpoint != state || change.before != (state?.draft ?: original))))
                throw EditorDocumentConflict("${file.name} 或草稿已变化，请重新核对")
            val (text, cursor) = change.edit(state?.draft ?: original, state?.cursor ?: 0)
            validate(text)
            val next = Record(disk.version, position(text, cursor), text.takeUnless { it == original })
            Stage(target, state, next, EditorDocument(target.file, text, disk.version, next.cursor, false,
                original, parent, this, next))
        }
        hintId = store.putBatch(stages.map { DraftJournal.Change(it.target.relative, it.prior, it.next) })
        changes.forEach { it.open?.retired = true }
        stages.map { it.doc }
    }

    companion object {
        const val MAX_OPEN = 16
        const val TAB_MANIFEST_BYTES = MAX_OPEN * 4096

        fun fits(overlays: Map<File, String>, current: File? = null): Boolean =
            overlays.size < MAX_OPEN || overlays.size == MAX_OPEN && (current == null || current in overlays)

        private val lock = Any()

        fun requireNoDrafts(stateDir: File, root: File, stateKey: String) = synchronized(lock) {
            EditorDocumentStore(stateDir, FileMutationEngine.path(root.path), stateKey).requireNoDrafts()
        }
        private val replacements = setOf("NOT_FILE", "NOT_DIRECTORY", "SNAPSHOT_LIMIT", "UNSUPPORTED_TYPE", "CONFLICT")
        private fun binary(text: String) = '\u0000' in text || text.startsWith('\u001b') || text.startsWith("\ufeff\u001b")

        fun validate(text: String) {
            val limit = FileMutationEngine.editorSaveLimitBytes()
            require(text.length <= limit && text.toByteArray().size <= limit) { "文本超过 1.5 MiB" }
            require(!binary(text) && Charsets.UTF_8.newEncoder().canEncode(text)) { "仅支持有效 UTF-8 文本" }
        }

        private fun position(text: String, cursor: Int): Int {
            val at = cursor.coerceIn(0, text.length)
            return if (at in 1 until text.length && text[at].isLowSurrogate()) at - 1 else at
        }
    }
}
