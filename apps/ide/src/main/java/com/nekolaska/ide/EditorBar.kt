package com.nekolaska.ide

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nekolaska.editor.AndroidApiIndex
import github.znzsofficial.neluaj.R

/** The primary row stays fixed. Secondary actions share one policy with the overflow menu. */
internal class EditorBar(private val owner: EditorActivity) {
    enum class Action(val label: String) {
        BACK("工程列表"), FILES("工程文件"), SAVE("保存"), SAVE_ALL("全部保存"), RUN("运行"), PACK("打包 APK"),
        UNDO("撤销"), REDO("重做"), COMMENT("切换注释"), FORMAT("格式化"), CHECK("检查工程"), ISSUES("本文件问题"),
        FIND("查找与替换"), OUTLINE("文件大纲"), DEFINITION("跳到定义"), REFERENCES("查找引用"), RETURN("返回原位置"),
        PREVIEW("预览布局"), LAYOUT("布局助手"), CONFIG("工程设置"), JSON_TREE("JSON 树编辑"), COPY("另存为"), RELOAD("重新读取"),
        HISTORY("本地历史与差异"), REDIRECT("重定向模块引用"), IMPORT("导入光标处的类"), DEPENDENCIES("工程依赖"),
        DEBUG("调试当前脚本"), RESOURCES("工程资源"), RENAME_EXPORT("重命名导出成员"),
        PREFERENCES("编辑器设置"), HELP("开发参考"), SYMBOL_HELP("光标处帮助"), API("查 API"), OUTPUT("运行和打包输出")
    }

    private val pane = owner.pane
    private val problemPanel = owner.problems.view
    val findPanel = owner.problems.findPanel
    val recoveryPanel = FrameLayout(owner).apply { visibility = View.GONE }
    private val tools = owner.stack(true)
    private val tabStrip = EditorTabs(owner)
    private val contextStrip = EditorContextStrip(owner)
    private var keyboard = false
    private var symbolsSelected = false
    private var dirty = false
    private val symbolBar = HorizontalScrollView(owner).apply {
        isHorizontalScrollBarEnabled = false
    }
    private val undo = owner.iconButton(R.drawable.ic_undo, Action.UNDO.label) { owner.execute(Action.UNDO) }
    private val switch = owner.iconButton(R.drawable.ic_editor_code, "显示符号", R.color.primary) {
        symbolsSelected = !symbolsSelected
        arrange()
    }
    private val find = owner.iconButton(R.drawable.ic_search, Action.FIND.label) { owner.execute(Action.FIND) }
    private val accessory = owner.stack(true).apply {
        setBackgroundColor(owner.ideColor(R.color.base))
        pad(4, 0)
        place(switch, owner.dp(48), owner.dp(48))
        place(tools, 0, WRAP, 1f)
        place(symbolBar, 0, WRAP, 1f)
        place(find, owner.dp(48), owner.dp(48))
    }
    private var actions = EditorActions(0, false, false)
    val messageAnchor: View? get() = listOf(contextStrip.status, accessory).firstOrNull { it.isShown }
    private var shownFile: java.io.File? = null
    private data class Toolbar(val slots: Int, val undo: Boolean, val symbols: Boolean)
    private var shownPlan: Toolbar? = null
    private val settings = EditorSettings(owner)
    private val title = owner.label(owner.projectTitle, 17, bold = true).oneLine()
    private val api = owner.textAction(Action.API.label) { owner.execute(Action.API) }.apply {
        visibility = View.GONE
        setSingleLine()
    }
    private val location = owner.label("", 12, R.color.subtle).oneLine().apply {
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val fileHeading = owner.stack().apply {
        minimumHeight = owner.dp(48)
        gravity = Gravity.CENTER_VERTICAL
        ripple()
        tooltipText = Action.FILES.label
        place(this@EditorBar.title)
        place(location)
        setOnClickListener { owner.execute(Action.FILES) }
    }
    // The workspace resolves /data/user/0 to /data/data before opening a project.
    private val locationRoot = try {
        if (owner.root.canonicalFile.toPath().startsWith(owner.filesDir.canonicalFile.toPath()))
            "本机工程" else "共享工程"
    } catch (_: java.io.IOException) { "工程" }
    private var folder = locationRoot
    val progress = owner.busyIndicator(2)

    private fun LinearLayout.icon(drawable: Int, action: Action) {
        val run = action == Action.RUN
        val button = owner.iconButton(drawable, action.label,
            if (run) R.color.on_primary else R.color.ink, filled = run) { owner.execute(action) }
        if (run) button.cornerRadius = owner.dp(13)
        place(button, owner.dp(48), owner.dp(48))
    }

    val content = with(owner) {
        val top = stack(true).apply {
            setBackgroundColor(ideColor(R.color.paper))
            pad(4, 4)
            icon(R.drawable.ic_folder, Action.FILES)
            place(fileHeading, 0, WRAP, 1f)
            place(api, dp(88), WRAP)
            place(undo, dp(48), dp(48))
            icon(R.drawable.ic_save, Action.SAVE)
            icon(R.drawable.ic_play, Action.RUN)
            val overflow = iconButton(R.drawable.ic_more, "更多操作") {
                val hiddenTabs = tabStrip.view.visibility != View.VISIBLE && owner.session.tabs.size > 1
                EditorMenu(owner, actions).show(if (hiddenTabs) tabStrip::showOverview else null)
            }
            place(overflow, dp(48), dp(48))
        }
        val symbols = stack(true).apply {
            place(label("补全", 13, R.color.primary, true).apply {
                gravity = Gravity.CENTER
                tooltipText = "显示代码提示（Ctrl+Space）"
                ripple()
                setOnClickListener {
                    val file = owner.file
                    if (file?.extension !in listOf("lua", "xml") && file != owner.root.resolve("nelua.json"))
                        note("代码提示适用于 Lua、布局 XML 和工程配置")
                    else {
                        pane.requestFocus()
                        if (!pane.requestSuggestions()) note("请先结束选区或输入法组词，再将光标放到代码后")
                    }
                }
            }, dp(52), dp(48))
            val pairs = listOf("⇥", "(", ")", "{", "}", "=", ":", "\"", "[", "]", "'", ".", ",", "?", "=>", "+", "-", "*", "/", "_", "#")
            for (symbol in pairs) place(label(symbol, 18).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.MONOSPACE
                if (symbol == "⇥") contentDescription = "插入缩进"
                ripple()
                setOnClickListener {
                    if (pane.isEditable) {
                        val text = if (symbol != "⇥") symbol else if (settings.tabs)
                            "\t" else " ".repeat(pane.tabWidth)
                        pane.paste(text)
                        pane.requestFocus()
                    }
                }
            }, dp(if (symbol.length > 1) 56 else 48), dp(48))
        }
        symbolBar.addView(symbols)
        stack().apply {
            place(top)
            place(tabStrip.view)
            place(contextStrip.breadcrumb)
            place(recoveryPanel)
            place(progress, FILL, dp(2))
            place(pane, FILL, 0, 1f)
            place(problemPanel, FILL, WRAP)
            place(contextStrip.status)
            place(accessory)
        }
    }

