package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.nekolaska.editor.EditorDiagnostics
import com.nekolaska.editor.NeLuaRun
import github.znzsofficial.neluaj.R

/** One bottom panel. Only current diagnostics retain navigation, logs can outlive the source. */
internal class EditorProblems(private val screen: EditorActivity) {
    private enum class Section(val label: String) { ISSUES("问题"), FIND("查找"), OUTPUT("输出") }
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
    private var submitting = false
    private var submission = 0L
    private var committedGeneration = -1L
    private var committedRun: Long? = null
    var onOutputLocation: ((NeLuaRun.Location, String, Boolean) -> Unit)? = null
    val findPanel = FrameLayout(screen).apply { visibility = View.GONE }
    var onSearchSourceChanged: (() -> Unit)? = null
    private val summary = screen.label("", IdeSize.CAPTION, R.color.subtle).oneLine().apply {
        pad(12, 4)
        visibility = View.GONE
    }
    private fun scopeChoice(title: String, action: EditorBar.Action) =
        screen.iconButton(if (action == EditorBar.Action.CHECK) R.drawable.ic_project_layers else R.drawable.ic_file,
            title) { if (screen.ready()) screen.execute(action) }
    private val currentFile = scopeChoice("本文件", EditorBar.Action.ISSUES)
    private val wholeProject = scopeChoice("检查工程", EditorBar.Action.CHECK)
    private fun outputAction(title: String, action: () -> Unit) = screen.textAction(title, {
        if (outputExpanded()) action()
    }).apply {
        textSize = IdeSize.LABEL.toFloat()
        setPadding(screen.dp(6), paddingTop, screen.dp(6), paddingBottom)
    }
    private val filterAction = screen.iconButton(R.drawable.ic_filter_output, "过滤") {
        if (outputExpanded()) toggleFilter()
    }
    private fun rerun() {
        if (outputExpanded() && screen.ready()) log.rerunPack?.let { onRerun?.invoke(it) }
    }
    private fun copyVisible() {
        if (outputExpanded()) copyOutput(EditorOutput.copyText(log.snapshot(screen.revision).rows))
    }
    private val rerunAction = screen.iconButton(R.drawable.ic_play, "重新运行", click = ::rerun)
    private val copyAction = screen.iconButton(R.drawable.ic_resource_copy, "复制", click = ::copyVisible)
    private val more = screen.iconButton(R.drawable.ic_more, "输出操作") { outputOptions() }
    private fun outputOptions() {
        val run = log.run
        PopupMenu(screen, more).apply {
            menu.add(rerunAction.contentDescription).setOnMenuItemClickListener { if (log.run == run) rerun(); true }
            menu.add("复制输出").setEnabled(copyAction.isEnabled).setOnMenuItemClickListener {
                if (log.run == run) copyVisible()
                true
            }
        }.show()
    }
    private val metadata = screen.stack(true).apply {
        for (button in listOf(currentFile, wholeProject, rerunAction, filterAction, copyAction, more))
            place(button, screen.dp(48), screen.dp(48))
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
    private val arrow = screen.iconButton(R.drawable.ic_chevron, "展开问题", R.color.subtle) { toggle() }
    private val tabs = Section.values().associateWith { Tab(it) }
    private val rows = Rows()
    private val manager = LinearLayoutManager(screen)
    private val list = RecyclerView(screen).apply {
        layoutManager = manager
        itemAnimator = null
        adapter = rows
        pad(12, 0)
    }
    private val review = ProblemReview(screen)
    val view: WorkbenchPanel = with(screen) {
        WorkbenchPanel(screen) { open -> if (open) activate(section) else expand(false) }.apply {
            background = shape(R.color.base).apply {
                val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            place(stack(true).apply {
                pad(6, 0)
                for (tab in tabs.values) place(tab, 0, dp(48), 1f)
                place(metadata, WRAP, dp(48))
                place(arrow, dp(48), dp(48))
            }, FILL, header)
            place(View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }, FILL, 1)
            place(summary)
            place(filters, FILL, dp(48))
            place(list.apply { visibility = View.GONE }, FILL, 0, 1f)
            place(review, FILL, 0, 1f)
            place(findPanel, FILL, 0, 1f)
        }
    }

    fun count(total: Int) {
        if (sourceCount == total) return
        sourceCount = total.coerceAtLeast(0)
        tabs.getValue(Section.ISSUES).refresh()
    }

    private inner class Tab(val target: Section) : LinearLayout(screen) {
        private val caption = screen.label(target.label, 14, bold = true).oneLine()
        private val badge = screen.label("", IdeSize.CAPTION, R.color.subtle).apply {
            pad(6, 1)
            background = screen.shape(R.color.muted, 10)
            visibility = GONE
        }
        private val line = View(screen).apply { setBackgroundColor(screen.ideColor(R.color.primary)) }
        init {
            orientation = VERTICAL
            surfaceRipple(ink = screen.ideColor(R.color.primary))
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
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // A user can leave the tail while the diff is still running.
                if (dy != 0 && outputExpanded()) remember()
            }
        })
    }

    private fun click(tile: Tile, detail: Boolean) {
        if (!screen.ready() || !committed() || list.visibility != View.VISIBLE) return
        val row = rows.currentList.getOrNull(list.getChildAdapterPosition(tile)) ?: return
        if (tile.tag !== row) return
        if (!screen.current(revision)) {
            clear()
            screen.note("源码已变化，请重新检查")
        } else if (detail || row.location == null) {
            showDetail(row)
        } else {
            expand(false)
            if (section == Section.OUTPUT) onOutputLocation?.invoke(row.location, row.detail, row.error)
            else select?.invoke(row.location, row.detail)
        }
    }

    private fun toggleFilter() {
        view.fadeControls(filters, summary)
        filtering = !filtering
        summary.visibility = if (filtering) View.GONE else View.VISIBLE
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
            section == Section.ISSUES && committed() && row in rows.currentList
        fun stale() = screen.note("诊断已变化，请重新检查本文件")
        if (!current()) return stale()
        val back: () -> Unit = { if (current()) open(Section.ISSUES) }
        val locate: (() -> Unit)? = row.location?.let { location ->
            {
                if (current()) {
                    expand(false)
                    select?.invoke(location, row.detail)
                } else stale()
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
                screen.feedback("已应用修复", Snackbar.LENGTH_LONG)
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
        summary.visibility = View.GONE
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
        if (!submitting) scheduleOutput()
    }

    // At most one diff and one dirty flag, even when log callbacks outrun the UI.
    private fun scheduleOutput() {
        val ticket = submission
        val opened = generation
        val run = log.run
        view.postOnAnimation {
            if (ticket != submission) return@postOnAnimation
            redrawPending = false
            if (opened == generation && run == log.run && outputExpanded() &&
                screen.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                render(log.snapshot(screen.revision), false)
        }
    }

    fun returnedToEditor() {
        if (outputExpanded()) render(log.snapshot(screen.revision), false)
    }

    private fun outputExpanded() = section == Section.OUTPUT && view.expanded &&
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
    private fun activeRun() = if (section == Section.OUTPUT) log.run else null
    private fun committed() = view.expanded && committedGeneration == generation && committedRun == activeRun()

    private fun remember() {
        // A header drag may have flipped expanded already, before the body is hidden.
        if (committedGeneration != generation || committedRun != activeRun() ||
            list.visibility != View.VISIBLE || list.hasPendingAdapterUpdates()) return
        val first = manager.findFirstVisibleItemPosition()
        val row = rows.currentList.getOrNull(first) ?: return
        val tile = manager.findViewByPosition(first) ?: return
        if (tile.tag !== row) return
        scroll[section] = ProblemRows.Anchor(row, tile.top - list.paddingTop, committedRun, !list.canScrollVertically(1))
    }

    private fun open(target: Section) {
        if (section != target) remember()
        generation++
        if (findPanel.hasFocus() && target != Section.FIND || filters.hasFocus() && target != Section.OUTPUT)
            screen.pane.requestFocus()
        section = target
        tabs.values.forEach { it.refresh() }
        expand(true)
    }

    private fun render(data: ProblemRows, reset: Boolean) {
        val output = section == Section.OUTPUT
        if (!reset) remember() else list.stopScroll()
        val run = activeRun()
        val ticket = ProblemRows.Submission(++submission, generation, run)
        val next = if (run == null) data.rows else data.outputRows(rows.currentList, committedRun, run)
        if (reset) committedGeneration = -1L
        redrawPending = false
        submitting = true
        revision = screen.revision
        for (choice in listOf(currentFile, wholeProject)) {
            choice.visibility = if (output) View.GONE else View.VISIBLE
            choice.isSelected = (choice === wholeProject) == projectScope
            choice.iconTint = android.content.res.ColorStateList.valueOf(screen.ideColor(
                if (choice.isSelected) R.color.primary else R.color.subtle))
        }
        filterAction.visibility = if (output) View.VISIBLE else View.GONE
        val canRerun = output && log.rerunPack != null && onRerun != null
        val overflow = canRerun && (view.width.takeIf { it > 0 } ?: screen.resources.displayMetrics.widthPixels) < screen.dp(360)
        more.visibility = if (overflow) View.VISIBLE else View.GONE
        rerunAction.visibility = if (canRerun && !overflow) View.VISIBLE else View.GONE
        rerunAction.contentDescription = if (log.rerunPack == true) "重新打包" else "重新运行"
        rerunAction.tooltipText = rerunAction.contentDescription
        copyAction.visibility = if (output && !overflow) View.VISIBLE else View.GONE
        filterAction.contentDescription = when {
            log.filter.errorsOnly && log.filter.text.isEmpty() -> "只看错误"
            log.filter.active -> "已过滤"
            else -> "过滤"
        }
        filterAction.tooltipText = filterAction.contentDescription
        copyAction.isEnabled = data.rows.isNotEmpty()
        copyAction.alpha = if (copyAction.isEnabled) 1f else 0.45f
        copyAction.contentDescription = "复制当前输出，共 ${data.rows.size} 条"
        summary.visibility = if (output && !filtering || !output && next.isEmpty()) View.VISIBLE else View.GONE
        summary.gravity = if (next.isEmpty()) Gravity.CENTER else Gravity.START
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
        // Leave room for the second diagnostic line, source and repair action on narrow screens.
        val rowHeight = if (!output && next.size == 1) 88 else 64
        view.showBody(true, screen.dp((if (output && filtering) 48 else if (output) 28 else 0) + next.size.coerceIn(1, 3) * rowHeight))
        rows.submitList(next) {
            if (ticket.id != submission) return@submitList
            submitting = false
            // The adapter can finish while hidden. Keep its run identity for the next diff,
            // but grant no navigation or scroll authority to a dismissed panel.
            committedRun = run
            if (!ticket.current(submission, generation, activeRun(), view.expanded) ||
                list.visibility != View.VISIBLE || !screen.current(revision)) return@submitList
            committedGeneration = ticket.generation
            val items = rows.currentList
            if (items.isNotEmpty()) {
                val anchor = scroll[section]?.position(items, run)
                val initial = if (output && anchor == null)
                    EditorOutput.focus(emptyList(), items, reset, following = true) else null
                val (index, offset) = anchor ?: ((initial ?: 0) to 0)
                manager.scrollToPositionWithOffset(index, offset)
            }
            if (redrawPending) scheduleOutput()
        }
    }

    private fun toggle() {
        if (view.expanded) expand(false) else if (screen.ready()) activate(section)
    }

    private fun expand(open: Boolean) {
        if (review.visibility == View.VISIBLE) review.dismiss()
        val search = section == Section.FIND
        if (!open) {
            remember()
            generation++
            if (findPanel.hasFocus() || filters.hasFocus()) screen.pane.requestFocus()
        }
        val showList = open && !search
        log.expanded = open && section == Section.OUTPUT
        val filter = showList && section == Section.OUTPUT && filtering
        findPanel.visibility = if (open && search) View.VISIBLE else View.GONE
        metadata.visibility = if (showList) View.VISIBLE else View.GONE
        if (!showList) summary.visibility = View.GONE
        filters.visibility = if (filter) View.VISIBLE else View.GONE
        list.visibility = if (showList) View.VISIBLE else View.GONE
        if (showList) {
            val data = if (section == Section.OUTPUT) log.snapshot(screen.revision)
                else diagnostics ?: ProblemRows("正在检查…", emptyList())
            render(data, true)
        } else {
            view.showBody(open, screen.dp(searchHeight ?: 192),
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

    fun clear(keepOutput: Boolean = false) {
        if (outputExpanded()) remember()
        generation++
        onSearchSourceChanged?.invoke()
        val hadDiagnostics = diagnostics != null
        val freshOutput = log.revision != null
        if (!keepOutput) log.invalidate()
        select = null
        diagnostics = null
        scroll.remove(Section.ISSUES)
        if (hadDiagnostics) tabs.getValue(Section.ISSUES).refresh()
        if (outputExpanded()) {
            // Keep rerun, filters and copy available while editing. Replace navigable
            // rows once, not on every IME update; no old callbacks remain attached.
            revision = screen.revision
            if (freshOutput || submitting || redrawPending) {
                render(log.snapshot(revision), false)
            } else committedGeneration = generation
            return
        }
        revision = -1L
        submission++
        submitting = false
        redrawPending = false
        rows.submitList(null)
        if (section == Section.ISSUES) hide()
    }

    private class Holder(val tile: Tile) : RecyclerView.ViewHolder(tile)

    private inner class Rows : ListAdapter<ProblemRows.Row, Holder>(object : DiffUtil.ItemCallback<ProblemRows.Row>() {
        override fun areItemsTheSame(oldItem: ProblemRows.Row, newItem: ProblemRows.Row) = oldItem === newItem
        override fun areContentsTheSame(oldItem: ProblemRows.Row, newItem: ProblemRows.Row) = oldItem === newItem
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(Tile())
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.tile.bind(getItem(position))
    }

    private inner class Tile : LinearLayout(screen) {
        private val source = screen.label("", 12, R.color.subtle).oneLine()
        private val suggestion = screen.label("", 12, R.color.primary, true).oneLine()
        private val body = screen.label("", 14)
        private val repair = screen.textAction("修复") {
            click(this@Tile, detail = true)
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
            layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
            setOnClickListener { click(this, detail = false) }
            setOnLongClickListener { click(this, detail = true); true }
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
            val ink = screen.ideColor(if (row.error) R.color.error_ink else R.color.ink)
            surfaceRipple(fill = if (row.error) (ink and 0xffffff) or 0x14000000 else 0, ink = ink)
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
        }
    }
}
