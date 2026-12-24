package com.nekolaska.ide

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.LuaDefinitions
import com.nekolaska.editor.LuaOutline
import com.nekolaska.editor.LuaReferences
import com.nekolaska.editor.NeLuaRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Locations never carry a mutable Content. The file service rechecks the version
 * when a cross-file target is actually read, including a return to a prior buffer. */
internal class EditorNavigation(private val screen: EditorActivity) {
    private val pane get() = screen.pane
    private val root get() = screen.root
    private val history = ArrayDeque<NeLuaRun.Location>()
    val previous get() = history.lastOrNull()

    fun edited() {
        screen.file?.let(::forget)
    }

    fun forget(file: File) { history.removeAll { it.path == file.path } }

    private fun remember(from: Buffer) {
        val origin = NeLuaRun.Location(from.document.file.path, 1, from.document.version, from.caret,
            draft = if (from.dirty) NeLuaRun.fingerprint(from.text) else null)
        if (history.lastOrNull() == origin) return
        if (history.size == 32) history.removeFirst()
        history.addLast(origin)
    }

    fun back(selected: () -> Unit = {}) {
        val origin = previous ?: return screen.note("没有可返回的位置")
        if (pane.hasComposingText() || pane.text.isInBatchEdit) return screen.note("请先完成当前输入")
        go(origin, returning = true, selected = selected)
    }

    fun go(target: NeLuaRun.Location, returning: Boolean = false, selected: () -> Unit = {}) {
        val before = screen.buffer()
        val draft = target.draft
        fun select() {
            if (returning) {
                if (previous !== target) return screen.note("返回位置已过期")
                history.removeLast()
            }
            if (returning || draft != null || target.version != null) {
                val now = screen.buffer()
                val conflict = now.document.conflict || screen.session.tabs.any { it.selected && it.conflict }
                if (conflict || now.document.file.path != target.path ||
                    !locationMatches(target, now.text, now.dirty, now.document.version)) {
                    return screen.note(if (returning) "返回位置已过期" else "源码已变化，请重新检查")
                }
            }
            if (!returning) remember(before)
            val at = target.offset ?: if (target.column > 0)
                diagnosticOffset(screen.buffer().text, target.line, target.column) else null
            if (at != null) pane.selectOffsets(at, at) else pane.gotoLine(target.line)
            pane.requestFocus()
            selected()
        }
        when {
            before.document.file.path == target.path -> select()
            draft != null -> screen.open(File(target.path), selected = ::select)
            target.version != null -> screen.open(File(target.path), target.version, ::select)
            else -> screen.note("位置已过期，请重新检查")
        }
    }

    fun definition() {
        val from = screen.buffer()
        val id = screen.revision
        val snapshot = pane.sourceSnapshot(from.document.file.path, from.text)
        screen.operation("跳到定义") {
            val overlays = screen.session.snapshot(from).await()
            val drafts = screen.session.drafts
            val lua = withContext(Dispatchers.IO) {
                LuaDefinitions.resolve(root, from.document.file, from.text, from.caret, overlays)
            }
            val java = if (lua == null && from.document.file.extension == "lua") withContext(Dispatchers.IO) {
                screen.apiIndex().definition(root, snapshot, from.caret, overlays)
            } else null
            val hit = lua ?: java?.source
            pane.post {
                if (!screen.current(id) || pane.caretOffset() != from.caret || drafts != screen.session.drafts) return@post
                when {
                    hit != null -> go(NeLuaRun.Location(hit.path, 1, hit.version, hit.offset).withDraft(overlays))
                    java != null -> AndroidApiBrowser(screen).showDefinition(java)
                    else -> screen.note("无法静态确定定义")
                }
            }
        }
    }

    fun outline() {
        val text = screen.buffer().text
        screen.operation("文件大纲") {
            val items = withContext(Dispatchers.Default) { LuaOutline.entries(text, "") }
            if (items.isNullOrEmpty()) screen.note("未找到可定位的声明")
            else {
                val rows = items.take(LuaOutline.MAX_ITEMS)
                choices("文件大纲", rows.map { "L${it.line}    ${it.label}" }) { focus(rows[it].offset) }
            }
        }
    }

    fun references() {
        val from = screen.buffer()
        val requested = screen.revision
        val file = from.document.file
        screen.operation("查找引用") {
            val overlays = screen.session.snapshot(from).await()
            val result = withContext(Dispatchers.IO) { LuaReferences.find(root, file, from.text, from.caret, overlays) }
            if (!screen.current(requested)) return@operation
            if (result == null || result.hits.isEmpty()) {
                screen.note("无法确认此符号的静态引用")
                return@operation
            }
            val names = result.hits.map { hit ->
                val path = hit.file.relativeTo(root).invariantSeparatorsPath
                val role = hit.role?.let { "${describeRole(it.substringBefore(' '))}  " }.orEmpty()
                "$role$path:${hit.line}:${hit.column}"
            }
            val title = "${result.symbol} 的 ${names.size} 处引用" + (if (result.partial) "（部分）" else "")
            choices(title, names) { row ->
                val hit = result.hits[row]
                val id = screen.revision
                screen.operation("核对引用") {
                    val active = screen.buffer()
                    val latest = screen.session.snapshot(active).await()
                    val valid = withContext(Dispatchers.IO) {
                        LuaReferences.confirm(root, active.document.file, result, hit, latest)
                    }
                    if (!valid) screen.note("引用已变化，请重新查找")
                    else pane.post {
                        if (screen.current(id)) go(NeLuaRun.Location(hit.file.path, hit.line, hit.version, hit.offset).withDraft(overlays))
                    }
                }
            }
        }
    }

    fun problems() {
        val id = screen.revision
        val request = screen.problems.begin()
        pane.checkSyntax {
            if (screen.current(id) && screen.problems.pending(request)) {
                screen.problems.file(pane.problemSnapshot(), ::focus)
            }
        }
    }

    private fun choices(title: String, rows: List<String>, select: (Int) -> Unit) {
        val id = screen.revision
        MaterialAlertDialogBuilder(screen).setTitle(title)
            .setItems(rows.toTypedArray()) { _, which -> if (screen.current(id)) select(which) }
            .setNegativeButton("关闭", null).show()
    }

    private fun focus(offset: Int) {
        remember(screen.buffer())
        pane.selectOffsets(offset, offset)
    }
}

// An unsaved tab shares its disk version with other edits. Its offsets belong
// only to the exact source bytes used for this jump or history entry.
/** ECJ counts CRLF as one line break and columns in UTF-16 code units. */
internal fun diagnosticOffset(text: String, line: Int, column: Int): Int? {
    if (line < 1 || column < 1) return null
    var start = 0
    repeat(line - 1) {
        while (start < text.length && text[start] != '\n' && text[start] != '\r') start++
        if (start == text.length) return null
        if (text[start++] == '\r' && text.getOrNull(start) == '\n') start++
    }
    val delta = column - 1
    if (delta > text.length - start) return null
    val offset = start + delta
    for (i in start until offset) if (text[i] == '\r' || text[i] == '\n') return null
    return offset.takeUnless { text.getOrNull(it)?.isLowSurrogate() == true }
}

internal fun locationMatches(target: NeLuaRun.Location, text: String, dirty: Boolean, version: String) =
    if (target.draft != null) NeLuaRun.fingerprint(text) == target.draft
    else !dirty && version == target.version

internal fun describeRole(value: String?) = when (value) {
    "D" -> "声明"
    "W" -> "写入"
    "R" -> "读取"
    "R/W" -> "读写"
    else -> ""
}
