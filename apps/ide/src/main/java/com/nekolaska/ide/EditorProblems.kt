package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.nekolaska.editor.EditorDiagnostics
import com.nekolaska.editor.NeLuaRun
import github.znzsofficial.neluaj.R

/** One bottom panel. Only current diagnostics retain navigation, logs can outlive the source. */
internal class EditorProblems(private val screen: EditorActivity) {
    private enum class Section(val label: String) { ISSUES("问题"), FIND("查找"), OUTPUT("输出"), DEBUG("调试") }
    private var section = Section.ISSUES
    private var generation = 0L
    private var revision = -1L
    private var select: ((NeLuaRun.Location, String) -> Unit)? = null
    private var diagnostics: ProblemRows? = null
    private var sourceCount = 0
    private val issueCount get() = diagnostics?.locations ?: sourceCount
    private var projectScope = false
    private val log = screen.session.output
    var onRerun: ((Boolean) -> Unit)? = null
    private var redrawPending = false
    var onOutputLocation: ((NeLuaRun.Location, String, Boolean) -> Unit)? = null
    val findPanel = FrameLayout(screen).apply { visibility = View.GONE }
    var onSearchSourceChanged: (() -> Unit)? = null
    private val summary = screen.label("", 12, R.color.subtle).oneLine()
    private fun scopeChoice(title: String, action: EditorBar.Action) =
        screen.textAction(title) { if (screen.ready()) screen.execute(action) }.apply { textSize = 13f }
    private val currentFile = scopeChoice("本文件", EditorBar.Action.ISSUES)
    private val wholeProject = scopeChoice("检查工程", EditorBar.Action.CHECK)
    private fun outputAction(title: String, action: () -> Unit) = screen.textAction(title, {
        if (outputExpanded()) action()
    }).apply {
        textSize = 13f
        setPadding(screen.dp(6), paddingTop, screen.dp(6), paddingBottom)
    }
    private val filterAction = outputAction("过滤") { toggleFilter() }
    private val rerunAction = outputAction("重新运行") {
        if (screen.ready()) log.rerunPack?.let { onRerun?.invoke(it) }
    }
    private val copyAction = outputAction("复制") { copyOutput(EditorOutput.copyText(rows.items)) }
    private val metadata = screen.stack(true).apply {
        pad(10, 0)
        place(currentFile, WRAP, screen.dp(48))
        place(wholeProject, WRAP, screen.dp(48))
        place(summary, 0, WRAP, 1f)
        place(rerunAction, WRAP, screen.dp(48))
        place(filterAction, WRAP, screen.dp(48))
        place(copyAction, WRAP, screen.dp(48))
    }
    private val query = screen.inlineInput("过滤输出").apply {
        this.filters = arrayOf(android.text.InputFilter.LengthFilter(EditorOutput.MAX_EVENT_UNITS))
        setOnEditorActionListener { _, _, _ -> filter(); true }
    }
    private val onlyErrors = MaterialCheckBox(screen).apply { text = "只看错误"; textSize = 13f }
    private var filtering = false
    private val filters = screen.stack(true).apply {
        visibility = View.GONE
        pad(10, 0)
        place(query, 0, screen.dp(48), 1f)
        place(onlyErrors, WRAP, screen.dp(48))
        place(outputAction("重置") { query.setText(""); onlyErrors.isChecked = false; filter() }, WRAP, screen.dp(48))
        place(outputAction("应用") { filter() }, WRAP, screen.dp(48))
    }
    private val debugSource = screen.label("", 14, bold = true)
    private val debugAction = screen.primary("调试当前脚本", R.drawable.ic_play) {
        if (screen.ready()) screen.execute(EditorBar.Action.DEBUG)
    }
    private val plainDebug = screen.textAction("标准 Lua") { screen.debugScript(project = false) }
    private val debugger = ScrollView(screen).apply {
        visibility = View.GONE
        addView(screen.stack().apply {
            pad(16, 8)
            place(debugSource)
            place(screen.label("NeLua 包含未保存的模块，标准 Lua 仅运行当前文件。隔离调试不加载 Android 页面或 Java。", 13, R.color.subtle).apply { pad(0, 6) })
            place(screen.stack(true).apply {
                place(debugAction, 0, WRAP, 1f)
                place(plainDebug, WRAP)
            })
        })
    }
    private val arrow = screen.iconButton(R.drawable.ic_chevron, "展开问题", R.color.subtle) { toggle() }
    private val tabs = Section.values().associateWith { Tab(it) }
    private val rows = Rows()
    private val list = ListView(screen)
    private val review = ProblemReview(screen)
    val view: WorkbenchPanel = with(screen) {
        WorkbenchPanel(screen) { open -> if (open) activate(section) else expand(false) }.apply {
            background = shape(R.color.base).apply {
                val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            place(stack().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener { toggle() }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                place(View(screen).apply { background = shape(R.color.subtle, 3).apply { alpha = 135 } }, dp(36), dp(4))
                (getChildAt(0).layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
                place(stack(true).apply {
                    pad(6, 0)
                    for (tab in tabs.values) place(tab, 0, dp(48), if (tab.target == Section.ISSUES) 1.2f else 1f)
                    place(arrow, dp(48), dp(48))
                })
            }, FILL, header)
            place(View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }, FILL, 1)
            place(metadata.apply { visibility = View.GONE }, FILL, dp(48))
            place(filters, FILL, dp(48))
            place(list.apply { visibility = View.GONE }, FILL, 0, 1f)
            place(review, FILL, 0, 1f)
            place(findPanel, FILL, 0, 1f)
            place(debugger, FILL, 0, 1f)
        }
    }

