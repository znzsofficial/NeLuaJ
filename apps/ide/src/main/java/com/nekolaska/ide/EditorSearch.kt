package com.nekolaska.ide

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.EditorTextTools
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** In-place search keeps the selected source visible instead of covering it with a dialog. */
internal class EditorSearch(private val screen: EditorActivity, private val host: FrameLayout) {
    private val pane get() = screen.pane
    private val query: EditText = screen.inlineInput("查找")
    private val value: EditText = screen.inlineInput("替换为")
    private val count = screen.label("", 12, R.color.subtle).apply {
        gravity = Gravity.CENTER
        maxWidth = screen.dp(82)
        maxLines = 2
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        pad(6, 0)
        visibility = View.GONE
        doAfterTextChanged { visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE }
    }
    private var counting: Job? = null
    private val exact = MaterialCheckBox(screen).apply { text = "Aa"; contentDescription = "区分大小写" }
    private val whole = MaterialCheckBox(screen).apply { text = "整词" }
    private val form = screen.stack().apply { pad(12, 6) }
    private val formScroll = ScrollView(screen).apply { addView(form) }
    private val replacement = screen.stack(true).apply {
        visibility = View.GONE
        setPadding(0, screen.dp(8), 0, 0)
        place(value, 0, screen.dp(48), 1f)
        control("替换", 54) { replace(false) }
        control("全部替换", 86) { replace(true) }
    }
    private val replacing get() = replacement.visibility == View.VISIBLE

    private fun LinearLayout.control(title: String, width: Int, click: () -> Unit) {
        place(screen.textAction(title, click).apply { minimumWidth = screen.dp(width) }, WRAP, screen.dp(48))
    }

    fun hide(): Boolean {
        if (host.visibility != View.VISIBLE) return false
        counting?.cancel()
        return screen.problems.hide()
    }

    private fun display(content: View) {
        val child = if (content === form) formScroll else content
        if (host.getChildAt(0) !== child) {
            host.removeAllViews()
            host.addView(child, FILL, FILL)
        }
        screen.problems.showSearch(when {
            content !== form -> null
            replacing -> 164
            else -> 108
        })
    }

    fun show(navigation: EditorNavigation) = with(screen) {
        if (composing()) return@with note("请先完成当前输入")
        val prefill = !host.isShown || form.isShown
        if (form.childCount == 0) {
            form.place(stack(true).apply {
                place(query, 0, dp(48), 1f)
                place(count, WRAP)
                place(iconButton(R.drawable.ic_chevron, "上个匹配") { match(false) }.apply {
                    rotation = 180f
                }, dp(48), dp(48))
                place(iconButton(R.drawable.ic_chevron, "下个匹配") { match(true) }, dp(48), dp(48))
            })
            form.place(replacement)
            val projectAction = textAction("工程查找") {
                if (replacing) replacementMenu() else project(navigation)
            }
            val disclosure = textAction("展开替换") {}.apply {
                setOnClickListener {
                    if (composing()) return@setOnClickListener note("请先完成当前输入")
                    replacement.visibility = if (replacing) View.GONE else View.VISIBLE
                    text = if (replacing) "收起替换" else "展开替换"
                    projectAction.text = if (replacing) "工程替换" else "工程查找"
                    display(form)
                    if (replacing) value.requestFocus() else query.requestFocus()
                }
            }
            form.place(HorizontalScrollView(screen).apply {
                addView(stack(true).apply {
                    place(exact, WRAP, dp(48))
                    place(whole, WRAP, dp(48))
                    place(disclosure, WRAP, dp(48))
                    place(projectAction, WRAP, dp(48))
                })
            })
            query.imeOptions = EditorInfo.IME_ACTION_SEARCH
            query.setOnEditorActionListener { _, _, _ -> match(true); true }
            query.doAfterTextChanged { recount() }
            screen.problems.onSearchSourceChanged = {
                if (form.isShown) recount() else if (count.text.isNotEmpty()) count.text = ""
            }
            exact.setOnCheckedChangeListener { _, _ -> recount() }
            whole.setOnCheckedChangeListener { _, _ -> recount() }
        }
        display(form)
        if (prefill && pane.isSelectText && pane.selectionEnd - pane.selectionStart <= 256)
            query.setText(pane.selectedText)
        recount()
        query.requestFocus()
        query.selectAll()
        query.post {
            if (query.isShown && query.hasFocus()) {
                val keyboard = screen.getSystemService(InputMethodManager::class.java)
                keyboard?.showSoftInput(query, 0)
            }
        }
    }

