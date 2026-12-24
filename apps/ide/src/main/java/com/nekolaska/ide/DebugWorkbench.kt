package com.nekolaska.ide

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import github.znzsofficial.neluaj.R
import com.nekolaska.ide.DebugConnection.Motion

internal fun EditorActivity.debugScript(project: Boolean = true) {
    if (!ready() || pane.hasComposingText()) return note("请先完成当前输入")
    val entry = file ?: return
    val path = entry.relativeTo(root).invariantSeparatorsPath
    val code = pane.text.toString()
    if (path.length > 240 || code.length !in 1..131072 || '\u0000' in code)
        return note("脚本调试支持非空 Lua 文本，最多 128 Ki 字符，路径不超过 240 字符")
    val cursor = pane.caretOffset()
    val id = revision
    val input = buffer()
    operation("准备调试") {
        val files = if (!project) mapOf(path to code) else {
            val drafts = session.snapshot(input).await()
            withContext(Dispatchers.IO) { DebugSources.capture(root, entry, code, drafts) }
        }
        if (current(id) && file == entry && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            openDebugger(DebugRequest(path, files, project), cursor)
    }
}

/** The editor owns the session. A read-only Sora pane keeps VM snapshots out of the live undo stack. */
internal class DebugWorkbench(
    private val screen: EditorActivity,
    private val request: DebugRequest,
    private val launch: EditorBreakpoints.Launch,
    private val leave: () -> Unit
) : AutoCloseable {
    private var connection: DebugConnection? = null
    private val points = mutableMapOf<String, MutableSet<Int>>()
    private var path = ""
    private var pausedPath = ""
    private var cursor = 0
    private val paused get() = connection?.phase == DebugSessionState.Phase.PAUSED
    private var framesTruncated = false
    private val files by lazy { screen.stack(true) }
    private val heading = screen.label("", 15, bold = true).oneLine()
    private val status = screen.label("", 13, R.color.primary, true).oneLine()
    private val details by lazy { screen.stack() }
    private val tabs by lazy { screen.stack(true) }
    private val sections = listOf("变量", "调用栈", "断点", "输出")
    private var section = 2
    private var frames = emptyList<DebugFrame>()
    private var selectedFrame = 0
    private var changed = emptySet<Int>()
    private var stepping = false
    private var output = "尚无运行结果"
    private val scroll by lazy { ScrollView(screen).apply { addView(details) } }
    private val start by lazy {
        screen.primary("启动", R.drawable.ic_play) { if (paused) runNext(Motion.CONTINUE) else begin() }.apply {
            minWidth = screen.dp(72)
            iconPadding = screen.dp(3)
            pad(9, 0)
        }
    }
    private val step by lazy { command("步入") { runNext(Motion.INTO) } }
    private val stop by lazy { command("停止") { connection?.stop() } }

    private fun command(text: String, action: () -> Unit) = screen.textAction(text, action)


    private val code = DebugSourcePane(screen)
    private val panel = WorkbenchPanel(screen, alwaysShowHeader = true, change = ::expand)
    private val arrow = screen.iconButton(R.drawable.ic_chevron, "收起调试面板") { expand(!panel.expanded) }
    private var closed = false
    val view = screen.stack()

    fun open(offset: Int) = with(screen) {
        launch.points.forEach { (file, lines) -> points[file] = lines.toMutableSet() }
        EditorSettings(screen).applyToPane(code)
        code.isEditable = false
        code.setLineNumberEnabled(true)
        code.setAutomaticCompletionEnabled(false)
        code.onNumber = ::togglePoint
        view.setBackgroundColor(ideColor(R.color.paper))
        view.place(stack(true).apply {
            pad(4, 2)
            place(iconButton(R.drawable.ic_back, "返回编辑器", click = leave), dp(48), dp(48))
            place(stack().apply {
                place(heading)
                place(status)
            }, 0, WRAP, 1f)
            place(step, dp(48), dp(48))
            place(stop, dp(48), dp(48))
            place(start, WRAP, dp(48))
        }, FILL, dp(56))
        for (name in request.sources.keys.sortedBy { it != request.entry }) {
            files.place(textAction(name) { displayFile(name) }.apply { tag = name }, WRAP, dp(48))
        }
        view.place(HorizontalScrollView(screen).apply {
            setBackgroundColor(ideColor(R.color.base))
            isHorizontalScrollBarEnabled = false
            addView(files)
        }, FILL, dp(48))
        view.place(code, FILL, 0, 1f)
        sections.forEachIndexed { index, name ->
            tabs.place(textAction(name) {
                if (section == index && panel.expanded) expand(false)
                else { section = index; expand(true); render() }
            }, 0, dp(48), 1f)
        }
        tabs.place(arrow, dp(48), dp(48))
        details.pad(12, 2)
        panel.setBackgroundColor(ideColor(R.color.base))
        panel.place(stack().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            place(View(screen).apply { background = shape(R.color.subtle, 3); alpha = .55f }, dp(36), dp(4))
            (getChildAt(0).layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
            place(tabs, FILL, dp(48))
        }, FILL, panel.header)
        panel.place(scroll, FILL, 0, 1f)
        view.place(panel, FILL, WRAP)
        val entry = request.sources.getValue(request.entry)
        displayFile(request.entry, entry.substring(0, offset.coerceIn(0, entry.length)).lines().size)
        expand(true)
        if (launch.stale.isEmpty()) begin() else render()
    }

    private fun expand(open: Boolean) {
        panel.showBody(open, screen.dp(234))
        scroll.visibility = if (open) View.VISIBLE else View.GONE
        arrow.rotation = if (open) 0f else 180f
        arrow.contentDescription = if (open) "收起调试面板" else "展开调试面板"
        arrow.tooltipText = arrow.contentDescription
    }

    private fun togglePoint(line: Int): Boolean {
        if (connection != null) {
            screen.note("停止后可更改断点")
            return true
        }
        val marks = points.getOrPut(path) { mutableSetOf() }
        if (!marks.remove(line)) {
            if (points.values.sumOf { it.size } >= launch.capacity) {
                screen.note("工程最多设置 256 个断点")
                return true
            }
            marks.add(line)
        }
        update()
        if (section == 2) render()
        return true
    }

    private fun displayFile(file: String, at: Int? = null) {
        val source = request.sources[file] ?: return
        if (file != path) {
            path = file
            code.setSourcePath(file)
            code.setText(source)
        }
        update()
        val line = at ?: cursor.takeIf { paused && file == pausedPath } ?: points[file]?.minOrNull() ?: 1
        code.gotoLine(line)
        code.post { if (!closed && path == file) code.ensurePositionVisible(code.cursor.leftLine, 0, false) }
    }

    private fun update() {
        val active = connection != null
        start.text = if (active) "继续" else "启动"
        start.isEnabled = !active || paused
        start.visibility = if (active && !paused) View.GONE else View.VISIBLE
        step.isEnabled = paused
        stop.isEnabled = active && connection?.phase != DebugSessionState.Phase.STOPPING
        step.visibility = if (paused) View.VISIBLE else View.GONE
        stop.visibility = if (active) View.VISIBLE else View.GONE
        for (item in listOf(step, stop)) item.alpha = if (item.isEnabled) 1f else .35f
        heading.text = when {
            paused -> "已暂停"
            request.project -> "NeLua 调试"
            else -> "Lua 调试"
        }
        status.text = when {
            paused -> if (pausedPath == path) "第 $cursor 行" else "${pausedPath.substringAfterLast('/')}:$cursor"
            connection?.phase == DebugSessionState.Phase.CONNECTING -> "连接中"
            connection?.phase == DebugSessionState.Phase.STOPPING -> "停止中"
            active -> "运行中"
            cursor > 0 -> "错误位置  ${pausedPath.substringAfterLast('/')}:$cursor"
            points.values.any { it.isNotEmpty() } -> "${points.values.sumOf { it.size }} 个断点"
            else -> "首行暂停"
        }
        status.ellipsize = android.text.TextUtils.TruncateAt.START
        status.contentDescription = if (paused) "暂停在 $pausedPath:$cursor" else status.text
        status.tooltipText = status.contentDescription
        for (i in 0 until files.childCount) {
            val button = files.getChildAt(i) as TextView
            val name = button.tag as String
            button.isSelected = name == path
            button.setTextColor(screen.ideColor(if (button.isSelected) R.color.primary else R.color.subtle))
            button.typeface = if (button.isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            if (button.isSelected) button.post { button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height)) }
        }
        code.marks = points[path].orEmpty().toSet()
        code.executionLine = if (path == pausedPath) cursor else 0
        code.inspectedLine = frames.getOrNull(selectedFrame)?.takeIf { paused && it.path == path }?.line ?: 0
    }

    private fun begin() {
        if (connection != null) return
        cursor = 0
        frames = emptyList()
        stepping = false
        output = "运行中"
        section = 3
        expand(true)
        render()
        val session = DebugConnection(screen, request, DebugRequest.points(points), ::snapshot, ::update, ::end)
        connection = session
        update()
        session.start()
    }

    private fun runNext(motion: Motion) {
        if (!paused) return
        cursor = 0
        stepping = motion != Motion.CONTINUE
        output = "运行中"
        section = 3
        render()
        connection?.advance(motion)
        update()
    }

    private fun snapshot(file: String, line: Int, next: List<DebugFrame>, truncated: Boolean) {
        framesTruncated = truncated
        changed = if (stepping) DebugFrame.changes(frames, next) else emptySet()
        frames = next
        selectedFrame = 0
        section = 0
        expand(true)
        output = "已暂停  $file:$line"
        pausedPath = file
        cursor = line
        displayFile(file, line)
        render()
    }

    private fun console(value: String) = screen.label(value, 13).apply {
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        pad(12, 10)
        background = screen.shape(R.color.base, 10)
    }

    private fun render() {
        sections.forEachIndexed { i, _ ->
            val tab = tabs.getChildAt(i) as TextView
            tab.isSelected = section == i
            tab.alpha = if (tab.isSelected) 1f else .9f
            tab.setTextColor(screen.ideColor(if (tab.isSelected) R.color.primary else R.color.subtle))
            tab.typeface = if (tab.isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        details.removeAllViews()
        fun hint(text: String) = details.place(screen.label(text, 13, R.color.subtle).apply { pad(6, 12) })
        fun link(title: String, action: () -> Unit) = details.place(screen.textAction(title, action).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        })
        when (section) {
            0 -> {
                val frame = frames.getOrNull(selectedFrame)
                if (!paused || frame == null) hint("暂停后显示当前栈帧的局部变量") else {
                    details.place(screen.stack(true).apply {
                        place(command("#$selectedFrame   ${frame.site}") { displayFile(frame.path, frame.line) }.apply {
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            setSingleLine()
                            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                            tooltipText = frame.site
                        }, 0, screen.dp(48), 1f)
                        if (selectedFrame == 0) {
                            place(command("越过") { runNext(Motion.OVER) }, WRAP, screen.dp(48))
                            if (frames.size > 1) place(command("步出") { runNext(Motion.OUT) }, WRAP, screen.dp(48))
                        } else place(command("回到执行帧") {
                            selectedFrame = 0
                            displayFile(pausedPath, cursor)
                            render()
                        }, WRAP, screen.dp(48))
                    })
                    if (frame.locals.isEmpty() && !frame.truncated) hint("当前栈帧没有局部变量")
                    val order = frame.locals.indices.sortedByDescending { selectedFrame == 0 && it in changed }
                    val variables = DebugVariables(screen)
                    if (frame.truncated) hint("仅显示部分局部变量")
                    for (i in order) variables.addLocal(details, frame.locals[i], selectedFrame == 0 && i in changed)
                }
            }
            1 -> if (!paused || frames.isEmpty()) hint("暂停后显示调用栈") else {
                if (framesTruncated) hint("仅显示最近 ${frames.size} 个栈帧")
                frames.forEachIndexed { i, frame ->
                    link("${if (i == selectedFrame) "▶  " else ""}#$i   ${frame.site}") {
                        selectedFrame = i
                        section = 0
                        displayFile(frame.path, frame.line)
                        render()
                    }
                }
            }
            2 -> {
                launch.stale.forEach { file ->
                    if (points[file].isNullOrEmpty()) link("$file 源码已变化，原断点已停用") { displayFile(file) }
                }
                if (points.values.all { it.isEmpty() }) hint("未设置断点，启动后在首个执行行暂停。点行号可切换断点。")
                for ((file, marks) in points.toSortedMap()) for (line in marks.sorted()) {
                    link("●   $file:$line") { displayFile(file, line) }
                }
                if (connection == null && points.values.any { it.isNotEmpty() }) link("清空断点") {
                    points.clear(); update(); render()
                }
                hint("隔离调试不提供 Android 页面、Java 或异步请求。返回编辑器后调试停止。")
            }
            3 -> details.place(console(output))
        }
        scroll.scrollTo(0, 0)
    }

    private fun end(result: String, file: String? = null, line: Int = 0) {
        connection?.close()
        connection = null
        frames = emptyList()
        expand(true)
        output = result
        section = 3
        cursor = 0
        if (file != null && file in request.sources && line > 0) {
            pausedPath = file
            cursor = line
            displayFile(file, line)
        } else {
            update()
        }
        render()
    }


    override fun close() {
        if (closed) return
        closed = true
        connection?.close()
        connection = null
        screen.session.breakpoints.finish(launch.id, points)
        code.disposePane()
    }
}
