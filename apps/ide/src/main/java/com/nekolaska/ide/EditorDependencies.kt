package com.nekolaska.ide

import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.layout.RuntimeProfile
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class DependencyReview(val model: ProjectDependencies?, val warning: String?,
                                    val problem: NeLuaRun.Location?, val templates: Set<String>,
                                    val targets: Map<String, NeLuaRun.Location>)

internal fun EditorActivity.manageDependencies() {
    if (!ready()) return
    if (pane.hasComposingText()) return note("输入尚未完成")
    val input = buffer()
    val id = revision
    operation("工程依赖") {
        val drafts = session.snapshot(input).await()
        val review = withContext(Dispatchers.IO) {
            val snapshot = NeLuaProject.snapshot(root, input.document.file, input.text,
                includeAdvice = true, direct = true, overlays = drafts)
            val model = snapshot.dependencies?.let(::ProjectDependencies)
            val problem = snapshot.configIssue?.let {
                NeLuaRun.Location(root.resolve("nelua.json").path, it.line, it.version, it.offset)
            } ?: snapshot.sourceIssue?.let { NeLuaRun.Location(it.file.path, it.line, it.version, it.offset) }
            val warning = snapshot.configIssue?.message ?: snapshot.sourceIssue?.message
                ?: if (snapshot.sources.isEmpty()) snapshot.report.lineSequence().drop(1).firstOrNull()
                    ?: snapshot.report else null
            DependencyReview(model, warning, problem?.withDraft(snapshot.inputs), assets.list("").orEmpty().toSet(),
                model?.targets(root, snapshot.inputs).orEmpty())
        }
        if (!current(id)) return@operation
        if (review.model == null) {
            MaterialAlertDialogBuilder(this).setTitle("无法读取工程依赖")
                .setMessage(review.warning ?: "请检查 nelua.json")
                .setPositiveButton("定位问题") { _, _ ->
                    if (current(id)) review.problem?.let { resourceNavigation.go(it) } ?: execute(EditorBar.Action.CHECK)
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        } else dependencyPanel(review.model, review, id)
    }
}

private fun EditorActivity.dependencyPanel(model: ProjectDependencies, review: DependencyReview, id: Long) {
    val builder = MaterialAlertDialogBuilder(this)
    val c = builder.context
    val body = c.stack().apply { isFocusableInTouchMode = true }
    val enabled = RuntimeProfile.values().filter { it.templateAsset in review.templates }
    var selected = model.current
    lateinit var panel: AlertDialog
    val detail = c.label("", 13, R.color.subtle).apply { pad(16, 4) }
    val count = MaterialSwitch(c).apply { textSize = 14f; minimumHeight = dp(48); pad(16, 0) }
    val query = c.inlineInput("搜索类名、资源、路径或配置项")
    var rows = emptyList<ProjectDependencies.Entry>()
    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
            (recycled as? TextView ?: c.label("", 14).apply { minimumHeight = dp(56); pad(16, 8) }).apply {
                val row = getItem(position)
                val issue = row.issue(selected)
                val suffix = issue ?: row.required?.let { "最低 ${it.id}" }
                    ?: row.link?.let { link -> link.required?.let { "宿主范围 ${it.id}" } ?: "可能是可选引用，未核实" }
                text = "${row.kind}  ${row.name}\n${row.origin}" + if (suffix == null) "" else "\n$suffix"
                setTextColor(c.ideColor(if (issue == null) R.color.ink else R.color.error_ink))
            }
    }
    val list = ListView(c).apply {
        setItemsCanFocus(true)
        addHeaderView(body, null, false)
        this.adapter = adapter
    }
    fun closeThen(action: () -> Unit) {
        panel.dismiss()
        if (current(id) && ready()) action() else note("工程已改变，请重新检查")
    }
    list.setOnItemClickListener { _, _, position, _ ->
        val row = rows.getOrNull(position - list.headerViewsCount) ?: return@setOnItemClickListener
        if (row.link != null) {
            query.setText(row.link.owner.substringBefore('$'))
            count.isChecked = false
            return@setOnItemClickListener
        }
        if (row.line == 0) return@setOnItemClickListener note(row.problem ?: "二进制文件不作为源码打开")
        val location = review.targets[row.path]
        if (location == null) note("当前文件没有可核验的版本，请先检查工程设置")
        else closeThen { resourceNavigation.go(location.copy(line = row.line, offset = row.offset)) }
    }
    fun refresh() {
        val missing = model.entries.count { it.issue(selected) != null }
        rows = model.search(selected, query.text.toString(), count.isChecked)
        count.text = if (rows.isEmpty()) "仅看问题 ($missing)    无匹配项" else "仅看问题 ($missing)    显示 ${rows.size} 处"
        adapter.notifyDataSetChanged()
        if (!query.hasFocus()) list.setSelection(0)
        val apply = panel.getButton(AlertDialog.BUTTON_POSITIVE)
        apply.isEnabled = selected != model.current && selected in enabled
        val summary = when (selected) {
            RuntimeProfile.LITE -> "系统控件"
            RuntimeProfile.ANDROIDX -> "AppCompat、Core 和 RecyclerView"
            RuntimeProfile.MATERIAL -> "AndroidX 和 Material 控件"
        }
        detail.text = if (selected !in enabled) "未安装 ${selected.id} 导出模板" else
            "$summary\n当前 ${model.current.id}，静态类引用最低 ${model.minimum.id}"
    }
    body.place(c.filterStrip(RuntimeProfile.values().toList(), model.current, { it.id }) {
        selected = it
        refresh()
    })
    body.place(detail)
    if (model.librarySummary.isNotBlank() && model.librarySummary != review.warning)
        body.place(c.label(model.librarySummary, 13, R.color.subtle).apply { pad(16, 4) })
    if (review.warning != null) body.place(c.textAction("定位问题　${review.warning}") {
        closeThen { review.problem?.let { resourceNavigation.go(it) } ?: execute(EditorBar.Action.CHECK) }
    }.apply { maxLines = 2; setTextColor(c.ideColor(R.color.error_ink)) })
    body.place(c.stack().apply { pad(16, 2); place(query) })
    body.place(count)
    body.place(c.stack(horizontal = true).apply {
        place(c.textAction("导入 JAR / AAR") { closeThen { libraries.pick() } }, 0, WRAP, 1f)
        place(c.textAction("从 Maven 导入") { closeThen { importMaven() } }, 0, WRAP, 1f)
    })
    body.place(c.label("点按定位源码或筛选库引用者。每个 Lua 文件最多检查 32 处，库引用最多展示 256 项。可选引用不阻止打包，仅导入可信文件。", 12, R.color.subtle).apply { pad(16, 4) })
    body.place(c.stack(true).apply {
        place(c.textAction("工程设置") { closeThen { execute(EditorBar.Action.CONFIG) } }, 0, WRAP, 1f)
        place(c.textAction("资源表") { closeThen { manageResources(ResourceIndex.Kind.TABLE) } }, 0, WRAP, 1f)
        place(c.textAction("检查工程") { closeThen { execute(EditorBar.Action.CHECK) } }, 0, WRAP, 1f)
    })
    panel = builder.setTitle("工程依赖").setView(list).setPositiveButton("应用到草稿", null)
        .setNegativeButton("关闭", null).show()
    // The search field lives in a ListView header, attached after dialog setup.
    panel.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
    panel.window?.setLayout(minOf(dp(640), resources.displayMetrics.widthPixels), FILL)
    panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        closeThen { applyRuntime(model, selected) }
    }
    query.doAfterTextChanged { refresh() }
    count.setOnCheckedChangeListener { _, _ -> refresh() }
    refresh()
}

private fun EditorActivity.applyRuntime(model: ProjectDependencies, profile: RuntimeProfile) {
    val config = root.resolve("nelua.json")
    open(config) {
        pane.post {
            if (!ready() || file != config) return@post
            val id = revision
            val source = buffer().text
            operation("切换 Runtime") {
                val edit = withContext(Dispatchers.Default) { model.edit(source, profile) } ?: return@operation
                postEdit(id, source) {
                    if (pane.replaceOffsets(edit.start, edit.start + edit.length, edit.replacement)) {
                        pane.selectOffsets(edit.start, edit.start)
                        note("已将 ${profile.id} 写入配置草稿，请保存 nelua.json")
                    } else note("未修改配置，请重新检查依赖")
                }
            }
        }
    }
}
