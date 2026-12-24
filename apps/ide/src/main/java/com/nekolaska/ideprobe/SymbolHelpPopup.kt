package com.nekolaska.ideprobe

import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewTreeObserver
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.nekolaska.ide.*
import github.znzsofficial.neluaj.R

/** Reuse the completion window's palette, parameter ranges and IME-aware placement. */
internal class SymbolHelpPopup(private val editor: EditorActivity, private val help: SymbolHelp) :
    DefaultLifecycleObserver, ViewTreeObserver.OnPreDrawListener {
    private val pane = editor.pane
    private val style = PopupStyle(pane, pane.colorScheme)
    private val revision = editor.revision
    private val start = pane.selectionStart
    private val end = pane.selectionEnd
    private val popup = PopupWindow(editor)
    private val card = editor.stack()
    private val visible = Rect()
    private val frame = Rect()
    private val location = IntArray(2)
    private var x = 0
    private var y = 0
    private var measuredFor = 0
    private var preferredHeight = 0

    fun show() = with(editor) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !pane.isAttachedToWindow) return@with
        (pane.getTag(R.id.active_symbol_help) as? PopupWindow)?.dismiss()
        pane.cancelCompletion()
        style.apply(card)
        val header = stack(true)
        header.place(label(help.term.ifEmpty { "光标帮助" }, 14, bold = true).oneLine().apply {
            setTextColor(style.foreground)
            pad(10, 0)
        }, 0, WRAP, 1f)
        fun link(title: String, action: () -> Unit) {
            header.place(label(title, 13, bold = true).apply {
                setTextColor(style.primary)
                pad(9, 0)
                gravity = Gravity.CENTER
                ripple()
                setOnClickListener { popup.dismiss(); action() }
            }, WRAP, dp(44))
        }
        link("查手册") { searchGuide(help.term) }
        link("查 API") {
            val browser = AndroidApiBrowser(editor)
            val definition = help.definition
            if (definition != null) browser.showDefinition(definition) else browser.search(help.apiTerm)
        }
        header.place(iconButton(R.drawable.ic_editor_close, "关闭光标帮助") { popup.dismiss() }.apply {
            iconTint = ColorStateList.valueOf(style.muted)
        }, dp(44), dp(44))
        card.place(header)
        val body = stack().apply { pad(10, 4) }
        fun description(value: String) {
            body.place(label(value, 13).apply { setTextColor(style.muted); pad(0, 5) })
        }
        help.excerpt?.let(::description)
        for (row in help.rows) {
            val signature = SpannableString(row.label)
            val active = row.active.orEmpty()
            val at = CompletionLayout.activeStart(row.label, row.index ?: 0, active)
            if (at >= 0) {
                signature.setSpan(ForegroundColorSpan(style.primary), at, at + active.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                signature.setSpan(StyleSpan(Typeface.BOLD), at, at + active.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (row.label != help.term) body.place(label("", 14).apply {
                text = signature
                typeface = Typeface.MONOSPACE
                setTextColor(style.foreground)
                pad(0, 4)
            })
            description(listOfNotNull(row.valueType, row.detail, row.source?.let { "来源：$it" }).joinToString("\n"))
        }
        card.place(ScrollView(editor).apply { addView(body) }, FILL, WRAP, 1f)
        popup.contentView = card
        popup.isFocusable = false
        popup.isOutsideTouchable = true
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
        popup.elevation = dp(7).toFloat()
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        if (!position()) return@with note("可见编辑区域过小，请收起键盘后重试")
        popup.setOnDismissListener {
            lifecycle.removeObserver(this@SymbolHelpPopup)
            if (pane.viewTreeObserver.isAlive) pane.viewTreeObserver.removeOnPreDrawListener(this@SymbolHelpPopup)
            if (pane.getTag(R.id.active_symbol_help) === popup) pane.setTag(R.id.active_symbol_help, null)
        }
        popup.showAtLocation(pane, Gravity.TOP or Gravity.LEFT, x, y)
        pane.setTag(R.id.active_symbol_help, popup)
        pane.viewTreeObserver.addOnPreDrawListener(this@SymbolHelpPopup)
        lifecycle.addObserver(this@SymbolHelpPopup)
    }

    override fun onStop(owner: LifecycleOwner) = popup.dismiss()

    override fun onPreDraw(): Boolean {
        if (!editor.current(revision) || !editor.ready() || pane.selectionStart != start ||
            pane.selectionEnd != end || pane.hasComposingText() || !position()) popup.dismiss()
        return true
    }

    private fun position(): Boolean {
        if (!pane.getLocalVisibleRect(visible)) return false
        pane.getWindowVisibleDisplayFrame(frame)
        pane.getLocationOnScreen(location)
        frame.offset(-location[0], -location[1])
        if (!visible.intersect(frame)) return false
        val width = minOf(style.dp(410), visible.width() - style.dp(8))
        if (width < style.dp(192)) return false
        if (measuredFor != width) {
            card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(style.dp(290), MeasureSpec.AT_MOST))
            measuredFor = width
            preferredHeight = card.measuredHeight
        }
        val cursor = pane.cursor
        val bounds = CompletionLayout.place(visible.left, visible.top, visible.right, visible.bottom,
            pane.getCharOffsetX(cursor.leftLine, cursor.leftColumn).toInt(),
            pane.getCharOffsetY(cursor.leftLine, cursor.leftColumn).toInt(), pane.rowHeight,
            width, preferredHeight, style.dp(6), style.dp(84)) ?: return false
        pane.getLocationInWindow(location)
        if (popup.isShowing && x == location[0] + bounds.x && y == location[1] + bounds.y &&
            width == popup.width && bounds.height == popup.height) return true
        x = location[0] + bounds.x
        y = location[1] + bounds.y
        if (popup.isShowing) popup.update(x, y, width, bounds.height)
        else {
            popup.width = width
            popup.height = bounds.height
        }
        return true
    }
}
