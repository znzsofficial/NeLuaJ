package com.nekolaska.ide

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nekolaska.editor.NeLuaConfig
import com.nekolaska.home.HomeProjectHistory
import com.nekolaska.io.EditorDocument
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.EditorFileOperation
import com.nekolaska.io.TreeAction
import com.nekolaska.io.TreeItem
import com.nekolaska.io.TreeResult
import com.nekolaska.io.TreeUndo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import java.io.File

internal data class Buffer(val document: EditorDocument, val text: String, val caret: Int, val anchor: Int = caret,
                           val savedFromVersion: String? = null) {
    val dirty get() = document.isDirty(text)
}

/** No View, Activity or editor Content survives a rotation. All disk operations
 * enter the same FIFO, including the final onStop checkpoint before reattachment. */
internal class EditorSession : ViewModel() {
    val breakpoints = EditorBreakpoints()
    val output = EditorOutput()
    var revision = 0L
    data class Viewport(val file: File, val version: String, val anchor: Int, val caret: Int, val x: Int, val y: Int)
    var viewport: Viewport? = null
    override fun onCleared() {
        output.changed = null
        output.disconnect()
        super.onCleared()
    }
    private val queue = Dispatchers.IO.limitedParallelism(1)
    private var store: EditorDocuments? = null
    private lateinit var assets: ProjectImages
    private lateinit var libraries: LibraryImport
    private lateinit var deck: DocumentDeck
    private lateinit var history: DeckHistory
    private lateinit var versions: LocalHistory
    private lateinit var copies: DraftCopies
    @Volatile var recoveryPending = false
        private set
    @Volatile var tabs: List<DocumentDeck.Tab> = emptyList()
        private set
    @Volatile var drafts: Map<File, String> = emptyMap()
        private set
    private var historyError: String? = null

    lateinit var identity: ProjectIdentity
        private set

    fun attach(files: File, root: File, repair: Boolean, expected: String? = null) = viewModelScope.async(queue) {
        if (::deck.isInitialized) {
            recoveryPending = copies.pending()
            return@async requireNotNull(deck.active).buffer() to historyError
        }
        require(NeLuaConfig.present(root.path)) { "工程缺少 nelua.json，请回首页选择或迁移工程" }
        val state = files.canonicalFile.resolve("documents")
        val recent = HomeProjectHistory(files.canonicalFile.resolve("home/recent-projects.json").path)
        val lease = ProjectMoves(state, recent).enter(root, expected)
        viewModelScope.coroutineContext.job.invokeOnCompletion { lease.close() }
        identity = lease.identity
        val docs = EditorDocuments(state, root, identity.key)
        docs.files.recover()
        history = DeckHistory(state, root, identity)
        val config = root.resolve("nelua.json")
        val main = root.resolve("main.lua")
        copies = DraftCopies(state, root, identity)
        recoveryPending = copies.pending()
        versions = LocalHistory(state, root, identity)
        val documents = DocumentDeck(docs, copies, versions)
        val opened = documents.resume(history.load(), if (repair) config else null, main, config)
        assets = ProjectImages(root)
        libraries = LibraryImport(root)
        store = docs
        historyError = recent.record(root.path)
        deck = documents
        refreshTabs()
        opened.buffer() to historyError
    }

    private fun DocumentDeck.Entry.buffer() = Buffer(document, text, caret, anchor, savedFromVersion)

    private fun refreshTabs() {
        drafts = deck.drafts()
        tabs = deck.tabs(requireNotNull(store).tree.root)
        // A failed hint must not turn a successful file save into a failed one.
        try {
            history.save(deck)
            deck.historySaved()
        } catch (_: Exception) { }
    }

    fun <T> read(work: EditorDocuments.() -> T) = viewModelScope.async(queue) {
        work(requireNotNull(store))
    }

