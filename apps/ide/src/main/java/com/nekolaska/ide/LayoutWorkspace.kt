package com.nekolaska.ide

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.LayoutSpec.Property
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.*

/** The pane stays intact behind this workspace. Only Apply may mutate it.
 * Failed/cancelled previews never replace the last valid session or its canvas. */
internal class LayoutWorkspace(
    private val screen: EditorActivity, private val revision: Long,
    private val draft: LayoutDraft, private val locale: String, private val values: LayoutValues,
    private val closed: () -> Unit, private val locate: (Int) -> Unit,
    private val resource: (String) -> Unit, private val commit: (LayoutEdits.Edit) -> Boolean
) {
    private val project = screen.root.path
    private val host = requireNotNull(screen.findViewById<ViewGroup>(android.R.id.content))
    private val editor = requireNotNull(host.getChildAt(0))
    private val root = screen.stack().apply {
        setBackgroundColor(screen.ideColor(R.color.base))
        isFocusableInTouchMode = true
        isClickable = true
    }
    private val canvas = LayoutCanvas(screen) { select(it) }
    private val path = screen.label("", 13, R.color.subtle).oneLine()
    private val modified = screen.label("未应用", 12, R.color.primary, true).apply {
        background = screen.shape(R.color.muted, 8)
        pad(8, 4)
    }
    private val undo = screen.iconButton(R.drawable.ic_undo, "撤销预览修改") { undo() }
    private val applyButton = MaterialButton(screen).apply {
        text = "应用"
        minimumWidth = 0
        pad(14, 0)
        setOnClickListener { applyChanges() }
    }
    private val nightButton = screen.iconButton(R.drawable.ic_pref_sun, "切换预览明暗") {
        if (settled()) preview(night = !draft.night) { it }
    }
    private val bindings: LayoutBindings = LayoutBindings(screen, draft, ::settled, ::jump) { edit ->
        preview { it.edit(edit, it.selected.start) }
    }
    private val panels = LayoutPanels(screen, draft, values, ::select, ::advanced, ::input, bindings,
        { ref -> leave { resource(ref) } }, ::hideKeyboard)
    private var rendering: Job? = null
    private var detached = false
    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (draft.expanded && draft.pending.isEmpty()) panels.expand(false)
            else leave()
        }
    }

    fun show(plan: NeLuaLayoutPreview.Plan?) {
        hideKeyboard()
        val side = screen.dp(48)
        root.place(screen.stack(horizontal = true).apply {
            setBackgroundColor(screen.ideColor(R.color.paper))
            setPaddingRelative(0, 0, screen.dp(10), 0)
            minimumHeight = screen.dp(56)
            place(screen.iconButton(R.drawable.ic_back, "退出布局助手") { leave() }, side, side)
            place(screen.label("布局助手", 20, bold = true).oneLine(), 0, WRAP, 1f)
            place(undo, side, side)
            place(screen.iconButton(R.drawable.ic_editor_code, "定位控件源码") {
                jump(draft.session.selected.start)
            }, side, side)
            place(applyButton, WRAP, side)
        })
        root.place(screen.stack(horizontal = true).apply {
            path.pad(16, 0)
            place(path, 0, WRAP, 1f)
            place(modified, WRAP)
            place(nightButton, side, side)
        })
        root.place(canvas, FILL, 0, 1f)
        panels.attach(root)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                detached = true
                rendering?.cancel()
                panels.close()
                canvas.close()
                back.remove()
            }
        })
        screen.onBackPressedDispatcher.addCallback(screen, back)
        editor.visibility = View.INVISIBLE
        host.addView(root, FILL, FILL)
        root.requestFocus()
        update()
        if (plan == null) preview(after = { if (draft.pending.isNotEmpty()) scheduleInputs() }) { it }
        else canvas.render(plan, draft.session.selected.start)?.let { panels.error(null, it) }
    }

    private fun hideKeyboard() {
        screen.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(screen.pane.windowToken, 0)
        root.requestFocus()
    }

    private fun update() {
        val session = draft.session
        val trail = generateSequence(session.selected) { session.model.nodes.getOrNull(it.parentIndex) }
            .map(LayoutFields::displayType).toList().asReversed() + listOfNotNull(session.selected.id)
        path.text = trail.joinToString("  ›  ")
        modified.visibility = if (session.dirty || draft.pending.isNotEmpty()) View.VISIBLE else View.GONE
        path.ellipsize = android.text.TextUtils.TruncateAt.START
        undo.isEnabled = session.canUndo || draft.pending.isNotEmpty()
        undo.alpha = if (undo.isEnabled) 1f else .36f
        nightButton.contentDescription = if (draft.night) "切换到日间预览" else "切换到夜间预览"
        nightButton.tooltipText = "${draft.profile.id} 底包，${nightButton.contentDescription}"
        nightButton.iconTint = android.content.res.ColorStateList.valueOf(
            screen.ideColor(if (draft.night) R.color.primary else R.color.subtle))
        applyButton.isEnabled = session.dirty && draft.pending.isEmpty() && rendering == null
    }

    private fun live() = !detached && screen.current(revision)

    private fun settled(): Boolean {
        if (!live()) return false
        if (rendering != null) { screen.note("正在更新预览"); return false }
        if (draft.pending.isNotEmpty()) {
            panels.expand(true)
            screen.note("请修正属性，或撤销本次输入")
            return false
        }
        return true
    }

    private fun select(offset: Int) {
        if (!settled()) {
            canvas.select(draft.session.selected.start)
            return
        }
        draft.session = draft.session.select(offset)
        canvas.select(offset)
        hideKeyboard()
        panels.fields()
        update()
    }

    private fun input(field: Property, text: String) {
        if (!live()) return
        draft.pending[field] = text
        scheduleInputs()
    }

    private fun scheduleInputs() {
        val inputs = draft.pending.toMap()
        preview(inline = true) { session ->
            inputs.entries.fold(session) { current, (key, raw) ->
                try { current.edit(key.name, raw) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { throw InvalidField(key, e.summary()) }
            }
        }
    }

    private class InvalidField(val key: Property, detail: String) : IllegalArgumentException(detail)

    private fun resources(night: Boolean) =
        LayoutSpec.Resources(draft.session.model.catalog, locale, night)

    private fun preview(night: Boolean = draft.night, inline: Boolean = false,
                        after: (() -> Unit)? = null, change: (LayoutSession) -> LayoutSession) {
        val before = draft.session
        val config = resources(night)
        rendering?.cancel()
        panels.error(null, null)
        val job = screen.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (inline) delay(160)
                val (next, plan) = withContext(Dispatchers.Default) {
                    val next = change(before)
                    ensureActive()
                    next to NeLuaLayoutPreview.build(next.model, project, config, draft.profile, draft.syncUi)
                }
                if (!live() || draft.session !== before) return@launch
                canvas.render(plan, next.selected.start)?.let { throw IllegalArgumentException(it) }
                draft.session = next
                draft.night = night
                if (inline) draft.pending.clear()
                else if (before !== next) panels.fields()
                after?.invoke()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (live()) panels.error((e as? InvalidField)?.key, e.summary())
            } finally {
                if (rendering === coroutineContext.job) {
                    rendering = null
                    update()
                }
            }
        }
        rendering = job
        update()
        job.start()
    }

    private fun undo() {
        if (draft.pending.isNotEmpty()) {
            rendering?.cancel()
            rendering = null
            draft.pending.clear()
            panels.fields()
            update()
        } else if (settled()) preview { it.undo() }
    }

    private fun advanced() {
        if (!settled()) return
        hideKeyboard()
        val session = draft.session
        val config = resources(draft.night)
        LayoutAssistant(screen, session.model, values, draft.syncUi, ::jump,
            { ref -> leave { resource(ref) } },
            { edit -> NeLuaLayoutPreview.build(session.model.updatedSource(edit), project, config, draft.profile) }
        ) { edit, offset ->
            if (live() && draft.session === session) preview { it.edit(edit, offset) }
        }.show(session.selected.start)
    }

    private fun jump(offset: Int) {
        if (!settled()) return
        if (!draft.session.dirty) leave { locate(offset) }
        else MaterialAlertDialogBuilder(screen).setTitle("应用后定位控件？")
            .setMessage("当前行号基于预览。应用后可在编辑器中一次撤销。")
            .setPositiveButton("应用并定位") { _, _ -> applyChanges(offset) }
            .setNegativeButton("继续编辑", null).show()
    }

    private fun applyChanges(offset: Int? = null) {
        if (!settled()) return
        if (commit(draft.session.mergedEdit())) {
            finish()
            if (offset != null) screen.pane.selectOffsets(offset, offset)
        }
    }

    private fun leave(then: () -> Unit = {}) {
        if (detached) return
        if (!draft.session.dirty && draft.pending.isEmpty() && rendering == null) {
            finish()
            then()
            return
        }
        MaterialAlertDialogBuilder(screen).setTitle("放弃未应用的布局改动？")
            .setMessage("源码保持不变，预览中的修改会丢失。")
            .setNegativeButton("继续编辑", null)
            .setPositiveButton("放弃改动") { _, _ -> finish(); then() }.show()
    }

    private fun finish() {
        hideKeyboard()
        closed()
        editor.visibility = View.VISIBLE
        host.removeView(root)
        screen.pane.requestFocus()
    }
}
