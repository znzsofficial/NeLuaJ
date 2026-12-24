package com.nekolaska.ide

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ListView
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.io.EditorFileOperation
import com.nekolaska.io.TreeAction
import com.nekolaska.io.TreeResult
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

internal class TreeState : ViewModel() {
    var branches: DocumentBranches? = null
}

/** Only names from the bound EditorDocumentTree may become targets. */
internal class DocumentPicker(private val screen: EditorActivity, private val images: EditorImages) {
    private val session get() = screen.session
    private val root get() = screen.root
    private val model = ViewModelProvider(screen)[TreeState::class.java]
    private val branches = model.branches?.takeIf { it.root == root }
        ?: DocumentBranches(root).also { model.branches = it }
    private val adapter = DocumentRows()
    private val wide = screen.resources.configuration.screenWidthDp >= 840
    private val panel = FrameLayout(screen)
    private val treeView = screen.stack()
    private val heading = screen.stack(true)
    private val tools = screen.stack(true)
    private val batchActions = screen.stack(true)
    private val historyAction = screen.textAction("找回与撤销") { if (screen.ready()) history() }
    private val exitSelection = screen.iconButton(R.drawable.ic_editor_close, "退出多选") { selecting(false) }
    private val selectionCount = screen.label("", 15, R.color.primary, true)
    private val receipt = screen.stack(true)
    private val imageAction = screen.textAction("图片资源与应用图标") {
        if (screen.ready()) { dismiss(); images.browse() }
    }
    private var batch: DocumentBatch? = null
    private val location = screen.textAction("") { actions() }.apply {
        setSingleLine()
        ellipsize = android.text.TextUtils.TruncateAt.START
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setIconResource(R.drawable.ic_chevron)
        iconSize = screen.dp(18)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
        iconPadding = screen.dp(4)
        textSize = 13f
        pad(8, 0)
    }
    private val list = ListView(screen)
    private val select = screen.textAction("多选") {
        if (screen.ready() && adapter.selection == null) selecting(true)
    }
    private val selection = linkedSetOf<File>()
    private var drawer: DrawerLayout? = null
    private var loading: Job? = null
    private var selected: File? = null
    private val files = DocumentFileMenu(screen) { source, focus, removeSource ->
        screen.projectChanged(source, removeSource)
        loading?.cancel()
        if (removeSource) branches.removed(source)
        display()
        val directory = requireNotNull((focus ?: source).parentFile)
        load(directory, focus, refresh = true)
    }

