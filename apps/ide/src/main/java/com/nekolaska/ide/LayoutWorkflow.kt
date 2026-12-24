package com.nekolaska.ide

import android.content.res.Configuration
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.layout.RuntimeProfile
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.ide.EditorBar.Action
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Rotation retains only immutable project data and plain UI state, never Views or the Activity. */
internal class LayoutDraftStore : ViewModel() {
    var active: LayoutDraft? = null
}

internal class LayoutDraft(
    val file: File, val original: String, val overlays: Map<File, String>,
    val syncUi: Boolean, val profile: RuntimeProfile, var session: LayoutSession, var night: Boolean
) {
    var tab = LayoutPanels.Tab.FIELDS
    var expanded = true
    var scroll = 0
    var resourceField: LayoutSpec.Property? = null
    var query = ""
    val pending = linkedMapOf<LayoutSpec.Property, String>()
}

/** Preview, node selection and source edits share a single frozen layout revision. */
internal class LayoutWorkflow(
    private val screen: EditorActivity,
    private val navigation: EditorNavigation,
    private val recovery: EditorRecovery
) {
    private val drafts by lazy { ViewModelProvider(screen)[LayoutDraftStore::class.java] }
    private var firstInstall = true

    fun restore() {
        if (!firstInstall) return
        firstInstall = false
        val draft = drafts.active ?: return
        screen.pane.post {
            if (!screen.ready() || drafts.active !== draft) return@post
            val input = screen.buffer()
            if (input.document.file != draft.file || input.document.conflict || input.text != draft.original) {
                drafts.active = null
                screen.note("源码已变化，未恢复布局预览")
                return@post
            }
            present(screen.revision, input, draft, null)
        }
    }

    fun open(action: Action, selected: Int? = null) {
        val revision = screen.revision
        val input = screen.buffer()
        val configuration = Configuration(screen.resources.configuration)
        val project = screen.root.path
        screen.operation(action.label) {
            val overlays = screen.session.snapshot(input).await()
            val plan = withContext(Dispatchers.IO) {
                NeLuaLayoutPreview.prepare(input.text, project, configuration, overlays)
            }
            if (!screen.current(revision)) return@operation
            if (selected == null) recovery.clear()
            fun locate(offset: Int) {
                if (screen.current(revision))
                    navigation.go(NeLuaRun.Location(input.document.file.path, 1, null, offset))
            }
            fun fail(reason: String) {
                val dialog = MaterialAlertDialogBuilder(screen).setTitle(action.label).setMessage(reason)
                    .setNegativeButton("关闭", null)
                plan.offset?.let { offset ->
                    dialog.setPositiveButton("定位") { _, _ ->
                        if (screen.current(revision)) {
                            locate(offset)
                            recovery.offer(action, plan.line, reason)
                        }
                    }
                }
                dialog.show()
            }
            val model = plan.model ?: return@operation fail(plan.problem ?: "无法读取静态布局")
            fun start(offset: Int?) {
                if (!screen.current(revision)) return
                val node = model.nodes.firstOrNull { it.start == offset }
                    ?: LayoutFields.selected(model.nodes, input.caret, input.anchor) ?: model.nodes.first()
                val draft = LayoutDraft(input.document.file, input.text, overlays, plan.syncUi, plan.profile,
                    LayoutSession(model, node.start), plan.night)
                present(revision, input, draft, plan)
            }
            if (action == Action.LAYOUT) start(selected)
            else NeLuaLayoutPreview.show(screen, plan) { start(it) }?.let(::fail)
        }
    }

    private fun present(revision: Long, input: Buffer, draft: LayoutDraft, plan: NeLuaLayoutPreview.Plan?) {
        val locale = screen.resources.configuration.locales[0]?.toLanguageTag().orEmpty()
        val values = LayoutValues(draft.session.model.catalog, locale)
        drafts.active = draft
        LayoutWorkspace(screen, revision, draft, locale, values,
            closed = { if (drafts.active === draft) drafts.active = null },
            locate = { offset ->
                if (screen.current(revision))
                    navigation.go(NeLuaRun.Location(input.document.file.path, 1, null, offset))
            },
            resource = { ref ->
                if (screen.current(revision)) screen.operation("定位布局资源") {
                    val target = withContext(Dispatchers.IO) { values.target(screen.root, draft.overlays, ref) }
                    if (target == null) screen.note("找不到默认资源，请重新检查资源表")
                    else screen.pane.post { if (screen.current(revision)) navigation.go(target) }
                }
            },
            commit = { apply(revision, input, it) }).show(plan)
    }

    private fun apply(revision: Long, input: Buffer, edit: LayoutEdits.Edit): Boolean {
        val pane = screen.pane
        if (!screen.ready() || !screen.current(revision) || screen.file != input.document.file ||
            pane.text.toString() != input.text) {
            screen.note("源码已变化，请重新打开布局助手")
            return false
        }
        if (pane.hasComposingText() || pane.text.isInBatchEdit) {
            screen.note("请先完成输入，再修改布局")
            return false
        }
        if (input.text.substring(edit.start, edit.end) == edit.text) return true
        // A single Sora replacement retains both surrounding comments and the undo history.
        if (!pane.replaceOffsets(edit.start, edit.end, edit.text)) {
            screen.note("无法应用布局修改，请重新打开布局助手")
            return false
        }
        pane.selectOffsets(edit.caret, edit.caret)
        pane.notifyIMEExternalCursorChange()
        recovery.layoutEdited()
        return true
    }
}
