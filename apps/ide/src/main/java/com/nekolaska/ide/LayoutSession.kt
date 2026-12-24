package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.LayoutEdits.Edit
import com.nekolaska.editor.LayoutEdits.Model
import com.nekolaska.editor.LayoutEdits.Node

/** One editor revision, no live Views or files. Publish a new session only
 * after its preview succeeds and the originating session is still current. */
internal class LayoutSession private constructor(
    private val original: String,
    val model: Model,
    offset: Int,
    private val history: List<Undo>,
    private val caret: Int
) {
    constructor(model: Model, offset: Int) : this(model.source, model, offset, emptyList(), offset)

    val source: String get() = model.source
    val selected: Node = requireNotNull(model.nodes.singleOrNull { it.start == offset }) { "请重新选择布局控件" }
    val dirty = source != original
    val canUndo get() = history.isNotEmpty()

    fun select(offset: Int) = if (selected.start == offset) this
        else LayoutSession(original, model, offset, history, caret)

    fun edit(name: String, value: String) = edit(model.edit(selected, name, value), selected.start)

    /** The offset is in the candidate, not the previous tree. Insert/move
     * supply Edit.caret, deletion supplies the surviving parent's start. */
    fun edit(edit: Edit, offset: Int): LayoutSession {
        val next = edit.candidate(model)
        if (source == next.source) return select(offset)
        val reverse = Undo(edit.start, edit.start + edit.text.length, source.substring(edit.start, edit.end),
            selected.start, caret)
        // Retain inverse splices rather than whole ASTs. Always allow the last edit to be undone.
        var units = reverse.removed.length
        val keep = history.asReversed().take(MAX_UNDO - 1).takeWhile {
            units += it.removed.length
            units <= MAX_UNITS
        }.asReversed()
        return LayoutSession(original, next, offset, keep + reverse, edit.caret)
    }

    fun undo(): LayoutSession {
        val last = history.lastOrNull() ?: return this
        val previous = LayoutEdits.parse(source.replaceRange(last.start, last.end, last.removed), model.catalog)
        return LayoutSession(original, previous, last.offset, history.dropLast(1), last.caret)
    }

    /** One minimal Sora splice. Prefix/suffix boundaries cannot split an emoji
     * or a two-unit line separator, even if only the second unit changed. */
    fun mergedEdit(): Edit {
        if (!dirty) return Edit(selected.start, selected.start, "", selected.start)
        val length = minOf(original.length, source.length)
        var start = 0
        while (start < length && original[start] == source[start]) start++
        while (original.splitAt(start) || source.splitAt(start)) start--
        var suffix = 0
        while (suffix < length - start && original[original.lastIndex - suffix] == source[source.lastIndex - suffix])
            suffix++
        while (original.splitAt(original.length - suffix) || source.splitAt(source.length - suffix)) suffix--
        val end = source.length - suffix
        return Edit(start, original.length - suffix, source.substring(start, end), caret.coerceIn(start, end))
    }

    private fun String.splitAt(i: Int) = i in 1 until length && (this[i].isLowSurrogate() ||
        this[i - 1] == '\r' && this[i] == '\n' || this[i - 1] == '\n' && this[i] == '\r')

    private class Undo(val start: Int, val end: Int, val removed: String, val offset: Int, val caret: Int)

    private companion object {
        const val MAX_UNDO = 24
        const val MAX_UNITS = 512 * 1024
    }
}
