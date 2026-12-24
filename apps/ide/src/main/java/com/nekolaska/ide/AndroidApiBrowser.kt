package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.nekolaska.config.ProjectConfig
import com.nekolaska.editor.AndroidApiIndex
import com.nekolaska.editor.JavaDefinition
import com.nekolaska.editor.LuaBufferTokens
import com.nekolaska.editor.LuaDefinitions
import com.nekolaska.editor.NativeCompletion
import com.nekolaska.layout.RuntimeProfile
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A read-only view of the same index used by completion. One instance per browsing session. */
internal class AndroidApiBrowser(private val owner: AppCompatActivity) {
    private val editor = owner as? EditorActivity
    private val id = editor?.revision ?: 0L
    private val panel = AppCompatDialog(owner)
    private val active get() = panel.isShowing && !owner.isFinishing && !owner.isDestroyed
    private val heading = if (editor == null) "Android API" else "工程与 Android API"
    private val title = owner.label(heading, 17, bold = true).oneLine()
    private val subtitle = owner.label("", 12, R.color.subtle)
    private val field = owner.inlineInput("类名或包名前缀")
    private val scope = owner.label("", 12, R.color.primary, true).apply { pad(12, 7) }
    private val rows = Rows()
    private val list = ListView(owner).apply { adapter = rows; divider = null }
    private val message = owner.label("", 12, R.color.subtle).apply { pad(12, 4) }
    private val buttons = owner.stack(true)
    private lateinit var copyImport: View
    private val insert = owner.textAction("导入源码") {
        val selected = entry ?: return@textAction
        val screen = editor ?: return@textAction
        if (!screen.current(id) || !screen.ready()) return@textAction stale()
        panel.dismiss()
        screen.importFromBrowser(api, selected)
    }
    private lateinit var api: AndroidApiIndex
    private var profile: RuntimeProfile? = null
    private var runtime = ""
    private var query = ""
    private var entry: AndroidApiIndex.Entry? = null
    private var pending: Job? = null
    private var editing = false
    private var viewedDrafts = emptyMap<java.io.File, String>()

    fun fromEditor() {
        val screen = requireNotNull(editor)
        val pane = screen.pane
        if (pane.hasComposingText()) return owner.note("输入尚未完成")
        val at = pane.selectionStart
        val term = AndroidApiIndex.term(pane.text, at, pane.selectionEnd)
        val file = screen.file
        if (file?.extension != "lua" || at != pane.selectionEnd || term.isEmpty() || pane.text.length > LuaBufferTokens.MAX_UNITS) {
            search(term)
            return
        }
        val snapshot = pane.sourceSnapshot(file.path, pane.text.toString())
        val drafts = screen.session.drafts
        owner.lifecycleScope.launch {
            val hit = try {
                withContext(Dispatchers.IO) { screen.apiIndex().definition(screen.root, snapshot, at, drafts) }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) {
                if (screen.current(id)) screen.note(failure.summary())
                return@launch
            }
            if (!screen.current(id) || !screen.ready() || pane.selectionStart != at || pane.selectionEnd != at ||
                drafts != screen.session.drafts) return@launch
            if (hit != null) showDefinition(hit) else search(term)
        }
    }

    fun showDefinition(hit: JavaDefinition) = search(hit.owner, hit)

