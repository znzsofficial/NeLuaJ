package com.nekolaska.ide

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.io.EditorDocument
import com.nekolaska.io.EditorDocumentConflict
import github.znzsofficial.neluaj.R
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.SubscriptionReceipt
import kotlinx.coroutines.*
import java.io.File

class EditorActivity : AppCompatActivity() {
    internal companion object {
        const val ROOT = "project"
        const val ROOT_STAMP = "projectStamp"
        const val PROJECT_TITLE = "projectTitle"
        const val REPAIR = "repair"
    }

    internal val session by lazy { ViewModelProvider(this)[EditorSession::class.java] }
    internal val root by lazy { File(requireNotNull(intent.getStringExtra(ROOT))) }
    internal val projectTitle by lazy {
        intent.getStringExtra(PROJECT_TITLE)?.takeIf { it.isNotBlank() } ?: root.name
    }
    internal lateinit var pane: DebugSourcePane
    internal val revision get() = session.revision
    internal var file: File? = null
        private set
    private lateinit var bar: EditorBar
    internal val messageAnchor get() = if (::bar.isInitialized) bar.messageAnchor else null
    internal lateinit var problems: EditorProblems
        private set
    private lateinit var binding: DocumentBinding
    private var activeDirty = false
    internal val hasDirtyDependencies get() = session.tabs.any { !it.selected && it.dirty }
    private lateinit var caretEvents: SubscriptionReceipt<SelectionChangeEvent>
    private lateinit var suggestions: EditorSuggestions
    private lateinit var documents: DocumentPicker
    internal lateinit var images: EditorImages
        private set
    internal lateinit var libraries: EditorLibraries
        private set
    internal val resourceNavigation get() = commands.navigation
    private lateinit var commands: EditorCommands
    private var document: EditorDocument? = null
    private var checkpoint: Job? = null
    private var busy = false
    private var draftWarning = false
    private lateinit var workspace: FrameLayout
    internal lateinit var editorFrame: FrameLayout
        private set
    private var debugger: DebugWorkbench? = null

    internal fun openDebugger(request: DebugRequest, cursor: Int) {
        if (debugger != null) return
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(pane.windowToken, 0)
        val bench = DebugWorkbench(this, request, session.breakpoints.prepare(request.sources), ::closeDebugger)
        debugger = bench
        bar.content.visibility = View.INVISIBLE
        workspace.addView(bench.view, FILL, FILL)
        bench.open(cursor)
    }

    private fun closeDebugger() {
        val bench = debugger ?: return
        debugger = null
        bench.close()
        workspace.removeView(bench.view)
        bar.content.visibility = View.VISIBLE
        pane.isEditable = !busy && document != null
        refreshBreakpoints()
    }

    private fun breakpointPath() = file?.takeIf { it.extension == "lua" }
        ?.relativeTo(root)?.invariantSeparatorsPath

    private fun refreshBreakpoints() {
        val path = breakpointPath()
        pane.marks = if (path != null && session.breakpoints.contains(path))
            session.breakpoints.lines(path, pane.text.toString()) else emptySet()
    }