    private fun openedFiles() = deck.entries.map { it.file }
    fun prepareFile(file: File) = read { files.prepare(file, openedFiles()) }
    fun copyFile(source: EditorFileOperation.Source, target: File) = read { files.copy(source, target, openedFiles()) }
    fun localVersions(file: File) = read { versions.list(file) }
    fun localText(file: File, version: LocalHistory.Version) = read { versions.load(file, version) }
    fun clearVersions(file: File, expected: List<LocalHistory.Version>) = read { versions.clear(file, expected) }
    fun moveFile(source: EditorFileOperation.Source, target: File) = read {
        files.move(source, target, openedFiles()).also { versions.forget(source.file) }
    }
    fun deleteFile(source: EditorFileOperation.Source) = read {
        files.delete(source, openedFiles()).also { versions.forget(source.file) }
    }
    fun prepareBatch(selection: List<File>) = read { files.prepareBatch(selection, openedFiles()) }
    fun previewBatch(items: List<TreeItem>, action: TreeAction, folder: String) =
        read { files.preview(items, action, folder, openedFiles()) }
    fun applyBatch(plan: EditorFileOperation.Preview) = read { files.batch(plan, openedFiles()).also(::forgetRemoved) }
    private fun forgetRemoved(results: List<TreeResult>) {
        results.forEach { if (it.removed) versions.forget(it.file) }
    }
    fun fileHistory() = read { files.undoList() }
    fun undoFiles(items: List<TreeUndo>) = read { files.undo(items, openedFiles()).also(::forgetRemoved) }
    fun restoreFileAs(item: TreeUndo, name: String) = read { files.restoreAs(item, name, openedFiles()) }

    fun <T> images(work: ProjectImages.() -> T) = viewModelScope.async(queue) {
        runInterruptible { work(assets) }
    }

    suspend fun importLibrary(name: String, bytes: ByteArray) = runInterruptible(queue) {
        libraries.add(name, bytes)
    }

    suspend fun importMaven(files: Map<String, ByteArray>, lockName: String, lockBytes: ByteArray) =
        runInterruptible(queue) { libraries.addMaven(files, lockName, lockBytes) }

    fun recoveries() = read { copies.inspect() }
    fun export(copy: DraftCopies.Copy, name: String) = read {
        require(tree.root.resolve(name) !in openedFiles()) { "目标文件已经打开" }
        copies.export(copy, this, name)
    }

    fun checkpoint(buffer: Buffer, leaving: Boolean = false) = viewModelScope.async(queue) {
        // An onStop from the previous screen can trail a successful save/open.
        val current = deck.active
        if (current != null && current.document === buffer.document) {
            try {
                val entry = deck.update(current, buffer.text, buffer.anchor, buffer.caret)
                if (leaving) deck.suspendEditing(entry) else deck.checkpoint(entry)
            } finally {
                refreshTabs()
            }
        }
    }

    fun save(buffer: Buffer) = change(buffer) { deck.save(it) }
    fun saveAll(buffer: Buffer) = change(buffer) { deck.saveAll(it) }
    fun reload(buffer: Buffer) = change(buffer) { deck.reload(it) }
    fun open(buffer: Buffer, file: File, version: String?) = change(buffer) { deck.open(file, version) }
    fun create(buffer: Buffer, file: File, copy: Boolean) = change(buffer) { deck.create(it, file, copy) }
    fun close(buffer: Buffer, target: File) = change(buffer) { deck.close(it, target) }
    fun snapshot(buffer: Buffer) = withCurrent(buffer) { deck.snapshot(it) }

    fun replacementFiles() = read { deck.replacementFiles }
    fun preview(buffer: Buffer, request: ProjectReplacement) = withCurrent(buffer) { deck.preview(it, request) }
    fun replace(buffer: Buffer, preview: ProjectReplacement.Preview, files: Set<File>) =
        change(buffer) { deck.replace(it, preview, files) }
    fun undoReplacement(buffer: Buffer) = change(buffer) { deck.undoReplacement(it) }

    private fun change(buffer: Buffer, action: (DocumentDeck.Entry) -> DocumentDeck.Entry) =
        withCurrent(buffer) { action(it).buffer() }

    private fun <T> withCurrent(buffer: Buffer, action: (DocumentDeck.Entry) -> T) = viewModelScope.async(queue) {
        val current = deck.active
        check(current != null && current.document === buffer.document) { "文件已切换，请刷新" }
        try {
            action(deck.update(current, buffer.text, buffer.anchor, buffer.caret))
        } finally {
            // Batch publication may have committed some siblings before a conflict.
            refreshTabs()
        }
    }
}