    /** Count without moving the caret or making the editor busy on every keystroke. */
    private fun recount() {
        counting?.cancel()
        count.text = ""
        if (query.text.isEmpty()) return
        counting = screen.lifecycleScope.launch {
            delay(180)
            if (!form.isShown || !screen.ready()) return@launch
            val id = screen.revision
            val term = query.text.toString()
            val case = exact.isChecked
            val word = whole.isChecked
            val text = pane.text.toString()
            val total = withContext(Dispatchers.Default) {
                try { EditorTextTools.find(text, 0, 0, term, true, case, word)?.count ?: 0 }
                catch (_: IllegalArgumentException) { return@withContext null }
            } ?: return@launch
            if (form.isShown && screen.current(id)) count.text = if (total == 0) "未找到" else "$total 处"
        }
    }

    private fun composing() = pane.hasComposingText() || pane.text.isInBatchEdit ||
        BaseInputConnection.getComposingSpanStart(query.text) >= 0 ||
        BaseInputConnection.getComposingSpanStart(value.text) >= 0

    private fun dismissKeyboard() {
        screen.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(host.windowToken, 0)
        pane.requestFocus()
    }

    private fun project(navigation: EditorNavigation) {
        val term = query.text.toString()
        if (term.isEmpty()) return screen.note("请输入查找内容")
        if (composing()) return screen.note("请先完成当前输入")
        dismissKeyboard()
        val case = exact.isChecked
        val word = whole.isChecked
        val id = screen.revision
        val from = screen.buffer()
        fun current() = screen.current(id) && form.isShown && !composing() &&
            query.text.toString() == term && exact.isChecked == case && whole.isChecked == word
        screen.operation("工程查找") {
            val overlays = screen.session.snapshot(from).await()
            val result = withContext(Dispatchers.IO) {
                ProjectTextSearch.find(screen.root, overlays, term, case, word)
            }
            if (!current()) return@operation
            results(navigation, result)
        }
    }