    fun wrap(content: View): View = with(screen) {
        panel.setBackgroundColor(ideColor(R.color.paper))
        panel.addView(treeView, FILL, FILL)
        treeView.place(heading.apply {
            pad(4, 4)
            place(iconButton(R.drawable.ic_back, "收起文件树") { hide() }, dp(48), dp(48))
            place(label(root.name, 18, bold = true).oneLine().apply {
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                tooltipText = root.name
            }, 0, WRAP, 1f)
            place(iconButton(R.drawable.ic_search, "定位当前文件") { reveal() }, dp(48), dp(48))
            place(iconButton(R.drawable.ic_plus, "新建文件或目录", R.color.primary) { actions() }, dp(48), dp(48))
        })
        treeView.place(stack(true).apply {
            pad(8, 0)
            setBackgroundColor(ideColor(R.color.base))
            place(location, 0, WRAP, 1f)
            place(select.apply {
                setIconResource(R.drawable.ic_check)
                iconSize = dp(18)
                iconPadding = dp(4)
            }, WRAP)
            place(selectionCount.apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                pad(8, 0)
            }, 0, WRAP, 1f)
            place(exitSelection.apply {
                visibility = View.GONE
            }, dp(48), dp(48))
        })
        treeView.place(View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }, FILL, dp(1))
        list.adapter = this@DocumentPicker.adapter
        list.divider = null
        list.pad(8, 6)
        list.clipToPadding = false
        list.isVerticalScrollBarEnabled = true
        list.setOnItemClickListener { _, _, index, _ ->
            if (screen.ready()) this@DocumentPicker.adapter.rows.getOrNull(index)?.let { row ->
                val entry = row.entry
                when {
                    !entry.directory && this@DocumentPicker.adapter.selection != null -> toggle(entry.file)
                    !entry.directory -> { dismiss(); screen.open(entry.file) }
                    row.expanded -> {
                        loading?.cancel()
                        branches.collapse(entry.file)
                        display()
                    }
                    else -> load(entry.file)
                }
            }
        }
        list.setOnItemLongClickListener { _, _, index, _ ->
            val entry = this@DocumentPicker.adapter.rows.getOrNull(index)?.entry ?: return@setOnItemLongClickListener false
            if (this@DocumentPicker.adapter.selection != null) {
                if (screen.ready() && !entry.directory) toggle(entry.file)
            }
            else if (entry.directory) actions(entry.file) else files.show(entry.file)
            true
        }
        treeView.place(list, FILL, 0, 1f)
        treeView.place(batchActions.apply {
            visibility = View.GONE
            setBackgroundColor(ideColor(R.color.base))
            pad(6, 6)
            for (action in TreeAction.values()) {
                val color = if (action == TreeAction.REMOVE) R.color.error_ink else R.color.primary
                place(textAction(action.label) {
                    if (ready() && selection.isNotEmpty()) preview(selection.toList(), action)
                }.apply {
                    setTextColor(ideColor(color))
                }, 0, dp(48), 1f)
            }
        })
        treeView.place(receipt.apply { visibility = View.GONE })
        treeView.place(tools.apply {
            setBackgroundColor(ideColor(R.color.base))
            pad(4, 4)
            fun tool(button: MaterialButton, icon: Int, weight: Float) {
                button.setIconResource(icon)
                button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_TOP
                button.iconSize = dp(20)
                button.iconPadding = dp(3)
                button.textSize = 13f
                button.pad(2, 6)
                place(button, 0, WRAP, weight)
            }
            tool(imageAction, R.drawable.ic_project_layers, 1.5f)
            place(View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }, dp(1), dp(30))
            tool(historyAction, R.drawable.ic_pref_clock, 1f)
        })
        display()
        if (wide) stack(true).apply {
            place(panel, dp(304), FILL)
            place(content, 0, FILL, 1f)
        } else DrawerLayout(screen).apply {
            drawer = this
            pane.watchDrawer(this)
            addView(content, DrawerLayout.LayoutParams(FILL, FILL))
            val width = dp((resources.configuration.screenWidthDp - 56).coerceIn(220, 360))
            addView(panel, DrawerLayout.LayoutParams(width, FILL, Gravity.START))
            // Keep horizontal drags over the source pane available to Sora.
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.START)
            addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerClosed(drawerView: View) {
                    clearBatch()
                    selecting(false)
                    setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.START)
                }
            })
        }
    }

    fun update(items: List<DocumentDeck.Tab>) {
        adapter.update(items, root)
        val file = items.firstOrNull { it.selected }?.file
        if (selected != file) {
            selected = file
            if (file != null && wide && panel.visibility == View.VISIBLE) reveal()
        }
    }

    fun browse() {
        if (!screen.ready()) return
        if (wide && panel.visibility == View.VISIBLE) { hide(); return }
        panel.visibility = View.VISIBLE
        drawer?.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, Gravity.START)
        drawer?.openDrawer(Gravity.START)
        reveal()
    }

    private fun hide() {
        if (!dismiss() && wide) panel.visibility = View.GONE
    }

    fun handlesBack() = adapter.selection != null || drawer?.isDrawerVisible(Gravity.START) == true

    fun dismiss(): Boolean {
        if (batch != null) { if (screen.ready()) clearBatch(); return true }
        if (adapter.selection != null) { selecting(false); return true }
        val overlay = drawer ?: return false
        if (!overlay.isDrawerVisible(Gravity.START)) return false
        overlay.closeDrawer(Gravity.START)
        return true
    }

    private fun selecting(active: Boolean) {
        if (!active) selection.clear()
        if (active != (adapter.selection != null)) {
            drawer?.setDrawerLockMode(if (active) DrawerLayout.LOCK_MODE_LOCKED_OPEN else
                DrawerLayout.LOCK_MODE_UNLOCKED, Gravity.START)
        }
        adapter.selection = if (active) selection else null
        selectionCount.text = "已选 ${selection.size} 项"
        heading.visibility = if (active) View.GONE else View.VISIBLE
        location.visibility = heading.visibility
        select.visibility = heading.visibility
        tools.visibility = heading.visibility
        batchActions.visibility = if (active) View.VISIBLE else View.GONE
        exitSelection.visibility = batchActions.visibility
        selectionCount.visibility = batchActions.visibility
        receipt.visibility = if (!active && receipt.childCount > 0) View.VISIBLE else View.GONE
        for (i in 0 until batchActions.childCount) batchActions.getChildAt(i).apply {
            isEnabled = selection.isNotEmpty()
            alpha = if (isEnabled) 1f else 0.45f
        }
        adapter.notifyDataSetChanged()
    }

    private fun toggle(file: File) {
        if (!selection.remove(file)) {
            if (selection.size >= EditorFileOperation.MAX_SELECTION) {
                screen.note("每次最多选择 ${EditorFileOperation.MAX_SELECTION} 个文件")
                return
            }
            selection.add(file)
        }
        selecting(true)
    }

    private fun clearBatch() {
        val current = batch ?: return
        current.close()
        panel.removeView(current.view)
        batch = null
        treeView.visibility = View.VISIBLE
    }

    private fun preview(chosen: List<File>, action: TreeAction) = screen.operation("检查文件") {
        loading?.cancel()
        val items = session.prepareBatch(chosen).await()
        if (adapter.selection == null || selection.toList() != chosen) return@operation
        val picker = DocumentBatch(screen, items, action, { if (screen.ready()) clearBatch() }) { plan ->
            screen.operation(action.label) {
                report(session.applyBatch(plan).await(), action.label)
            }
        }
        batch = picker
        treeView.visibility = View.INVISIBLE
        panel.addView(picker.view, FILL, FILL)
        picker.load()
    }

    private fun history() = screen.operation("找回与撤销") {
        val records = session.fileHistory().await()
        if (records.isEmpty()) { screen.note("没有可找回或撤销的文件"); return@operation }
        val labels = records.map { record ->
            when (record.action) {
                TreeAction.REMOVE -> "找回 ${record.source}"
                TreeAction.COPY -> "撤销复制并移除 ${record.target}"
                TreeAction.MOVE -> "撤销移动\n${record.target} → ${record.source}"
            }
        }
        val checked = linkedSetOf<Int>()
        MaterialAlertDialogBuilder(screen).setTitle("找回与撤销（最多选 ${EditorFileOperation.MAX_SELECTION} 项）")
            .setMultiChoiceItems(labels.toTypedArray(), null as BooleanArray?) { _, index, on ->
                if (on) checked.add(index) else checked.remove(index)
            }.setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton("另存找回") { _, _ ->
                val removed = checked.singleOrNull()?.let { records[it] }
                if (removed == null || removed.action != TreeAction.REMOVE) {
                    screen.note("请选择一条移除记录")
                    return@setNeutralButton
                }
                Form(screen, "另存找回", "确认", "${removed.source}\n保存到工程根目录，不覆盖已有文件。",
                    listOf(Input("文件名", DocumentFileMenu.copyName(File(removed.source))))) { form, values ->
                    form.busy(true)
                    screen.operation("另存找回", failure = { form.error(it.summary()) }) {
                        val target = session.restoreFileAs(removed, values.single()).await()
                        form.close()
                        screen.projectChanged(target, false)
                        load(root, focus = target, refresh = true)
                        screen.note("已另存为 ${target.name}")
                    }
                }
            }
            .setPositiveButton("确认") { _, _ ->
                if (checked.isNotEmpty()) screen.operation("找回与撤销") {
                    report(session.undoFiles(checked.sorted().map { records[it] }).await())
                }
            }.show()
    }

    private fun report(results: List<TreeResult>, action: String = "完成") {
        loading?.cancel()
        clearBatch()
        receipt.removeAllViews()
        selecting(false)
        results.forEach { screen.projectChanged(it.file, it.removed) }
        branches.collapse(root)
        display()
        val focus = results.firstOrNull { it.error == null }?.destination
        load(focus?.parentFile ?: root, focus, refresh = true)
        val count = results.count { it.error == null }
        val details = results.joinToString("\n\n") { result ->
            val path = result.file.relativeTo(root).invariantSeparatorsPath
            val to = result.destination?.let { " → ${it.relativeTo(root).invariantSeparatorsPath}" }.orEmpty()
            "$path$to\n${result.error ?: "已完成"}"
        }
        val errors = results.size - count
        val tickets = results.mapNotNull { it.undo }
        val summary = "已$action $count 项" + if (errors == 0) "" else "，需检查 $errors 项"
        if (tickets.isEmpty() && errors == 0) return screen.note(summary)
        receipt.place(screen.label(summary, 13, if (errors > 0) R.color.error_ink else R.color.subtle).apply {
            pad(12, 8)
            minimumHeight = screen.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            ripple()
            setOnClickListener { screen.message(summary, details) }
        }, 0, WRAP, 1f)
        if (tickets.isNotEmpty()) receipt.place(screen.textAction("撤销") {
            screen.operation("撤销$action") { report(session.undoFiles(tickets).await(), "撤销") }
        }.apply {
            contentDescription = "撤销本次$action"
        }, screen.dp(66), screen.dp(48))
        receipt.place(screen.iconButton(R.drawable.ic_editor_close, "关闭文件操作结果") {
            receipt.removeAllViews()
            receipt.visibility = View.GONE
        }, screen.dp(48), screen.dp(48))
        receipt.visibility = View.VISIBLE
    }

    private fun actions(folder: File = branches.folder) {
        if (!screen.ready()) return
        if (adapter.selection != null) return
        val where = folder.relativeTo(root).invariantSeparatorsPath.ifEmpty { root.name }
        MaterialAlertDialogBuilder(screen).setTitle(where)
            .setItems(arrayOf("新建文件", "新建目录", "刷新此目录", "回到工程根目录", "全部收起", "恢复冲突副本")) { _, index ->
                when (index) {
                    0 -> prompt(folder, Mode.NEW)
                    1 -> prompt(folder, Mode.FOLDER)
                    2 -> load(folder, refresh = true)
                    3 -> load(root, focus = root)
                    4 -> { branches.collapse(root); load(root, focus = root) }
                    5 -> recover()
                }
            }.show()
    }

    private fun recover() = screen.operation("恢复冲突副本") {
        val (copies, unavailable) = session.recoveries().await()
        if (unavailable > 0) screen.note("有 $unavailable 份冲突副本无法读取，原件已保留")
        if (copies.isEmpty()) {
            if (unavailable == 0) screen.note("没有待恢复的冲突副本")
            return@operation
        }
        val labels = copies.map { "${it.source}\n${it.preview}" }.toTypedArray()
        MaterialAlertDialogBuilder(screen).setTitle("恢复冲突副本")
            .setItems(labels) { _, index ->
                val copy = copies[index]
                Form(screen, "另存冲突副本", "另存为", "${copy.source}\n另存到工程根目录，原文件和当前草稿保持不变。",
                    listOf(Input("文件名", DocumentFileMenu.copyName(File(copy.source))))) { form, fields ->
                    form.busy(true)
                    screen.operation("另存冲突副本", failure = { form.error(it.summary()) }) {
                        val target = session.export(copy, fields.single()).await()
                        form.close()
                        screen.projectChanged(target, false)
                        load(root, focus = target, refresh = true)
                        screen.note("已恢复为 ${target.name}")
                    }
                }
            }.show()
    }

    private fun reveal() {
        val file = selected ?: screen.file ?: return
        load(file.parentFile ?: root, focus = file, refresh = true)
    }

    private fun display() {
        adapter.show(branches)
        val path = branches.folder.relativeTo(root).invariantSeparatorsPath
        location.text = if (path.isEmpty()) "工程根目录" else path
        location.tooltipText = "在 ${branches.folder.name} 中新建或刷新"
    }

    private fun load(directory: File, focus: File? = null, refresh: Boolean = false) {
        loading?.cancel()
        loading = screen.lifecycleScope.launch {
            try {
                for (folder in branches.pathTo(directory)) {
                    if (!branches.visible(folder)) {
                        val parent = requireNotNull(folder.parentFile)
                        branches.show(parent, session.read { tree.list(parent) }.await())
                    }
                    if (!branches.visible(folder)) throw IllegalStateException("目录已改变，请刷新上级目录")
                    if (!branches.expanded(folder) || refresh && folder == directory) {
                        location.text = "正在读取 ${folder.name}…"
                        val entries = session.read { tree.list(folder) }.await()
                        branches.show(folder, entries)
                    }
                }
                branches.select(directory)
                display()
                if (focus == root) list.setSelection(0)
                else if (focus != null) {
                    val position = adapter.rows.indexOfFirst { it.entry.file == focus }
                    if (position >= 0) list.setSelectionFromTop(position, list.height / 3)
                    else screen.note("当前文件已不在目录中")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                display()
                screen.message("读取文件夹", error.summary())
            }
        }
    }

    fun copy() {
        val file = screen.file ?: return
        prompt(requireNotNull(file.parentFile), Mode.COPY)
    }

    private enum class Mode(val label: String) { FOLDER("新建目录"), NEW("新建文件"), COPY("另存为") }

    private fun prompt(folder: File, mode: Mode) {
        val file = screen.file ?: return
        val value = when (mode) {
            Mode.NEW -> "module.lua"
            Mode.COPY -> DocumentFileMenu.copyName(file)
            Mode.FOLDER -> ""
        }
        val id = screen.revision
        val place = folder.relativeTo(root).invariantSeparatorsPath.ifEmpty { root.name }
        Form(screen, mode.label, "确认", "所在目录为 $place\n已有文件不会被覆盖。",
            listOf(Input(if (mode == Mode.FOLDER) "目录名" else "文件名", value))) { form, fields ->
            if (!screen.current(id)) { form.close(); return@Form }
            form.busy(true)
            screen.operation(mode.label, failure = { form.error(it.summary()) }) {
                if (mode == Mode.FOLDER) {
                    val next = session.read { tree.createDirectory(folder, fields.single()) }.await()
                    form.close()
                    load(next, focus = next, refresh = true)
                } else {
                    val target = session.read { tree.newFile(folder, fields.single()) }.await()
                    screen.create(target, mode == Mode.COPY)
                    form.close()
                    dismiss()
                }
            }
        }
    }
}
