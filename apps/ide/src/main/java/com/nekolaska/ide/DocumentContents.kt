package com.nekolaska.ide

import io.github.rosemoe.sora.text.Content
import java.io.File

/**
 * UI-thread handoff. Take the next entry, bind it with
 * setText(content, true, null), then park the detached previous buffer. The
 * owner releases an evicted/closing editor's active buffer after detaching it.
 * Only detached documents are retained here, never the editor or its callbacks.
 */
internal class DocumentContents(private val capacity: Int = 3, private val units: Int = 1024 * 1024) : AutoCloseable {
    // Equal text (even the same disk digest) must never transfer undo history
    // between files or sessions. The identity token cannot retain the cache.
    private class Owned(val owner: Any, val file: File, text: String) : Content(text)
    private val owner = Any()
    private class Slot(val version: String, val content: Content, val generation: Long)
    private val spares = linkedMapOf<File, Slot>()
    private var closed = false

    init { require(capacity in 1 until DocumentDeck.LIMIT && units > 0) }

    /** The caller supplies the current entry after DocumentDeck's disk/draft checks. */
    fun take(entry: DocumentDeck.Entry): Content {
        check(!closed)
        val cached = spares.remove(entry.file)
        if (cached != null) {
            val content = cached.content
            if (!entry.document.conflict && (cached.version == entry.version || cached.version == entry.savedFromVersion) &&
                cached.generation == content.documentVersion && content.matches(entry.text)) return content
            content.dispose()
        }
        return Owned(owner, entry.file, entry.text).apply { maxUndoStackSize = 100 }
    }

    /** Transfers ownership. A stale handoff must not displace a valid spare. */
    fun park(entry: DocumentDeck.Entry, content: Content) {
        require(content is Owned && content.owner === owner && content.file == entry.file)
        check(content !== spares[entry.file]?.content)
        if (closed || entry.document.conflict || content.isInBatchEdit ||
            content.length > units || !content.matches(entry.text)) {
            content.dispose()
            return
        }
        discard(entry.file)
        spares[entry.file] = Slot(entry.version, content, content.documentVersion)
        while (spares.size > capacity || spares.values.sumOf { it.content.length.toLong() } > units)
            discard(spares.keys.first())
    }

    fun discard(file: File) {
        spares.remove(file)?.content?.dispose()
    }

    fun retain(files: Set<File>) = spares.keys.filterNot { it in files }.forEach(::discard)

    fun release(content: Content) {
        require(content is Owned && content.owner === owner && content !== spares[content.file]?.content)
        content.dispose()
    }

    override fun close() {
        closed = true
        retain(emptySet())
    }

    private fun Content.matches(text: String) = length == text.length && toString() == text

    private fun Content.dispose() {
        isUndoEnabled = false
        release()
    }
}