    private fun results(navigation: EditorNavigation, result: ProjectTextSearch.Result,
                        selected: Int = -1, first: Int = 0, top: Int = 0): Unit = with(screen) {
        val id = revision
        val body = stack().apply { pad(12, 0) }
        body.place(stack(true).apply {
            place(label(query.text.toString(), 14, bold = true).oneLine(), 0, WRAP, 1f)
            control("修改查询", 82) { show(navigation) }
        })
        body.place(label(result.summary, 12, R.color.subtle).apply { pad(0, 4) })
        val list = ListView(screen).apply {
            divider = null
            adapter = object : BaseAdapter() {
                override fun getCount() = result.hits.size
                override fun getItem(position: Int) = result.hits[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
                    (recycled as? TextView ?: label("").apply { minimumHeight = dp(48); pad(8, 8) }).apply {
                        val hit = result.hits[position]
                        tag = hit
                        text = hit.label
                        background = if (position == selected) shape(R.color.muted, 10) else null
                    }
            }
        }
        body.place(list, FILL, 0, 1f)
        display(body)
        list.setSelectionFromTop(first, top)
        list.setOnItemClickListener { _, tile, index, _ ->
            val hit = result.hits.getOrNull(index) ?: return@setOnItemClickListener
            if (!ready() || tile.tag !== hit) return@setOnItemClickListener
            if (composing()) return@setOnItemClickListener note("请先完成当前输入")
            if (!current(id)) return@setOnItemClickListener stale()
            val row = list.firstVisiblePosition
            val offset = list.getChildAt(0)?.top ?: 0
            dismissKeyboard()
            operation("核对搜索结果") {
                val latest = session.snapshot(buffer()).await()
                val valid = withContext(Dispatchers.IO) { ProjectTextSearch.confirm(root, latest, hit) }
                pane.post {
                    if (!body.isShown || !ready() || composing()) return@post
                    if (!valid || !current(id)) return@post stale()
                    visit(navigation, hit, "${index + 1}/${result.hits.size}  ${query.text}") {
                        results(navigation, result, index, row, offset)
                    }
                }
            }
        }
    }

    private fun stale() {
        display(form)
        count.text = "请重新查找"
    }

    private fun visit(navigation: EditorNavigation, hit: ProjectTextSearch.Hit, title: String, resume: () -> Unit) {
        val anchor = screen.buffer().anchor
        val x = pane.offsetX
        val y = pane.offsetY
        navigation.go(hit.location) {
            val origin = navigation.previous ?: return@go
            val opened = screen.revision
            pane.selectOffsets(hit.start, hit.end)
            fun returnToResults() {
                if (!screen.ready()) return
                // A later jump or a same-file edit may have removed this exact entry.
                if (navigation.previous !== origin) return stale()
                if (composing()) return screen.note("请先完成当前输入")
                dismissKeyboard()
                val unchanged = screen.current(opened)
                navigation.back {
                    origin.offset?.let { pane.selectOffsets(anchor, it) }
                    pane.eventHandler.scrollBy((x - pane.offsetX).toFloat(), (y - pane.offsetY).toFloat())
                    if (unchanged) resume() else stale()
                }
            }
            display(screen.stack(true).apply {
                pad(12, 0)
                place(screen.label(title, 13).oneLine(), 0, WRAP, 1f)
                control("返回原位置", 108, ::returnToResults)
            })
        }
    }

    private fun replacementMenu() {
        if (composing()) return screen.note("请先完成当前输入")
        dismissKeyboard()
        val id = screen.revision
        screen.operation("工程替换") {
            val canUndo = screen.session.replacementFiles().await().isNotEmpty()
            if (!screen.current(id) || !form.isShown || composing()) return@operation
            if (canUndo) MaterialAlertDialogBuilder(screen).setTitle("工程替换")
                .setItems(arrayOf("预览替换", "撤销上次工程替换")) { _, index ->
                    if (screen.current(id)) {
                        if (index == 0) projectReplace() else ProjectEditPreview(screen).undoProject()
                    }
                }.setNegativeButton("取消", null).show()
            else pane.post { if (screen.current(id) && form.isShown) projectReplace() }
        }
    }

    private fun projectReplace() {
        val term = query.text.toString()
        if (term.isEmpty()) return screen.note("请输入查找内容")
        val replacement = value.text.toString()
        val case = exact.isChecked
        val word = whole.isChecked
        val id = screen.revision
        val from = screen.buffer()
        fun current() = valid(id, minOf(from.anchor, from.caret), maxOf(from.anchor, from.caret), term, case, word) &&
            value.text.toString() == replacement && !composing()
        screen.operation("替换预览") {
            if (!current()) return@operation
            val plan = screen.session.preview(from, ProjectReplacement(term, replacement, case, word)).await()
            if (!current()) return@operation
            if (plan.groups.isEmpty()) {
                count.text = "未找到"
                return@operation
            }
            ProjectEditPreview(screen).show(plan, ::current)
        }
    }

    private fun match(forward: Boolean) {
        counting?.cancel()
        if (query.text.isEmpty()) { count.text = "请输入查找内容"; return }
        val id = screen.revision
        val text = pane.text.toString()
        val left = pane.selectionStart
        val right = pane.selectionEnd
        val term = query.text.toString()
        val case = exact.isChecked
        val word = whole.isChecked
        screen.operation("查找") {
            val hit = withContext(Dispatchers.Default) {
                EditorTextTools.find(text, left, right, term, forward, case, word)
            }
            if (!valid(id, left, right, term, case, word)) return@operation
            if (hit == null) count.text = "未找到"
            else {
                count.text = "${hit.index} / ${hit.count}"
                pane.selectOffsets(hit.start, hit.end)
            }
        }
    }

    private fun replace(all: Boolean) {
        counting?.cancel()
        if (query.text.isEmpty()) { count.text = "请输入查找内容"; return }
        val id = screen.revision
        val text = pane.text.toString()
        val left = pane.selectionStart
        val right = pane.selectionEnd
        val term = query.text.toString()
        val replacement = value.text.toString()
        val case = exact.isChecked
        val word = whole.isChecked
        screen.operation("替换") {
            val edit = withContext(Dispatchers.Default) {
                EditorTextTools.replace(text, left, right, term, replacement, all, case, word)
            }
            if (!valid(id, left, right, term, case, word) || value.text.toString() != replacement) return@operation
            if (edit == null) {
                count.text = if (all) "未找到" else "请先选中匹配项"
                return@operation
            }
            fun apply() {
                if (valid(id, left, right, term, case, word) && value.text.toString() == replacement &&
                    pane.applyEdit(edit))
                    count.text = "已替换 ${edit.count} 处"
            }
            if (all) MaterialAlertDialogBuilder(screen).setTitle("替换 ${edit.count} 处匹配？")
                .setMessage("${term.take(100)} → ${replacement.take(100)}")
                .setPositiveButton("替换") { _, _ -> apply() }
                .setNegativeButton(android.R.string.cancel, null).show()
            else apply()
        }
    }

    private fun valid(id: Long, left: Int, right: Int, term: String, case: Boolean, word: Boolean) =
        screen.current(id) && form.isShown && !pane.hasComposingText() && !pane.text.isInBatchEdit &&
            pane.selectionStart == left && pane.selectionEnd == right &&
            term == query.text.toString() && case == exact.isChecked && word == whole.isChecked
}
