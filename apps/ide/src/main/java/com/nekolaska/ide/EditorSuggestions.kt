package com.nekolaska.ide

import androidx.lifecycle.lifecycleScope
import com.nekolaska.editor.NativeCompletion
import com.nekolaska.ideprobe.CompletionItem
import com.nekolaska.ideprobe.SourcePane
import kotlinx.coroutines.*
import java.io.File

internal fun androidDictionary(owner: android.content.Context): NativeCompletion {
    val sdk = owner.assets.open("sdk-classes.txt").bufferedReader().use { it.readLines() }
    val previous = owner.assets.open("android.json").bufferedReader().use { NativeCompletion.classNames(it.readText()) }
    return NativeCompletion(sdk + previous)
}

/** UI revision is authoritative. Module versions are checked again on the IO queue at click time. */
internal class EditorSuggestions(
    private val owner: EditorActivity,
    private val pane: SourcePane,
    private val root: File,
    private val path: () -> String,
    private val revision: () -> Long,
    private val rename: (String) -> Unit
) {
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val dictionary = owner.lifecycleScope.async(worker) {
        androidDictionary(owner)
    }
    internal suspend fun apiIndex() = dictionary.await().api
    internal suspend fun help(text: String, at: Int): SymbolHelp? {
        val file = path()
        val snapshot = pane.sourceSnapshot(file, text)
        val drafts = owner.session.drafts
        return withContext(worker) {
            SymbolHelp.lookup(dictionary.await(), root.path, file, text, at, drafts, snapshot)
        }?.takeIf { drafts == owner.session.drafts && file == path() }
    }
    private var pending: Job? = null
    init { pane.setCompletionRequest(::request) }

    fun clear() {
        pending?.cancel()
        pane.cancelCompletion()
    }

    private fun request() {
        pending?.cancel()
        pane.hideCompletionRows()
        val tap = pane.symbolTap()
        if (tap == 0L && !pane.inputPending()) return
        val file = path()
        if (pane.text.length > 128 * 1024 ||
            !file.endsWith(".lua") && !file.endsWith(".xml") && File(file).name != "nelua.json") return
        val text = pane.text.toString()
        val snapshot = if (file.endsWith(".lua")) pane.sourceSnapshot(file, text) else null
        val at = pane.caretOffset()
        val explicit = pane.explicitCompletion()
        val id = revision()
        val drafts = owner.session.drafts
        pending = owner.lifecycleScope.launch {
            val result = withContext(worker) {
                dictionary.await().query(root.path, file, text, at, tap != 0L, id, drafts, explicit, snapshot)
            }
            if (id != revision() || at != pane.caretOffset() || file != path() ||
                (tap != 0L && tap != pane.symbolTap()) || (tap == 0L && !pane.inputPending())) return@launch
            if (drafts != owner.session.drafts) {
                if (tap == 0L) pane.requestSuggestions()
                return@launch
            }
            if (result == null) return@launch
            val display = object : AbstractList<CompletionItem>() {
                override val size get() = result.rows.size
                override fun get(index: Int): CompletionItem {
                    val row = result.rows[index]
                    return CompletionItem(row.label, row.kind, row.selectable && row.kind != "local",
                        row.detail,
                        row.index ?: 0, row.active.orEmpty(), row.valueType.orEmpty(),
                        row.source.orEmpty(), "来源", if (row.action == "rename") "重命名" else "")
                }
            }
            pane.showCandidates(display, result.tapReplacement) { index -> choose(result, result.rows[index], tap) }
        }
    }

    private fun choose(result: NativeCompletion.Result, row: NativeCompletion.Row, tap: Long) {
        pending?.cancel()
        pending = owner.lifecycleScope.launch {
            val drafts = owner.session.drafts
            val valid = !result.needsValidation || withContext(worker) { result.validate(drafts) }
            if (!pane.isEditable || pane.isSelectText) return@launch
            if (tap != 0L && tap != pane.symbolTap() || tap == 0L && !pane.inputPending()) return@launch
            if (pane.hasComposingText() && row.kind != "local" && !result.tapReplacement) return@launch
            val text = pane.text.toString()
            val caret = pane.caretOffset()
            if (!result.current(path(), text, caret, revision())) return@launch
            if (!valid || result.needsValidation && drafts != owner.session.drafts) {
                if (tap != 0L || !pane.requestSuggestions()) owner.note("候选依赖已变更，请重新输入")
                return@launch
            }
            if (row.action == "rename") {
                rename(row.label)
                return@launch
            }
            val edit = result.replacementPlan(row, path(), text, caret, revision()) ?: return@launch
            if (pane.replaceOffsets(edit.start, edit.end, edit.text)) {
                pane.selectOffsets(edit.caret, edit.caret)
                pane.notifyIMEExternalCursorChange()
                if ((row.kind == "method" || row.kind == "function") && edit.text.endsWith("()"))
                    pane.requestCallHint(edit.caret)
            }
        }
    }
}