    // A sibling that was GONE during measurement has no bounds yet. Commit the
    // new toolbar after layout so both weighted rows get a fresh measure pass.
    private val relayout = Runnable { arrange() }
    private fun scheduleArrange() {
        content.removeCallbacks(relayout)
        content.post(relayout)
    }

    init {
        content.viewTreeObserver.addOnGlobalFocusChangeListener { _, _ ->
            if (keyboard) scheduleArrange()
        }
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleArrange() }
        // Showing or collapsing a panel can change the free height without
        // changing the outer container's bounds.
        pane.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleArrange() }
        settings.applyToPane()
        pane.setProblemCountListener { total ->
            contextStrip.count(total)
            owner.problems.count(total)
        }
        arrange()
    }

    private fun arrange(): Unit = with(owner) {
        // The drawer can consume the insets before a toolbar child receives them.
        // Keep a manual selection until the next actual keyboard transition.
        val ime = ViewCompat.getRootWindowInsets(content)?.isVisible(WindowInsetsCompat.Type.ime())
        if (ime != null && keyboard != ime) {
            keyboard = ime
            symbolsSelected = ime
        }
        fun View.visibleHeight() = if (visibility == View.VISIBLE) height else 0
        val available = content.height - content.paddingTop - content.paddingBottom - recoveryPanel.visibleHeight()
        val recovery = recoveryPanel.visibility == View.VISIBLE
        problems.compact(keyboard || recovery || available < dp(440))
        val room = available - problemPanel.visibleHeight()
        val width = content.width - content.paddingLeft - content.paddingRight - accessory.paddingLeft - accessory.paddingRight
        val density = resources.displayMetrics.density
        // Source shortcuts must not insert into a hidden selection while typing a search or log filter.
        val panelInput = keyboard && problemPanel.hasFocus()
        val plan = EditorRoom((width / density).toInt(), (room / density).toInt(), keyboard,
            settings.symbols, recovery || panelInput, symbolsSelected)
        val symbols = plan.showingSymbols
        contextStrip.breadcrumb.visibility = if (plan.breadcrumb) View.VISIBLE else View.GONE
        val docked = problemPanel.visibility == View.VISIBLE
        contextStrip.showCoordinates(docked)
        val status = if (plan.status && !docked) View.VISIBLE else View.GONE
        if (contextStrip.status.visibility != status) {
            contextStrip.status.visibility = status
            position()
        }
        val slots = plan.slots
        undo.visibility = if (plan.undo) View.VISIBLE else View.GONE
        accessory.visibility = if (plan.attachment) View.VISIBLE else View.GONE
        switch.visibility = if (plan.keys) View.VISIBLE else View.GONE
        tools.visibility = if (symbols) View.GONE else View.VISIBLE
        find.visibility = if (symbols) View.VISIBLE else View.GONE
        symbolBar.visibility = find.visibility
        if ((tabStrip.view.visibility == View.VISIBLE) != plan.tabs) {
            tabStrip.view.visibility = if (plan.tabs) View.VISIBLE else View.GONE
            heading()
        }
        val toolbar = Toolbar(slots, plan.undo, symbols)
        if (api.visibility == View.VISIBLE) selectionHeading(true)
        if (shownFile == file && shownPlan == toolbar) return@with
        shownPlan = toolbar
        switch.setIconResource(if (symbols) R.drawable.ic_editor_commands else R.drawable.ic_editor_code)
        switch.contentDescription = if (symbols) "显示常用命令" else "显示符号"
        switch.tooltipText = switch.contentDescription
        if (shownFile != file) {
            contextStrip.file(file)
            folder = file?.parentFile?.relativeTo(root)?.invariantSeparatorsPath.orEmpty()
                .replace("/", " › ").ifEmpty { locationRoot }
        }
        shownFile = file
        val lua = file?.extension == "lua"
        val layout = lua && file?.toPath()?.startsWith(root.resolve("res/layout").toPath()) == true
        val previous = actions
        actions = EditorActions(slots, lua, layout, plan.undo, json = file?.extension.equals("json", true))
        if (actions.visible == previous.visible) return@with
        tools.removeAllViews()
        for (action in actions.visible) {
            val color = if (action == Action.ISSUES) R.color.primary else R.color.subtle
            val button = iconButton(action.menuIcon(), action.label, color) { execute(action) }
            tools.place(button, 0, dp(48), 1f)
        }
    }

    fun tabs(items: List<DocumentDeck.Tab>) = tabStrip.show(items)

    private fun heading() {
        val compact = tabStrip.view.visibility != View.VISIBLE
        val caption = if (compact) owner.file?.name ?: owner.projectTitle else owner.projectTitle
        title.text = if (compact && dirty) "$caption *" else caption
        title.contentDescription = if (compact && dirty) "未保存，$caption" else caption
    }

    fun update(dirty: Boolean) {
        this.dirty = dirty
        tabStrip.edited(owner.file, dirty)
        if (shownFile != owner.file) arrange()
        heading()
        position()
    }

    fun position() {
        val file = owner.file ?: return
        val cursor = pane.cursor
        val lookup = pane.isSelectText && AndroidApiIndex.term(pane.text, pane.selectionStart, pane.selectionEnd).isNotEmpty()
        selectionHeading(lookup)
        val at = "${cursor.leftLine + 1}:${cursor.leftColumn + 1}"
        contextStrip.position(at)
        location.text = if (contextStrip.status.isShown || contextStrip.breadcrumb.isShown) locationRoot else "$folder  $at"
        location.contentDescription = "${file.name}，第 ${cursor.leftLine + 1} 行，第 ${cursor.leftColumn + 1} 列，$folder"
    }

    private fun selectionHeading(lookup: Boolean) {
        val compact = lookup && content.width < owner.dp(460)
        api.visibility = if (lookup) View.VISIBLE else View.GONE
        fileHeading.visibility = if (compact) View.GONE else View.VISIBLE
        val params = api.layoutParams as LinearLayout.LayoutParams
        val width = if (compact) 0 else owner.dp(88)
        if (params.width != width) {
            params.width = width
            params.weight = if (compact) 1f else 0f
            api.layoutParams = params
        }
    }

    fun preferences() = settings.show { arrange() }
}