    fun search(initial: String = "", definition: JavaDefinition? = null) = with(owner) {
        val member = definition?.member.orEmpty()
        if (editor != null && !editor.ready()) return@with
        val pane = editor?.pane
        val x = pane?.offsetX ?: 0
        val y = pane?.offsetY ?: 0
        val wide = resources.configuration.screenWidthDp >= 840
        pane?.dismissSelectionTools()
        val body = stack().apply {
            pad(10, 6)
            background = shape(R.color.paper, 22)
            place(stack(true).apply {
                place(iconButton(R.drawable.ic_back, if (pane == null) "关闭" else "返回源码") { panel.dismiss() }, dp(48), dp(48))
                place(stack().apply { place(this@AndroidApiBrowser.title); place(subtitle) }, 0, WRAP, 1f)
            })
            place(field, FILL, dp(48))
            place(scope)
            place(message)
            place(list, FILL, 0, 1f)
            place(buttons)
        }
        fun button(label: String, action: () -> Unit) = owner.textAction(label, action).also {
            buttons.place(it, 0, dp(48), 1f)
        }
        button("查找类") { switch(null); field.requestFocus(); field.selectAll() }
        copyImport = button("复制导入") { entry?.let { copy("import \"${it.name}\"") } }
        if (editor?.file?.extension == "lua") buttons.place(insert, 0, dp(48), 1f)
        buttons.visibility = View.GONE
        field.isEnabled = false
        field.hint = "类名或包名前缀"
        field.doAfterTextChanged { if (!editing && field.isEnabled) refresh(typing = true) }
        list.setOnItemClickListener { _, _, position, _ ->
            if (editor != null && !editor.current(id)) return@setOnItemClickListener stale()
            val row = rows.items.getOrNull(position) ?: return@setOnItemClickListener
            if (row.entry != null) switch(row.entry) else copy(row.text)
        }
        panel.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        panel.setContentView(body)
        panel.setCanceledOnTouchOutside(true)
        panel.setOnDismissListener {
            pending?.cancel()
            if (pane != null && editor.current(id)) pane.eventHandler.scrollBy(
                (x - pane.offsetX).toFloat(), (y - pane.offsetY).toFloat())
        }
        // On tablets reuse the file rail's footprint so even a long selected name stays in view.
        val rail = if (wide && pane != null) owner.window.decorView.width - pane.width else 0
        val overFiles = rail >= dp(280)
        val window = requireNotNull(panel.window)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setGravity(when {
            overFiles -> Gravity.START
            wide -> Gravity.END
            else -> Gravity.BOTTOM
        })
        window.setDimAmount(0.14f)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val height = resources.configuration.screenHeightDp
        val width = when {
            overFiles -> minOf(rail, dp(384))
            wide -> dp(384)
            else -> FILL
        }
        window.setLayout(width, if (wide || height < 480) FILL else dp(height * 3 / 5))
        panel.show()
        if (!wide && pane != null) body.post {
            if (!active || !editor.current(id)) return@post
            val a = IntArray(2); val b = IntArray(2)
            pane.getLocationOnScreen(a); body.getLocationOnScreen(b)
            val space = b[1] - a[1]
            val cursor = pane.cursor
            val lineBottom = pane.getCharOffsetY(cursor.leftLine, cursor.leftColumn).toInt()
            if (space > 2 * pane.rowHeight && lineBottom > space - pane.rowHeight)
                pane.eventHandler.scrollBy(0f, (lineBottom - space + pane.rowHeight).toFloat())
        }
        query = initial
        pending = lifecycleScope.launch {
            try {
                val drafts = editor?.let { it.session.snapshot(it.buffer()).await() }.orEmpty()
                viewedDrafts = editor?.session?.drafts.orEmpty()
                if (definition != null && !withContext(Dispatchers.IO) { definition.validate(drafts) }) {
                    if (active) stale()
                    return@launch
                }
                val dictionary = editor?.apiIndex() ?: withContext(Dispatchers.IO) {
                    androidDictionary(owner).api
                }
                val path = editor?.file
                api = if (editor == null || path == null) dictionary else withContext(Dispatchers.IO) {
                    dictionary.forProject(editor.root, path, drafts)
                }
                val config = editor?.let { screen -> withContext(Dispatchers.IO) {
                    val file = screen.root.resolve("nelua.json")
                    val json = LuaDefinitions.read(file, ProjectConfig.MAX_BYTES, drafts)?.text ?: error("无法读取工程配置")
                    ProjectConfig.parse(json)
                } }
                if (!active) return@launch
                if (editor != null && !editor.current(id)) return@launch stale()
                profile = config?.runtime
                runtime = when {
                    config == null -> "最低 Runtime"
                    config.trustedJava -> "当前底包：${config.runtime.id}"
                    else -> "当前底包：${config.runtime.id}，尚未启用 Java 访问"
                }
                val direct = if (initial.isBlank()) null else withContext(Dispatchers.Default) {
                    if (member.isNotEmpty()) api.definitionEntry(initial, profile)
                    else api.unique(initial, api.classes(initial, profile))
                }
                if (active) switch(direct, member)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (problem: Exception) { if (active) display(emptyList(), problem.summary()) }
        }
    }

    private fun switch(next: AndroidApiIndex.Entry?, member: String = "") {
        entry = next
        val importVisibility = if (next?.origin != null && '$' in next.name) View.GONE else View.VISIBLE
        copyImport.visibility = importVisibility
        insert.visibility = importVisibility
        title.text = next?.name?.substringAfterLast('.') ?: heading
        subtitle.text = next?.name?.substringBeforeLast('.')
        subtitle.visibility = if (next == null) View.GONE else View.VISIBLE
        scope.text = next?.origin?.let { "$it　$runtime" } ?: runtime
        insert.isEnabled = false
        buttons.visibility = if (next == null) View.GONE else View.VISIBLE
        editing = true
        field.hint = if (next == null) "搜索类名或包名" else "搜索方法、字段或参数类型"
        field.setText(if (next == null) query else member)
        field.isEnabled = true
        editing = false
        refresh(typing = false)
    }

    private fun refresh(typing: Boolean) {
        pending?.cancel()
        insert.isEnabled = false
        val current = entry
        val filter = field.text.toString().trim()
        if (current == null) query = filter
        if (current != null && !current.available(profile)) {
            field.visibility = View.GONE
            return display(emptyList(), "需要 ${current.minimum.id} Runtime")
        }
        field.visibility = View.VISIBLE
        list.isEnabled = false
        pending = owner.lifecycleScope.launch {
            try {
                if (typing) delay(110)
                val items = withContext(if (current == null) Dispatchers.Default else Dispatchers.IO) {
                    if (current == null) api.classes(filter, profile).map { Row(it.label(profile), it) }
                    else {
                        val signatures = api.signatures(current, profile, filter)
                        if (editor != null && !api.validate(current)) null else signatures.map { Row(it) }
                    }
                }
                if (!active) return@launch
                if (items == null || editor != null && (!editor.current(id) || viewedDrafts != editor.session.drafts))
                    return@launch stale()
                insert.isEnabled = current != null && (current.origin == null || '$' !in current.name)
                display(items, when {
                    current == null && filter.isBlank() -> ""
                    current == null -> "未找到匹配的类"
                    filter.isNotEmpty() -> "没有匹配的成员"
                    current.origin != null -> "未读取到此类的公开声明，请检查工程源码和依赖"
                    else -> "当前设备无法提供此类的公开签名"
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (problem: Exception) { if (active) display(emptyList(), problem.summary()) }
        }
    }

    private fun stale() {
        panel.dismiss()
        owner.note("工程已变化，请重新查找")
    }

    private fun display(items: List<Row>, empty: String) {
        rows.items = items
        rows.notifyDataSetChanged()
        list.isEnabled = true
        list.setSelection(0)
        message.text = when {
            items.isNotEmpty() -> if (entry == null) "${items.size} 个类" else "${items.size} 个公开成员"
            empty.isBlank() -> "输入类名、包名或内部类名"
            else -> empty
        }
        message.visibility = View.VISIBLE
    }

    private data class Row(val text: String, val entry: AndroidApiIndex.Entry? = null)
    private inner class Rows : BaseAdapter() {
        var items = emptyList<Row>()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
            (recycled as? TextView ?: owner.label("").apply {
                minimumHeight = owner.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                pad(12, 9)
            }).apply { text = getItem(position).text }
    }

    private fun copy(value: String) {
        val clipboard = owner.getSystemService(ClipboardManager::class.java) ?: return owner.note("剪贴板不可用")
        clipboard.setPrimaryClip(ClipData.newPlainText("NeLua API", value))
        owner.note("已复制")
    }
}
