package com.nekolaska.ide

import com.nekolaska.io.EditorDocument
import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import java.io.File

/** Serial editor queue only. Entries are immutable callback tokens, including on A → B → A. */
internal class DocumentDeck(private val docs: EditorDocuments, private val copies: DraftCopies? = null,
                            private val localHistory: LocalHistory? = null) {
    companion object { const val LIMIT = EditorDocuments.MAX_OPEN }
    class Entry internal constructor(
        val document: EditorDocument,
        val text: String,
        val anchor: Int,
        val caret: Int,
        // A fresh document is the UI binding token on every activation. Keep the
        // original parent identity separately until a parked draft is published.
        internal val baseline: EditorDocument = document,
        // Save All can advance a parked buffer's version while its undo stack stays in the pane cache.
        internal val savedFromVersion: String? = null
    ) {
        val file: File get() = document.file
        val version: String get() = document.version
        val dirty = document.isDirty(text)
        val fingerprint by lazy(LazyThreadSafetyMode.NONE) { if (dirty) DeckHistory.digest(text) else version }

        // A draft can reach disk before its navigation hint is replaced. In that case
        // the saved hint still hashes the text, while this clean entry has a disk version.
        // This comparison restores navigation only; publication always uses baseline.
        fun matchesNavigation(hint: String): Boolean = fingerprint == hint ||
            (!dirty && hint.isNotEmpty() && DeckHistory.digest(text) == hint)
    }

    // Insertion order is tab order. A focus change must not shuffle visible tabs.
    private val slots = linkedMapOf<File, Entry>()
    private val conflicts = mutableSetOf<File>()
    var active: Entry? = null
        private set
    val entries: List<Entry> get() = slots.values.toList()

    fun drafts(): Map<File, String> = java.util.Collections.unmodifiableMap(
        slots.values.filter { it !== active && it.dirty }.associate { it.file to it.text }
    )

    data class Tab(val file: File, val label: String, val dirty: Boolean, val selected: Boolean,
                   val conflict: Boolean = false)

    fun tabs(root: File): List<Tab> {
        val paths = slots.keys.associateWith {
            val path = it.relativeTo(root)
            require(!path.startsWith(".."))
            path.invariantSeparatorsPath.split('/')
        }
        return slots.values.map { entry ->
            val parts = paths.getValue(entry.file)
            val depth = (1..parts.size).firstOrNull { n ->
                paths.values.none { it !== parts && it.takeLast(n) == parts.takeLast(n) }
            }
            // main.lua at the root can be a suffix of another file's full path.
            val label = depth?.let { parts.takeLast(it).joinToString("/") }
                ?: "./" + parts.joinToString("/")
            Tab(entry.file, label, entry.dirty, current(entry), entry.document.conflict || entry.file in conflicts)
        }
    }

    private fun focus(entry: Entry): Entry {
        slots[entry.file] = entry
        active = entry
        return entry
    }

    fun current(entry: Entry) = active === entry

    private fun requireActive(entry: Entry) {
        if (!current(entry)) throw EditorDocumentConflict("编辑内容已切换，请重试")
    }

    private fun eviction(file: File): File? {
        if (file in slots || slots.size < LIMIT) return null
        return slots.values.firstOrNull { !it.dirty && !current(it) }?.file
            ?: active?.takeUnless { it.dirty }?.file
            ?: throw EditorDocumentConflict("已打开 $LIMIT 个文件且均有更改，请先保存或关闭一个文件")
    }

    private fun remove(file: File) {
        slots.remove(file)
        conflicts.remove(file)
    }

    /** A process can stop after a draft reaches disk but before its tab hint is replaced. */
    fun resume(rows: List<DeckHistory.Row>, preferred: File?, main: File, config: File): Entry {
        val affected = docs.batchDrafts()
        val extra = affected.filter { file -> rows.none { it.file == file } }
            .map { DeckHistory.Row(it, false, "", 0, 0) }
        val hints = if (rows.size + extra.size <= LIMIT) rows + extra
            else (rows + extra).sortedByDescending { it.file in affected }
        val last = docs.resumeFile()
        val missing = if (last != null && hints.none { it.file == last }) {
            try { docs.open(last).takeIf { it.dirty } } catch (_: Exception) { null }
        } else null
        restore(hints, preferred, missing)?.let { return it }
        // A last-file hint may now point at binary or corrupt bytes. Still allow
        // opening a valid sibling so that the user can recover their work.
        for (candidate in listOfNotNull(last, main).distinct()) {
            if (candidate != config) try { return open(candidate) } catch (_: Exception) { }
        }
        return open(config)
    }

    /** Only navigation is restored. Re-enter the project guard for every path,
     * preferring a newer recovery draft to an obsolete selection hint. */
    fun restore(rows: List<DeckHistory.Row>, preferred: File? = null) = restore(rows, preferred, null)

    fun historySaved() = docs.acknowledgeBatch()

    private fun restore(rows: List<DeckHistory.Row>, preferred: File?, missing: EditorDocument?): Entry? {
        check(slots.isEmpty())
        val limit = if (preferred != null && rows.none { it.file == preferred }) LIMIT - 1 else LIMIT
        for (row in rows.take(limit)) {
            val doc = try { docs.open(row.file) } catch (_: Exception) { continue }
            val entry = Entry(doc, doc.text, doc.cursor, doc.cursor)
            val matches = entry.matchesNavigation(row.fingerprint)
            if (!matches && !entry.dirty) continue
            focus(entry)
            if (matches && row.anchor in 0..doc.text.length && row.caret in 0..doc.text.length) {
                update(entry, doc.text, row.anchor, row.caret)
            }
        }
        // A ninth tab may have replaced a clean tab just before the process stopped.
        // Only the recovered records, not the old tab hints, tell us which ones are clean.
        if (missing != null && missing.file !in slots) {
            val capacity = if (preferred == missing.file) LIMIT else limit
            if (slots.size >= capacity)
                slots.values.firstOrNull { !it.dirty && it.file != preferred }?.let { remove(it.file) }
            if (slots.size < capacity) focus(Entry(missing, missing.text, missing.cursor, missing.cursor))
        }
        if (preferred != null && preferred !in slots) return open(preferred)
        val selected = preferred ?: missing?.file?.takeIf { it in slots } ?: rows.firstOrNull { it.selected }?.file
        val next = selected?.let(slots::get) ?: active ?: return null
        focus(next)
        // Opening siblings also updates the legacy last-file hint.
        checkpoint(next)
        return next
    }

    fun open(file: File, expectedVersion: String? = null): Entry {
        val evict = eviction(file)
        active?.let(::checkpoint)
        // Re-read through the project guard even on a cache hit. A versioned jump
        // must never attach to uncommitted text or to a replaced disk file.
        val opened = docs.open(file, expectedVersion)
        val old = slots[opened.file]
        if (old != null && old.dirty && (old.text != opened.text || opened.dirty && old.version != opened.version)) {
            conflicts.add(old.file)
            preserve(old)
            throw EditorDocumentConflict("原草稿已被其他会话更新，当前编辑内容已保留")
        }
        val same = old?.takeIf { it.text == opened.text }
        // Retain the original parent identity for a live draft across switches.
        val baseline = if (same != null && same.dirty && opened.dirty && !opened.conflict &&
            same.version == opened.version) same.baseline else opened
        val savedFrom = same?.takeIf { !opened.conflict && !opened.dirty && !it.dirty &&
            it.version == opened.version && it.file !in conflicts }?.savedFromVersion
        val entry = Entry(opened, opened.text, same?.anchor ?: opened.cursor, same?.caret ?: opened.cursor,
            baseline, savedFrom)
        if (old == null && evict != null) remove(evict)
        if (!entry.dirty) conflicts.remove(entry.file)
        return focus(entry)
    }

    fun update(entry: Entry, text: String, anchor: Int, caret: Int): Entry {
        requireActive(entry)
        fun position(offset: Int): Int {
            val at = offset.coerceIn(0, text.length)
            return if (at in 1 until text.length && text[at].isLowSurrogate()) at - 1 else at
        }
        val start = position(anchor)
        val end = position(caret)
        if (entry.anchor == start && entry.caret == end && entry.text == text) return entry
        return focus(Entry(entry.document, text, start, end, entry.baseline))
    }

    fun checkpoint(entry: Entry) {
        requireActive(entry)
        track(entry) { docs.draft(entry.baseline, entry.text, entry.caret) }
    }

    // A parked tab may lose its private record to another window even when
    // untouched in this window. Recheck it on background/exit, not per keystroke.
    fun suspendEditing(entry: Entry) {
        requireActive(entry)
        var failure: Exception? = null
        for (other in entries) if (other !== entry && other.dirty) {
            try { preserve(other) } catch (e: Exception) { failure = e }
        }
        checkpoint(entry)
        failure?.let { throw it }
    }

    private fun preserve(entry: Entry) {
        if (copies == null || !entry.dirty) return
        if (try { docs.recoveryMatches(entry.baseline, entry.text) } catch (_: Exception) { false }) return
        conflicts.add(entry.file)
        copies.retain(entry)
    }

    private inline fun <T> track(entry: Entry, work: () -> T): T = try {
        work()
    } catch (failure: Exception) {
        if (failure is EditorDocumentConflict) conflicts.add(entry.file)
        preserve(entry)
        throw failure
    }

    private fun publish(entry: Entry): Entry {
        val saved = track(entry) { docs.save(entry.baseline, entry.text, entry.caret) }
        // Record only successful saves, including siblings published before a save-all conflict.
        val prior = entry.baseline.original
        if (prior != null && prior != entry.text) localHistory?.record(entry.file, prior)
        conflicts.remove(entry.file)
        return Entry(saved, saved.text, entry.anchor, saved.cursor,
            savedFromVersion = if (entry !== active) entry.version else null)
    }

    fun save(entry: Entry): Entry {
        requireActive(entry)
        return focus(publish(entry))
    }

    /** Each successful publication is final. Preserve the active handle until all siblings succeed. */
    fun saveAll(entry: Entry): Entry {
        requireActive(entry)
        val pending = entries.filter { it !== entry && it.dirty }
        if (pending.isEmpty()) {
            if (entry.dirty) return save(entry)
            checkpoint(entry)
            return entry
        }
        checkpoint(entry)
        try {
            for (other in pending) slots[other.file] = publish(other)
            if (entry.dirty) return save(entry)
            checkpoint(entry) // restore the resume target after sibling saves
            return entry
        } catch (failure: Exception) {
            try { checkpoint(entry) } catch (restore: Exception) { failure.addSuppressed(restore) }
            throw failure
        }
    }

    fun reload(entry: Entry): Entry {
        requireActive(entry)
        val fresh = track(entry) { docs.reload(entry.baseline) }
        conflicts.remove(entry.file)
        return focus(Entry(fresh, fresh.text, fresh.cursor, fresh.cursor))
    }

    fun create(entry: Entry, file: File, copy: Boolean): Entry {
        requireActive(entry)
        if (file in slots) throw EditorDocumentConflict("目标文件已经打开")
        if (copy) {
            val saved = docs.saveAs(entry.baseline, file, entry.text, entry.caret)
            copies?.released(entry.file, saved.text)
            // Save As retires the source document. Replace its tab in place.
            val replacement = Entry(saved, saved.text, entry.anchor, saved.cursor)
            val next = entries.map { if (it === entry) replacement else it }
            conflicts.remove(entry.file)
            slots.clear()
            next.associateByTo(slots) { it.file }
            return focus(replacement)
        }
        val evict = eviction(file)
        checkpoint(entry)
        val created = docs.create(file, "", 0)
        if (evict != null) remove(evict)
        return focus(Entry(created, created.text, created.cursor, created.cursor))
    }

    /** Caller confirms retaining a dirty draft. Never discard a private recovery record here. */
    fun close(entry: Entry, target: File): Entry {
        requireActive(entry)
        val closing = slots[target] ?: throw EditorDocumentConflict("文件已经关闭")
        if (slots.size == 1) throw EditorDocumentConflict("请至少保留一个打开的文件")
        val next = if (target == entry.file) {
            val order = slots.keys.toList()
            val index = order.indexOf(target)
            open(order.getOrNull(index + 1) ?: order[index - 1])
        } else {
            // A second editor may have replaced this parked recovery record.
            // Verify ownership before dropping the last in-memory copy.
            if (closing.dirty) track(closing) { docs.draft(closing.baseline, closing.text, closing.caret) }
            checkpoint(entry)
            entry
        }
        remove(target)
        return next
    }

    private class Undo(val before: Map<File, ProjectReplacement.Edit>, val after: List<Entry>)
    private var undo: Undo? = null
    val replacementFiles get() = undo?.takeIf { last ->
        last.after.all { target -> slots[target.file]?.let { now ->
            now.baseline === target.baseline && now.text == target.text && target.file !in conflicts
        } == true }
    }?.before?.keys?.toList().orEmpty()

    fun preview(entry: Entry, request: ProjectReplacement): ProjectReplacement.Preview {
        val hits = request.scan(docs.tree.root, snapshot(entry))
        val pins = hits.map { File(it.location.path) }.distinct().associateWith { file ->
            val tab = slots[file]
            if (file in conflicts || tab != null && hits.first { it.location.path == file.path }.location.version != tab.version)
                throw EditorDocumentConflict("${file.name} 已变化，请重新打开")
            docs.pinDraft(file, tab?.baseline)
        }
        return ProjectReplacement.Preview(request, entries, hits, pins)
    }

    fun replace(entry: Entry, preview: ProjectReplacement.Preview, selected: Set<File>): Entry {
        requireActive(entry)
        preview.checkSelection(selected)
        if (entries != preview.entries || preview.request.scan(docs.tree.root, snapshot(entry)) != preview.hits)
            throw EditorDocumentConflict("查找结果已变化，请重新预览")
        val before = linkedMapOf<File, ProjectReplacement.Edit>()
        val anchors = mutableMapOf<File, Int>()
        val changes = selected.map { file ->
            val tab = slots[file]
            val hits = preview.groups.getValue(file)
            EditorDocuments.DraftChange(file, tab?.baseline, preview.pins.getValue(file),
                requireNotNull(hits.first().location.version), tab?.text) { text, cursor ->
                val original = ProjectReplacement.Edit(text, tab?.anchor ?: cursor, tab?.caret ?: cursor)
                before[file] = original
                val next = preview.request.edit(text, hits, original.anchor, original.caret)
                anchors[file] = next.anchor
                next.text to next.caret
            }
        }
        val updated = applyDrafts(changes, anchors)
        undo = Undo(before, updated)
        return focus(slots.getValue(entry.file))
    }

    fun undoReplacement(entry: Entry): Entry {
        requireActive(entry)
        val last = undo ?: throw EditorDocumentConflict("没有可撤销的工程替换")
        val changes = last.after.map { target ->
            val file = target.file
            val now = slots[file]
            if (now == null || now.text != target.text || now.version != target.version ||
                now.baseline !== target.baseline || file in conflicts)
                throw EditorDocumentConflict("${file.name} 已变化，无法整体撤销")
            val old = last.before.getValue(file)
            EditorDocuments.DraftChange(file, now.baseline, docs.pinDraft(file, now.baseline),
                now.version, now.text) { _, _ -> old.text to old.caret }
        }
        applyDrafts(changes, last.before.mapValues { it.value.anchor })
        undo = null
        return focus(slots.getValue(entry.file))
    }

    private fun applyDrafts(changes: List<EditorDocuments.DraftChange>, anchors: Map<File, Int>): List<Entry> {
        val docsAfter = try { docs.changeDrafts(changes) } catch (failure: Exception) {
            for (change in changes) try { slots[change.file]?.let(::preserve) }
            catch (copy: Exception) { failure.addSuppressed(copy) }
            throw failure
        }
        return docsAfter.map { doc ->
            Entry(doc, doc.text, anchors.getValue(doc.file), doc.cursor).also { slots[doc.file] = it }
        }
    }

    /** Freeze all overlays on the same queue as editor saves. No project writes. */
    fun snapshot(entry: Entry): Map<File, String> {
        requireActive(entry)
        checkpoint(entry)
        val overlays = linkedMapOf<File, String>()
        try {
            for (item in entries.filter { it !== entry && it.dirty } + entry) {
                track(item) {
                    // Compare the private record as well as its contents. A → B → A
                    // in another editor still invalidates a stale checkpoint.
                    if (item !== entry) docs.draft(item.baseline, item.text, item.caret)
                    val checked = docs.open(item.file)
                    if (item.document.conflict || checked.conflict || checked.version != item.version ||
                        checked.text != item.text || item.file in conflicts)
                        throw EditorDocumentConflict("文件或草稿已变化，请重新打开 ${item.file.name}")
                    overlays[item.file] = item.text
                }
            }
        } catch (failure: Exception) {
            try { checkpoint(entry) } catch (restore: Exception) { failure.addSuppressed(restore) }
            throw failure
        }
        return java.util.Collections.unmodifiableMap(overlays)
    }
}