    fun compact(value: Boolean) = view.compact(value)

    fun count(total: Int) {
        if (sourceCount == total) return
        sourceCount = total.coerceAtLeast(0)
        tabs.getValue(Section.ISSUES).refresh()
    }

    private inner class Tab(val target: Section) : LinearLayout(screen) {
        private val caption = screen.label(target.label, 14, bold = true).oneLine()
        private val badge = screen.label("", 11, R.color.subtle).apply {
            pad(6, 1)
            background = screen.shape(R.color.muted, 10)
            visibility = GONE
        }
        private val line = View(screen).apply { setBackgroundColor(screen.ideColor(R.color.primary)) }
        init {
            orientation = VERTICAL
            ripple()
            pad(3, 0)
            place(screen.stack(true).apply {
                gravity = Gravity.CENTER
                place(caption, WRAP)
                place(badge, WRAP)
            }, FILL, 0, 1f)
            place(line, FILL, screen.dp(3))
            setOnClickListener {
                if (!screen.ready()) return@setOnClickListener
                if (view.expanded && target == section) expand(false) else activate(target)
            }
        }

        fun refresh() {
            isSelected = target == section
            line.visibility = if (isSelected) VISIBLE else INVISIBLE
            caption.setTextColor(screen.ideColor(if (isSelected) R.color.primary else R.color.subtle))
            val count = issueCount
            badge.text = if (count > 99) "99+" else count.toString()
            contentDescription = if (target == Section.ISSUES && count > 0) "问题，$count 项" else target.label
            updateBadge()
        }
        private fun updateBadge() {
            val room = width - paddingLeft - paddingRight - badge.paddingLeft - badge.paddingRight
            badge.visibility = if (target == Section.ISSUES && issueCount > 0 &&
                room >= caption.paint.measureText(target.label) + badge.paint.measureText(badge.text.toString())) VISIBLE else GONE
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateBadge()
        }
    }

    init {
        tabs.values.forEach { it.refresh() }
        arrow.rotation = 180f
        list.adapter = rows
        list.divider = null
        list.pad(12, 0)
        list.setOnItemClickListener { _, tile, position, _ ->
            val row = rows.items.getOrNull(position) ?: return@setOnItemClickListener
            if (tile.tag !== row) return@setOnItemClickListener
            if (!screen.ready()) return@setOnItemClickListener
            if (!screen.current(revision)) {
                clear()
                screen.note("源码已变化，请重新检查")
            } else if (row.location == null) {
                showDetail(row)
            } else {
                expand(false)
                if (section == Section.OUTPUT) onOutputLocation?.invoke(row.location, row.detail, row.error)
                else select?.invoke(row.location, row.detail)
            }
        }
        list.setOnItemLongClickListener { _, tile, position, _ ->
            val row = rows.items.getOrNull(position) ?: return@setOnItemLongClickListener false
            if (tile.tag !== row) return@setOnItemLongClickListener false
            if (screen.current(revision)) showDetail(row)
            true
        }
    }

