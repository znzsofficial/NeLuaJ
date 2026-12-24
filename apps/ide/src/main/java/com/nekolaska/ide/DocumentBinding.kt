package com.nekolaska.ide

import com.nekolaska.ideprobe.SourcePane
import com.nekolaska.io.EditorDocument
import java.io.File

/** One activity, one pane. Only the deck's immutable snapshots cross the IO boundary. */
internal class DocumentBinding(private val pane: SourcePane) : AutoCloseable {
    private val contents = DocumentContents()
    private var bound: File? = null
    private var closed = false
    private data class Viewport(val version: String, val anchor: Int, val caret: Int, val x: Int, val y: Int)
    private val positions = mutableMapOf<File, Viewport>()

    fun capture(document: EditorDocument): Buffer {
        check(!closed && document.file == bound)
        val caret = pane.caretOffset()
        val anchor = if (caret == pane.selectionStart) pane.selectionEnd else pane.selectionStart
        return Buffer(document, pane.text.toString(), caret, anchor)
    }

    fun retain(tabs: List<DocumentDeck.Tab>) {
        val files = tabs.filterNot { it.conflict }.mapTo(hashSetOf()) { it.file }
        contents.retain(files)
        positions.keys.retainAll(files)
    }

    fun install(previous: Buffer?, next: Buffer, tabs: List<DocumentDeck.Tab>, reset: Boolean = false) {
        check(!closed)
        retain(tabs)
        val file = next.document.file
        val same = file == bound
        // Saving updates the disk baseline. Reinstalling even identical text
        // would discard undo, selection direction and the live IME connection.
        if (same && !reset && previous?.document?.file == file && previous.text == next.text) return

        val old = bound
        val detached = pane.text
        val keep = previous?.takeIf {
            !same && old == it.document.file && tabs.any { tab -> tab.file == old && !tab.conflict }
        }
        val batch = detached.isInBatchEdit
        if (keep != null) positions[keep.document.file] = Viewport(
            keep.document.version, keep.anchor, keep.caret, pane.offsetX, pane.offsetY)
        val position = positions.remove(file)?.takeIf {
            !reset && !next.document.conflict &&
                (it.version == next.document.version || it.version == next.savedFromVersion) &&
                it.anchor == next.anchor && it.caret == next.caret
        }
        if (reset) contents.discard(file)
        val fresh = contents.take(next.entry())
        pane.bindDocument(file.path, fresh, next.anchor, next.caret, position?.x ?: -1, position?.y ?: -1)
        bound = file
        // setText removes the old listener and resets its batch depth.
        if (old != null) {
            if (keep != null && !batch) contents.park(keep.entry(), detached)
            else contents.release(detached)
        }
    }

    private fun Buffer.entry() = DocumentDeck.Entry(document, text, anchor, caret, savedFromVersion = savedFromVersion)

    override fun close() {
        if (closed) return
        closed = true
        positions.clear()
        contents.close()
        // Android may finish the old IME connection *after* Activity teardown.
        // Sora still reads its last line in updateCursorAnchor. Only detached
        // documents may be released explicitly. Let the view own its final text.
        pane.disposePane()
        bound = null
    }
}
