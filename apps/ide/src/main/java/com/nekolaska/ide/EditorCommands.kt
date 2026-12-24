package com.nekolaska.ide

import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.*
import com.nekolaska.config.ProjectConfig
import com.nekolaska.ide.EditorBar.Action
import com.nekolaska.ideprobe.SourcePane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.io.File
import java.util.function.Consumer

// Same boot clock as RunPage; never record document contents, paths or identities.
internal fun EditorActivity.runMark(event: String) {
    if (github.znzsofficial.neluaj.BuildConfig.DEBUG &&
        android.util.Log.isLoggable("NeLuaBench", android.util.Log.DEBUG)) {
        android.util.Log.d("NeLuaBench", "$event t=${android.os.SystemClock.elapsedRealtimeNanos()}")
    }
}

/** Commands consume the same source snapshot as the Sora pane. The editor
 * remains responsible for the final edit and never runs a project on preflight. */
internal class EditorCommands(
    private val screen: EditorActivity,
    private val search: EditorSearch,
    private val recovery: EditorRecovery
) {
    private val pane get() = screen.pane
    val navigation = EditorNavigation(screen)
    private val layouts = LayoutWorkflow(screen, navigation, recovery)
    private var artifactOutput: Consumer<String>? = null

    fun invalidate() {
        navigation.edited()
        recovery.edited()
    }
    fun documentChanged() {
        recovery.clear()
        layouts.restore()
    }

    fun replaced(files: Collection<File>) {
        recovery.clear()
        files.forEach(navigation::forget)
    }

    fun projectChanged(source: File, removed: Boolean) {
        recovery.clear()
        if (removed) navigation.forget(source)
    }

    suspend fun repairConfig(buffer: Buffer) {
        if (buffer.document.file != screen.root.resolve("nelua.json")) return
        val id = screen.revision
        val issue = withContext(Dispatchers.Default) { ProjectConfig.diagnose(buffer.text) } ?: return
        if (!screen.current(id)) return
        pane.selectOffsets(issue.start, issue.start)
        recovery.offer(Action.CHECK, issue.line, issue.message)
    }
    fun hideSearch() = search.hide()

    fun execute(action: Action) {
        when (action) {
            Action.OUTPUT -> screen.problems.showOutput()
            Action.RUN -> launch(false)
            Action.PACK -> launch(true)
            Action.CHECK -> check()
            Action.ISSUES -> navigation.problems()
            Action.OUTLINE -> navigation.outline()
            Action.DEFINITION -> navigation.definition()
            Action.REFERENCES -> navigation.references()
            Action.SYMBOL_HELP -> screen.showSymbolHelp()
            Action.COMMENT -> comment()
            Action.HISTORY -> screen.showLocalHistory()
            Action.REDIRECT -> screen.refactorProject()
            Action.IMPORT -> screen.importAtCaret()
            Action.DEPENDENCIES -> screen.manageDependencies()
            Action.RESOURCES -> screen.manageResources()
            Action.RENAME_EXPORT -> screen.renameExport()
            Action.DEBUG -> screen.debugScript()
            Action.DEBUG_PLAIN -> screen.debugScript(project = false)
            Action.SAVE_ALL -> screen.saveAllDrafts()
            Action.RETURN -> navigation.back()
            Action.FIND -> search.show(navigation)
            Action.LAYOUT, Action.PREVIEW -> layouts.open(action)
            Action.CONFIG -> settings()
            Action.JSON_TREE -> screen.openJsonTree()
            Action.FORMAT -> if (screen.file?.extension.equals("json", true)) formatJson()
                else pane.formatLua { screen.note("文件格式或语法不支持安全格式化") }
            else -> error("Unhandled editor action $action")
        }
    }

    private fun formatJson() {
        val id = screen.revision
        val source = screen.buffer().text
        val indent = if (EditorSettings(screen).tabs) "\t" else " ".repeat(pane.tabWidth)
        screen.operation("格式化 JSON") {
            val formatted = try {
                withContext(Dispatchers.Default) { JsonTree.parse(source).formatted(indent) }
            } catch (error: IllegalArgumentException) {
                if (screen.current(id)) screen.note(error.message ?: "请先修复 JSON")
                return@operation
            }
            if (!screen.current(id) || source == formatted) return@operation
            screen.postEdit(id, source) { screen.applyJsonDraft(source, formatted) }
        }
    }

    private fun settings() {
        val file = screen.root.resolve("nelua.json")
        screen.open(file) {
            pane.post {
                if (screen.file != file || screen.isDestroyed) return@post
                val id = screen.revision
                val source = screen.buffer().text
                screen.operation("工程设置") {
                    val form = withContext(Dispatchers.Default) { NeLuaSettings.prepare(source) }
                    if (!screen.current(id)) return@operation
                    if (form.error != null) {
                        form.offset?.let { pane.selectOffsets(it, it) }
                        recovery.offer(Action.CONFIG, form.line ?: 1, form.error)
                    } else {
                        recovery.clear()
                        screen.editConfiguration(source)
                    }
                }
            }
        }
    }

    private fun check() {
        val id = screen.revision
        val input = screen.buffer()
        val root = screen.root
        val file = input.document.file
        screen.operation("工程检查") {
            val overlays = screen.session.snapshot(input).await()
            val snapshot = withContext(Dispatchers.IO) {
                NeLuaProject.snapshot(root, file, input.text, includeAdvice = true,
                    direct = true, overlays = overlays)
            }
            if (!screen.current(id)) return@operation
            // NeLua contracts are linked in the snapshot. They cannot prove a closed export table.
            val members = emptyList<EditorDiagnostics.MissingMember>()
            pane.applyModuleDiagnostics(input.text, members, "NeLua 第 %d 行", "%s 没有导出 %s()")
            val config = snapshot.configIssue
            val source = snapshot.sourceIssue
            val hit = when {
                config != null -> NeLuaRun.Location(root.resolve("nelua.json").path, config.line, config.version, config.offset)
                source != null -> NeLuaRun.Location(source.file.path, source.line, source.version, source.offset)
                else -> null
            }?.withDraft(snapshot.inputs)
            recovery.clear()
            screen.problems.project(snapshot.report, hit, config?.message ?: source?.message, members) { location, message ->
                navigation.go(location) {
                    recovery.offer(Action.CHECK, location.line, message)
                }
            }
        }
    }

    private suspend fun confirmRun(scope: RunScope): Boolean = suspendCancellableCoroutine { result ->
        val dialog = MaterialAlertDialogBuilder(screen).setTitle("运行 ${screen.root.name}？")
            .setMessage("运行会包含未保存的草稿，不会写回工程。工程与 IDE 共享权限，只运行你信任的代码。" +
                scope.details + "\n\n本机将记住此工程。访问范围变化会再次提醒，可在设置中清除记录。")
            .setPositiveButton("信任并运行") { _, _ -> if (result.isActive) result.resume(true) }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (result.isActive) result.resume(false) }.show()
        result.invokeOnCancellation { pane.post { dialog.dismiss() } }
    }

    fun selectOutput(location: NeLuaRun.Location, message: String, error: Boolean) {
        val action = if (screen.session.output.rerunPack == true) Action.PACK else Action.RUN
        navigation.go(location) { if (error) recovery.offer(action, location.line, message) }
    }

    private fun launch(pack: Boolean) {
        val log = screen.session.output
        if (log.launching) return
        if (!pack) screen.runMark("run")
        val id = screen.revision
        val input = screen.buffer()
        val cache = screen.cacheDir.path
        val title = if (pack) "打包 APK" else "运行工程"
        val panel = screen.problems
        artifactOutput = null
        recovery.clear()
        val run = panel.startOutput(pack)
        screen.operation(title, failure = { panel.output(run, it.summary(), error = true) }) {
            var pending: NeLuaRun.Plan? = null
            try {
                if (!pack) screen.runMark("snapshot")
                val overlays = screen.session.snapshot(input).await()
                if (!pack) screen.runMark("overlays")
                val (plan, scope) = withContext(Dispatchers.IO) {
                    require(NeLuaConfig.present(screen.root.path)) { "工程配置已移动，请重新打开工程" }
                    val stamp = if (pack) null else ProjectIdentity.stamp(screen.root)
                    if (!pack) screen.runMark("prepare")
                    val frozen = NeLuaRun.prepareDirect(cache, screen.root.path, input.document.file.path, input.text, pack,
                        overlays, screen.session.identity.runtime).also { pending = it }
                    if (!pack) screen.runMark("prepared")
                    frozen to if (stamp == null || frozen.error != null) null else {
                        require(stamp == ProjectIdentity.stamp(screen.root)) { "工程目录已更换，请重新打开工程" }
                        RunScope(screen.session.identity, stamp,
                            ProjectConfig.parse(requireNotNull(frozen.configBytes) { "工程配置缺失" }),
                            frozen.containsJava, RunReminder.sharedFiles(screen), frozen.libraries)
                    }
                }
                if (!screen.current(id) || !screen.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    panel.output(run, "编辑器已离开前台，未启动")
                    return@operation
                }
                if (plan.error != null) {
                    panel.output(run, plan.error, plan.configLocation ?: plan.sourceLocation, error = true)
                    return@operation
                }
                val reminders = RunReminder(screen)
                val confirm = scope?.takeIf(reminders::needsConfirmation)
                if (confirm != null) screen.runMark("confirm")
                if (confirm != null && (!confirmRun(confirm) || !screen.current(id) ||
                            !screen.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))) {
                    panel.output(run, "已取消运行")
                    return@operation
                }
                val sync = scope?.synchronousUi == true
                if (confirm != null) screen.runMark("confirmed")
                val trusted = scope?.trustedJava == true
                panel.output(run, if (pack) "正在启动内置打包器" else
                    "正在启动内置运行时 · ${if (sync) "原生同步页面" else "协程页面"} · ${plan.runtime.id}")
                val output = if (pack) Consumer<String> { log.append(run, it) } else null
                val events = if (pack) null else log.connect(run, trusted, sync) { entry ->
                    if (log.revision != null) plan.locateSource(entry) else null
                }
                if (!pack) screen.runMark("handoff")
                val started = NeLuaRun.launchDiagnostic(screen, plan, pack, output,
                    appearance = if (pack) IdeTheme.packAppearance(screen) else null, events = events) { error ->
                    if (events != null) events.problem(error, true)
                    else log.append(run, error.message(), plan.locateDiagnostic(error, id, log.revision ?: -1L), error = true)
                }
                if (started) {
                    pending = null
                    if (confirm != null) reminders.remember(confirm)
                    if (pack) artifactOutput = output
                }
                else {
                    log.disconnect()
                    panel.output(run, if (pack) "无法启动内置打包器" else "无法启动内置运行时", error = true)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (log.run == run) {
                    log.disconnect()
                    log.append(run, if (pack) "打包准备已取消" else "运行准备已取消")
                }
                throw cancelled
            } finally { pending?.discard() }
        }
    }

    fun rename(name: String) {
        val before = screen.buffer()
        val id = screen.revision
        Form(screen, "重命名局部变量", "预览", "仅修改当前文件中已确认的引用。", listOf(Input("名称", name))) { form, values ->
            if (!screen.current(id)) { form.close(); return@Form }
            val next = values.single()
            form.busy(true)
            screen.operation("重命名", failure = { form.error(it.summary()) }) {
                val plan = withContext(Dispatchers.Default) {
                    LuaLocalEdits.plan(before.text, before.caret, next)
                }
                if (plan == null) form.error("无法确认所有引用安全，请检查名称或源码")
                else {
                    form.close()
                    MaterialAlertDialogBuilder(screen).setTitle("$name → $next")
                        .setMessage("共 ${plan.lines.size} 处，涉及行号 " +
                            plan.lines.distinct().joinToString(", ", limit = 12))
                        .setPositiveButton("重命名") { _, _ ->
                            if (screen.current(id) && pane.replaceOffsets(plan.start, plan.end, plan.replacement))
                                pane.selectOffsets(plan.caret, plan.caret)
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        }
    }

    fun comment() {
        if (pane.hasComposingText()) return
        val id = screen.revision
        val style = pane.blockCommentStyle()
        val text = pane.text.toString()
        val left = pane.selectionStart
        val right = pane.selectionEnd
        val active = pane.caretOffset()
        val anchor = if (active == left) right else left
        screen.operation("切换注释") {
            val edit = withContext(Dispatchers.Default) { EditorTextTools.comment(text, anchor, active, style) }
            if (!screen.current(id) || pane.hasComposingText() || active != pane.caretOffset() ||
                left != pane.selectionStart || right != pane.selectionEnd) return@operation
            if (edit == null) screen.note("选区内有冲突的注释符")
            else screen.postEdit(id, text) {
                if (left == pane.selectionStart && right == pane.selectionEnd) pane.applyEdit(edit)
            }
        }
    }
}

internal fun SourcePane.applyEdit(edit: EditorTextTools.Edit): Boolean {
    if (replaceOffsets(edit.start, edit.end, edit.replacement)) {
        selectOffsets(edit.anchor, edit.active)
        notifyIMEExternalCursorChange()
        return true
    }
    return false
}