    private fun toggleFilter() {
        filtering = !filtering
        metadata.visibility = if (filtering) View.GONE else View.VISIBLE
        filters.visibility = if (filtering) View.VISIBLE else View.GONE
        if (filtering) query.requestFocus() else screen.pane.requestFocus()
    }

    private fun filter() {
        if (!outputExpanded() || !filtering) return
        if (log.applyFilter(log.run, EditorOutput.Filter(query.text.toString(), onlyErrors.isChecked))) {
            toggleFilter()
            scroll.remove(Section.OUTPUT)
            render(log.snapshot(screen.revision), true)
        }
    }

    private fun copyOutput(text: String) {
        val clipboard = screen.getSystemService(ClipboardManager::class.java) ?: return screen.note("剪贴板不可用")
        clipboard.setPrimaryClip(ClipData.newPlainText("NeLua 输出", text))
        screen.note("已复制")
    }

    private fun showDetail(row: ProblemRows.Row) {
        if (section != Section.OUTPUT) return previewIssue(row)
        val dialog = MaterialAlertDialogBuilder(screen).setTitle(row.label).setMessage(row.detail)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton("复制原文") { _, _ -> copyOutput(row.detail) }
        EditorOutput.digest(row.detail)?.let { digest ->
            dialog.setNeutralButton("复制 SHA-256") { _, _ -> copyOutput(digest) }
        }
        dialog.show()
    }

    fun begin(): Long {
        scroll.remove(Section.ISSUES)
        diagnostics = null
        projectScope = false
        select = null
        open(Section.ISSUES)
        return generation
    }

    fun pending(request: Long) = request == generation

    private fun previewIssue(row: ProblemRows.Row) {
        val pane = screen.pane
        val id = revision
        val request = generation
        fun current() = screen.ready() && screen.current(id) && pending(request) &&
            section == Section.ISSUES && view.expanded && row in rows.items
        fun stale() = screen.note("诊断已变化，请重新检查本文件")
        if (!current()) return stale()
        val back: () -> Unit = { if (current()) open(Section.ISSUES) }
        val locate: (() -> Unit)? = row.location?.let { location ->
            {
                if (current()) {
                    expand(false)
                    select?.invoke(location, row.detail)
                } else stale()
                Unit
            }
        }
        if (row.fix == null) review.present(row, row.label, back, locate)
        else {
            val fix = row.currentFix(screen.file, pane.problemSnapshot()) ?: return stale()
            val source = pane.text
            val version = source.documentVersion
            val change = fix.preview(source) ?: return stale()
            val point = source.indexer.getCharPosition(fix.start)
            val position = "${screen.file?.name}:${point.line + 1}:${point.column + 1}"
            review.present(row, position, back, locate, change) {
                if (!current() || projectScope || pane.text !== source || source.documentVersion != version ||
                    row.currentFix(screen.file, pane.problemSnapshot()) !== fix)
                    return@present stale()
                if (!pane.isEditable || pane.hasComposingText() || source.isInBatchEdit)
                    return@present screen.note("请先完成当前输入")
                if (!pane.applyProblemFix(fix)) return@present stale()
                pane.requestFocus()
                val applied = screen.revision
                val after = source.documentVersion
                Snackbar.make(pane, "已应用修复", Snackbar.LENGTH_LONG).setAnchorView(screen.messageAnchor)
                    .setAction("撤销") {
                        if (screen.ready() && screen.current(applied) && pane.text === source &&
                            source.documentVersion == after && pane.isEditable && !source.isInBatchEdit &&
                            !pane.hasComposingText() && pane.canUndo()) screen.execute(EditorBar.Action.UNDO)
                        else screen.note("编辑状态已变化，请使用工具栏撤销")
                    }.show()
            }
        }
        remember()
        metadata.visibility = View.GONE
        list.visibility = View.GONE
        view.showBody(true, screen.dp(if (row.fix == null) 190 else 288), fitForm = true)
    }