    private fun toggleBreakpoint(line: Int): Boolean {
        val path = breakpointPath() ?: return false
        if (!ready() || pane.hasComposingText() || pane.text.isInBatchEdit) return false
        if (path.length > 240 || pane.text.length !in 1..131072) return false
        val code = pane.text.toString()
        if (!session.breakpoints.toggle(path, code, line)) note("最多设置 256 个断点")
        refreshBreakpoints()
        return true
    }
    private val configurationPage = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) return@registerForActivityResult
        val source = data.getStringExtra("source") ?: return@registerForActivityResult
        val next = data.getStringExtra("edited") ?: return@registerForActivityResult
        if (!ready() || file != root.resolve("nelua.json") || source != pane.text.toString() ||
            pane.hasComposingText() || pane.text.isInBatchEdit) {
            note("配置源码已变化，请重新打开工程设置")
        } else if (applyJsonDraft(source, next)) note("设置已写入草稿，可撤销或保存")
    }

    internal fun editConfiguration(source: String) {
        configurationPage.launch(android.content.Intent(this, ProjectSettingsActivity::class.java)
            .putExtra("source", source).putExtra("title", projectTitle))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        IdeTheme.apply(this)
        super.onCreate(savedInstanceState)
        pane = DebugSourcePane(this).apply {
            onNumber = ::toggleBreakpoint
            // LatinIME otherwise keeps identifiers composing and blocks code completion.
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        binding = DocumentBinding(pane)
        problems = EditorProblems(this)
        problems.onRerun = { pack -> execute(if (pack) EditorBar.Action.PACK else EditorBar.Action.RUN) }
        bar = EditorBar(this)
        images = EditorImages(this)
        libraries = EditorLibraries(this)
        documents = DocumentPicker(this, images)
        commands = EditorCommands(this, EditorSearch(this, bar.findPanel), EditorRecovery(this, bar.recoveryPanel))
        problems.onOutputLocation = commands::selectOutput
        suggestions = EditorSuggestions(this, pane, root, { file?.path.orEmpty() }, { revision }, commands::rename)
        workspace = FrameLayout(this).apply { addView(bar.content, FILL, FILL) }
        // DrawerLayout lays out its children at the window origin. Inset the entire drawer.
        editorFrame = FrameLayout(this).apply { addView(documents.wrap(workspace), FILL, FILL) }
        fitContent(editorFrame)
        setContentView(editorFrame)
        pane.setBufferEditListener(::edited)
        // SourcePane's selection listener intentionally ignores moves without a selection.
        caretEvents = pane.subscribeEvent(SelectionChangeEvent::class.java) { _, _ -> bar.position() }
        pane.setCommentAction("切换注释", commands::comment)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        operation("打开工程", failure = {
            MaterialAlertDialogBuilder(this).setTitle("无法打开工程").setMessage(it.summary())
                .setPositiveButton("返回", null).setOnDismissListener { finish() }.show()
        }) {
            val repair = savedInstanceState == null && intent.getBooleanExtra(REPAIR, false)
            val (buffer, warning) = session.attach(filesDir, root, repair, intent.getStringExtra(ROOT_STAMP)).await()
            install(buffer)
            problems.restoreOutput()
            if (repair && !buffer.document.conflict)
                commands.repairConfig(buffer)
            if (warning != null) note("最近记录未更新，原记录已保留")
            if (session.recoveryPending) note("有未处理的冲突副本，请在文件目录菜单中选择「恢复冲突副本」")
        }
    }

    internal fun execute(action: EditorBar.Action) {
        if (busy || document == null || debugger != null) return
        suggestions.clear()
        when (action) {
            EditorBar.Action.BACK -> leave()
            EditorBar.Action.FILES -> documents.browse()
            EditorBar.Action.SAVE -> save()
            EditorBar.Action.COPY -> documents.copy()
            EditorBar.Action.RELOAD -> reload()
            EditorBar.Action.UNDO -> if (pane.canUndo()) pane.undo()
            EditorBar.Action.REDO -> if (pane.canRedo()) pane.redo()
            EditorBar.Action.PREFERENCES -> bar.preferences()
            EditorBar.Action.API -> AndroidApiBrowser(this).fromEditor()
            EditorBar.Action.HELP -> showHelp()
            else -> commands.execute(action)
        }
    }

    internal suspend fun apiIndex() = suggestions.apiIndex()
    internal suspend fun symbolHelpAt(text: String, at: Int) = suggestions.help(text, at)
    internal fun buffer() = binding.capture(requireNotNull(document))

    internal fun installReplacement(next: Buffer, affected: Collection<File>) {
        install(next)
        commands.replaced(affected)
        // An edit confined to another tab can invalidate diagnostics without rebinding this pane.
        pane.applyModuleDiagnostics(next.text, emptyList(), "NeLua 第 %d 行", "%s 没有导出 %s()")
    }
    internal fun saveAllDrafts() = save(all = true)

    private fun refreshTabs(dirty: Boolean) {
        activeDirty = dirty
        val items = session.tabs.map { if (it.selected) it.copy(dirty = dirty) else it }
        bar.tabs(items)
        bar.update(dirty)
        documents.update(items)
    }

    private fun install(next: Buffer, reset: Boolean = false, navigationOnly: Boolean = false) {
        val previous = document?.let(binding::capture)
        val changed = file != next.document.file
        checkpoint?.cancel()
        val viewport = session.viewport?.takeIf {
            previous == null && !next.document.conflict && it.file == next.document.file &&
                it.version == DeckHistory.digest(next.text)
        }
        session.viewport = null
        val reattached = viewport != null
        if (!reattached) {
            val previousRevision = revision
            session.revision++
            val keepOutput = navigationOnly && !next.document.conflict
            if (keepOutput) session.output.followNavigation(previousRevision, revision)
            problems.clear(keepOutput)
        }
        if (changed || reset || previous?.text != next.text) {
            commands.documentChanged()
            commands.hideSearch()
        }
        binding.install(previous, next, session.tabs, reset)
        if (viewport != null && viewport.anchor == next.anchor && viewport.caret == next.caret) {
            pane.post {
                if (!isDestroyed && document === next.document && pane.caretOffset() == viewport.caret)
                    pane.eventHandler.scrollBy((viewport.x - pane.offsetX).toFloat(), (viewport.y - pane.offsetY).toFloat())
            }
        }
        pane.setCheckProject(com.nekolaska.editor.EditorChecks.Project(root, session.drafts), false)
        document = next.document
        file = next.document.file
        refreshBreakpoints()
        refreshTabs(next.dirty)
        draftWarning = false
        if (next.document.conflict) conflict("草稿所依据的文件已变化。当前显示草稿，磁盘文件保持原样。")
        else if (previous == null && next.document.dirty) note("已恢复未保存草稿")
    }

    private fun edited() {
        if (document == null || busy) return
        runMark("edit")
        pane.marks = emptySet()
        session.revision++
        commands.invalidate()
        problems.clear()
        if (!activeDirty) refreshTabs(true) else bar.update(true)
        checkpoint?.cancel()
        checkpoint = lifecycleScope.launch {
            delay(180)
            if (!busy) refreshBreakpoints()
            delay(470)
            if (!busy) remember(buffer())
        }
    }

    private suspend fun remember(current: Buffer, leaving: Boolean = false) {
        val id = revision
        try {
            session.checkpoint(current, leaving).await()
            draftWarning = false
            if (revision == id && document === current.document && activeDirty != current.dirty)
                refreshTabs(current.dirty)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (problem: Exception) {
            if (!draftWarning) note("草稿未写入：${problem.summary()}")
            draftWarning = true
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (::problems.isInitialized) {
            session.output.changed = problems::outputChanged
            problems.returnedToEditor()
        }
    }

    override fun onPause() {
        session.output.leftEditor()
        session.output.changed = null
        super.onPause()
    }

    override fun onStop() {
        closeDebugger()
        checkpoint?.cancel()
        if (document != null && !isFinishing) {
            val state = buffer()
            // The editor may already be stopped behind Runner when Android rotates it.
            session.viewport = EditorSession.Viewport(state.document.file,
                DeckHistory.digest(state.text), state.anchor, state.caret, pane.offsetX, pane.offsetY)
            // Enqueue before teardown. ViewModel work survives a configuration change.
            lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) { remember(state, leaving = true) }
        }
        suggestions.clear()
        super.onStop()
    }

    override fun onDestroy() {
        caretEvents.unsubscribe()
        suggestions.clear()
        binding.close()
        super.onDestroy()
    }

    internal fun current(id: Long) = !isFinishing && !isDestroyed && revision == id

    internal fun projectChanged(source: File, removed: Boolean) {
        if (removed) {
            session.breakpoints.forget(source.relativeTo(root).invariantSeparatorsPath)
            refreshBreakpoints()
        }
        session.revision++
        pane.setCheckProject(com.nekolaska.editor.EditorChecks.Project(root, session.drafts), true)
        suggestions.clear()
        problems.clear()
        commands.projectChanged(source, removed)
        pane.applyModuleDiagnostics(pane.text.toString(), emptyList(), "NeLua 第 %d 行", "%s 没有导出 %s()")
    }

    /** A file command owns the editor until both the worker and the UI have settled. */
    // operation() suppresses edit events and disables the pane. Only apply validated
    // results after it unlocks so undo, dirty markers and draft checkpoints stay in sync.
    internal fun postEdit(id: Long, source: String, apply: () -> Unit) {
        val previous = document
        pane.post {
            if (ready() && current(id) && document === previous && !pane.hasComposingText() &&
                !pane.text.isInBatchEdit && pane.text.toString() == source) apply()
            else if (ready()) note("编辑内容已变化，请重试")
        }
    }

    internal fun operation(title: String, failure: ((Exception) -> Unit)? = null, work: suspend () -> Unit) {
        if (busy || isFinishing || isDestroyed) return
        busy = true
        suggestions.clear()
        pane.isEditable = false
        bar.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try { work() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (problem: Exception) {
                if (document != null && !isDestroyed) refreshTabs(buffer().dirty)
                if (failure != null) failure(problem)
                else if (problem is EditorDocumentConflict && title == "保存") conflict(problem.summary())
                else message("未能完成「$title」", problem.summary())
            } catch (_: StackOverflowError) { message(title, "输入嵌套过深") }
            finally {
                busy = false
                if (!isDestroyed) {
                    pane.isEditable = document != null && debugger == null
                    bar.progress.visibility = View.GONE
                    if (document != null) {
                        images.receive()
                        libraries.receive()
                    }
                }
            }
        }
    }

    private fun save(all: Boolean = false, then: (() -> Unit)? = null) {
        val before = buffer()
        operation(if (all) "全部保存" else "保存") {
            val saved = if (all) session.saveAll(before).await() else session.save(before).await()
            install(saved)
            val id = revision
            if (then == null) note("已保存")
            else pane.post { if (current(id)) then() }
        }
    }

    // A focused Sora consumes Back on key-down to collapse its selection. Route the whole
    // key to the foreground drawer first, just like the gesture callback in leave().
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && debugger != null) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) closeDebugger()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && ::documents.isInitialized && documents.handlesBack()) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) documents.dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun leave() {
        if (debugger != null) return closeDebugger()
        if (documents.dismiss()) return
        if (busy) return
        if (commands.hideSearch()) return
        if (problems.hide()) return
        if (document == null) { finish(); return }
        val before = buffer()
        fun close() = operation("保留编辑位置") {
            session.checkpoint(before, leaving = true).await()
            finish()
        }
        if (!before.dirty && !hasDirtyDependencies) { close(); return }
        val id = revision
        MaterialAlertDialogBuilder(this).setTitle("离开工程")
            .setMessage("保留草稿后，再次打开对应文件时恢复修改。草稿仅保存在 IDE 内。")
            .setPositiveButton("全部保存并退出") { _, _ -> if (current(id)) save(all = true) { finish() } }
            .setNeutralButton("保留草稿") { _, _ -> if (current(id)) close() }
            .setNegativeButton("取消", null).show()
    }

    private fun conflict(detail: String) {
        MaterialAlertDialogBuilder(this).setTitle("文件版本冲突").setMessage(detail)
            .setPositiveButton("另存为") { _, _ -> documents.copy() }
            .setNeutralButton("重新读取") { _, _ -> reload() }
            .setNegativeButton("保留编辑", null).show()
    }

    private fun reload() {
        val original = buffer()
        val id = revision
        fun apply() = operation("重新读取") { install(session.reload(original).await(), reset = true) }
        if (!original.dirty) { apply(); return }
        MaterialAlertDialogBuilder(this).setTitle("放弃未保存的修改？")
            .setMessage("重新读取磁盘版本，并移除此文件的私有草稿。")
            .setPositiveButton("放弃并读取") { _, _ -> if (current(id)) apply() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    internal fun open(target: File, version: String? = null, selected: () -> Unit = {}) {
        if (!ready()) return
        if (target == file) { selected(); return }
        val before = buffer()
        operation("打开文件") {
            install(session.open(before, target, version).await(), navigationOnly = true)
            selected()
        }
    }

    internal fun chooseTheme() {
        if (ready()) IdeTheme.choose(this)
    }

    internal fun closeTab(target: File) {
        if (!ready()) return
        val tab = session.tabs.firstOrNull { it.file == target } ?: return
        if (session.tabs.size == 1) return leave()
        val before = buffer()
        val id = revision
        fun close() = operation("关闭文件") { install(session.close(before, target).await()) }
        if (!(if (tab.selected) before.dirty else tab.dirty)) return close()
        MaterialAlertDialogBuilder(this).setTitle("关闭 ${tab.label}？")
            .setMessage("修改将保留为私有草稿。运行和打包会使用磁盘版本，重新打开文件后可继续编辑。")
            .setPositiveButton("保留草稿并关闭") { _, _ -> if (current(id)) close() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    internal suspend fun create(target: File, copy: Boolean) {
        install(session.create(buffer(), target, copy).await())
    }

    internal fun ready() = document != null && debugger == null && !busy && !isFinishing && !isDestroyed
}