    fun restoreOutput() {
        query.setText(log.filter.text)
        onlyErrors.isChecked = log.filter.errorsOnly
        if (log.expanded && log.run != 0L) showOutput()
    }

    fun startOutput(pack: Boolean): Long {
        val run = log.start(pack, screen.revision)
        scroll.remove(Section.OUTPUT)
        filtering = false
        query.setText("")
        onlyErrors.isChecked = false
        log.append(run, "正在准备工程快照…")
        showOutput()
        return run
    }

    fun output(run: Long, message: String, hit: NeLuaRun.Location? = null, error: Boolean = false) {
        log.append(run, message, hit, error)
    }

    fun outputChanged() {
        if (!outputExpanded() || redrawPending) return
        redrawPending = true
        view.post {
            redrawPending = false
            if (outputExpanded() && screen.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                render(log.snapshot(screen.revision), false)
        }
    }

    fun returnedToEditor() {
        if (outputExpanded()) render(log.snapshot(screen.revision), true)
    }

    private fun outputExpanded() = section == Section.OUTPUT &&
        view.visibility == View.VISIBLE && list.visibility == View.VISIBLE

    fun showOutput() = open(Section.OUTPUT)
    private var searchHeight: Int? = null

    fun showSearch(heightDp: Int? = null) {
        searchHeight = heightDp
        open(Section.FIND)
    }

    fun file(items: List<EditorDiagnostics.Problem>?, focus: (Int) -> Unit) {
        val file = screen.file ?: return
        scroll.remove(Section.ISSUES)
        diagnostics = when {
            items == null -> ProblemRows("此文件暂时无法检查", emptyList())
            items.isEmpty() -> ProblemRows("未发现文件问题", emptyList())
            else -> ProblemRows.file(file, items)
        }
        projectScope = false
        select = { location, _ -> location.offset?.let(focus) }
        open(Section.ISSUES)
    }

    fun project(report: String, hit: NeLuaRun.Location?, detail: String?,
                members: List<EditorDiagnostics.MissingMember>, select: (NeLuaRun.Location, String) -> Unit) {
        val file = screen.file ?: return
        scroll.remove(Section.ISSUES)
        diagnostics = ProblemRows.project(screen.root, file, report, hit, detail, members)
        projectScope = true
        this.select = select
        open(Section.ISSUES)
    }

    private fun activate(target: Section) {
        if (!screen.ready()) {
            expand(false)
            return
        }
        when {
            target == Section.ISSUES && diagnostics == null -> screen.execute(EditorBar.Action.ISSUES)
            target == Section.FIND && findPanel.childCount == 0 -> screen.execute(EditorBar.Action.FIND)
            else -> open(target)
        }
    }

    private val scroll = mutableMapOf<Section, ProblemRows.Anchor>()
    private fun remember() {
        if (list.visibility != View.VISIBLE || list.childCount == 0) return
        val first = list.firstVisiblePosition
        val row = rows.items.getOrNull(first) ?: return
        if (list.getChildAt(0).tag !== row) return
        scroll[section] = ProblemRows.Anchor(row.label, first, list.getChildAt(0).top, rows.items.lastOrNull { it.error }?.label)
    }

    private fun open(target: Section) {
        generation++
        if (section != target) remember()
        if (findPanel.hasFocus() && target != Section.FIND || filters.hasFocus() && target != Section.OUTPUT)
            screen.pane.requestFocus()
        section = target
        tabs.values.forEach { it.refresh() }
        expand(true)
    }

    private fun render(data: ProblemRows, reset: Boolean) {
        val output = section == Section.OUTPUT
        val anchor = if (reset) scroll.remove(section) else null
        val oldIndex = anchor?.indexIn(data.rows)
        val focus = if (output && oldIndex == null) EditorOutput.focus(rows.items, data.rows, reset,
            list.lastVisiblePosition >= rows.count - 1) else null
        revision = screen.revision
        for (choice in listOf(currentFile, wholeProject)) {
            choice.visibility = if (output) View.GONE else View.VISIBLE
            choice.isSelected = (choice === wholeProject) == projectScope
            choice.setTextColor(screen.ideColor(if (choice.isSelected) R.color.primary else R.color.subtle))
        }
        filterAction.visibility = if (output) View.VISIBLE else View.GONE
        rerunAction.visibility = if (output && log.rerunPack != null && onRerun != null) View.VISIBLE else View.GONE
        rerunAction.text = if (log.rerunPack == true) "重新打包" else "重新运行"
        rerunAction.contentDescription = "使用当前工程和编辑内容" + rerunAction.text
        copyAction.visibility = filterAction.visibility
        filterAction.text = when {
            log.filter.errorsOnly && log.filter.text.isEmpty() -> "只看错误"
            log.filter.active -> "已过滤"
            else -> "过滤"
        }
        copyAction.isEnabled = data.rows.isNotEmpty()
        copyAction.alpha = if (copyAction.isEnabled) 1f else 0.45f
        copyAction.contentDescription = "复制当前输出，共 ${data.rows.size} 条"
        summary.gravity = if (output) Gravity.START else Gravity.END
        summary.text = when {
            output -> data.title
            data.locations == 0 && projectScope -> "查看完整报告"
            data.locations == 0 -> data.title
            else -> listOfNotNull(
                data.errors.takeIf { it > 0 }?.let { "$it 个错误" },
                (data.locations - data.errors).takeIf { it > 0 }?.let { "$it 个提示" }
            ).joinToString("    ")
        }
        summary.setTextColor(screen.ideColor(if (data.errors > 0) R.color.error_ink else R.color.subtle))
        rows.items = data.rows
        rows.notifyDataSetChanged()
        // Leave room for the second diagnostic line, source and repair action on narrow screens.
        val rowHeight = if (!output && rows.count == 1) 88 else 64
        view.showBody(true, screen.dp(48 + rows.count.coerceIn(1, 3) * rowHeight))
        if (oldIndex != null) {
            list.setSelectionFromTop(oldIndex, anchor.offset)
        } else if (focus != null) {
            val run = log.run
            val opened = generation
            val label = data.rows[focus].label
            list.post {
                if (opened == generation && log.run == run && outputExpanded() && rows.items.getOrNull(focus)?.label == label)
                    list.setSelection(focus)
            }
        }
        else if (reset) list.setSelection(0)
    }

    private fun toggle() {
        if (view.expanded) expand(false) else if (screen.ready()) activate(section)
    }

    private fun expand(open: Boolean) {
        if (review.visibility == View.VISIBLE) review.dismiss()
        val search = section == Section.FIND
        val debug = section == Section.DEBUG
        if (!open) {
            generation++
            remember()
            if (findPanel.hasFocus() || filters.hasFocus()) screen.pane.requestFocus()
        }
        val showList = open && !search && !debug
        log.expanded = open && section == Section.OUTPUT
        val filter = showList && section == Section.OUTPUT && filtering
        findPanel.visibility = if (open && search) View.VISIBLE else View.GONE
        debugger.visibility = if (open && debug) View.VISIBLE else View.GONE
        metadata.visibility = if (showList && !filter) View.VISIBLE else View.GONE
        filters.visibility = if (filter) View.VISIBLE else View.GONE
        list.visibility = if (showList) View.VISIBLE else View.GONE
        if (showList) {
            val data = if (section == Section.OUTPUT) log.snapshot(screen.revision)
                else diagnostics ?: ProblemRows("正在检查…", emptyList())
            render(data, true)
        } else {
            if (open && debug) refreshDebug()
            view.showBody(open, screen.dp(if (debug) 166 else searchHeight ?: 192),
                fitForm = open && search && searchHeight != null)
        }
        arrow.rotation = if (open) 0f else 180f
        arrow.contentDescription = (if (open) "折叠" else "展开") + section.label
        arrow.tooltipText = arrow.contentDescription
    }

    fun hide(): Boolean {
        if (!view.expanded) return false
        if (review.visibility == View.VISIBLE && diagnostics != null) {
            open(Section.ISSUES)
            return true
        }
        if (section == Section.OUTPUT && filtering) {
            toggleFilter()
            return true
        }
        expand(false)
        return true
    }

    private fun refreshDebug() {
        val file = screen.file
        if (debugSource.tag == file && debugSource.text.isNotEmpty()) return
        debugSource.tag = file
        val supported = file?.extension == "lua"
        debugSource.text = if (supported) file.relativeTo(screen.root).invariantSeparatorsPath
            else "请先打开 Lua 文件"
        debugAction.isEnabled = supported
        plainDebug.isEnabled = supported
    }

    fun clear(keepOutput: Boolean = false) {
        generation++
        onSearchSourceChanged?.invoke()
        val hadDiagnostics = diagnostics != null
        val freshOutput = log.revision != null
        if (!keepOutput) log.invalidate()
        select = null
        diagnostics = null
        scroll.remove(Section.ISSUES)
        if (hadDiagnostics) tabs.getValue(Section.ISSUES).refresh()
        if (debugger.visibility == View.VISIBLE)
            view.post { if (!screen.isDestroyed) refreshDebug() }
        if (outputExpanded()) {
            // Keep rerun, filters and copy available while editing. Replace navigable
            // rows once, not on every IME update; no old callbacks remain attached.
            revision = screen.revision
            if (freshOutput) {
                render(log.snapshot(revision), false)
            }
            return
        }
        revision = -1L
        if (rows.items.isNotEmpty()) {
            rows.items = emptyList()
            rows.notifyDataSetChanged()
        }
        if (section == Section.ISSUES) hide()
    }

    private inner class Rows : BaseAdapter() {
        var items = emptyList<ProblemRows.Row>()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
            (recycled as? Tile ?: Tile()).apply { bind(getItem(position)) }
    }

    private inner class Tile : LinearLayout(screen) {
        private val source = screen.label("", 12, R.color.subtle).oneLine()
        private val suggestion = screen.label("", 12, R.color.primary, true).oneLine()
        private val body = screen.label("", 14)
        private val repair = screen.textAction("修复") {
            (this@Tile.tag as? ProblemRows.Row)?.let(::previewIssue)
        }.apply {
            textSize = 13f
            isFocusable = false
        }
        private val icon = ImageView(screen)
        private val arrow = ImageView(screen).apply {
            setImageResource(R.drawable.ic_arrow)
            setColorFilter(screen.ideColor(R.color.subtle))
        }
        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = screen.dp(64)
            pad(9, 7)
            place(icon, screen.dp(19), screen.dp(19))
            place(screen.stack().apply {
                pad(9, 0)
                place(body.apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                place(screen.stack(true).apply {
                    place(source, WRAP)
                    place(suggestion.apply { pad(6, 0) }, 0, WRAP, 1f)
                })
            }, 0, WRAP, 1f)
            place(repair, WRAP, screen.dp(48))
            place(arrow, screen.dp(17), screen.dp(17))
        }

        fun bind(row: ProblemRows.Row) {
            tag = row
            val output = section == Section.OUTPUT
            val file = screen.file?.name
            source.text = if (!output && !projectScope && file != null && file != row.label)
                "$file    ${row.label}" else row.label
            source.maxWidth = if (row.fix == null) Int.MAX_VALUE else screen.dp(112)
            source.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            suggestion.visibility = if (row.fix == null) GONE else VISIBLE
            suggestion.text = row.fix?.label.orEmpty()
            background = if (row.error) screen.shape(R.color.error_ink, 12).apply { alpha = 20 } else null
            icon.visibility = if (output && !row.error) GONE else VISIBLE
            icon.setImageResource(when {
                row.error -> R.drawable.ic_editor_close
                row.location == null -> R.drawable.ic_file
                else -> R.drawable.ic_editor_issues
            })
            icon.setColorFilter(screen.ideColor(if (row.error) R.color.error_ink else R.color.code_string))
            icon.contentDescription = if (row.error) "错误" else if (row.location != null) "提示" else null
            repair.visibility = if (row.fix == null) GONE else VISIBLE
            repair.contentDescription = row.fix?.let { "预览修复，${it.label}" }
            arrow.visibility = if (row.location != null) VISIBLE else GONE
            arrow.contentDescription = if (row.location != null) "定位源码" else null
            body.text = row.detail
            // ListView owns both tap and long press. A tooltip on its child
            // consumes the touch sequence before the list receives a click.
        }
    }
}
