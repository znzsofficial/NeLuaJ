package com.nekolaska.editor

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import com.nekolaska.layout.LayoutRenderer

/** Pick anonymous and disabled nodes too. The renderer adds one scroll wrapper
 * around a root Column. Its rows, list items and internal views are not source nodes. */
internal class LayoutPreviewPicker(content: View, private val model: LayoutEdits.Model,
                                   embedded: Boolean = false, pick: (Int) -> Unit) :
    FrameLayout(content.context) {
    private val viewport = if (embedded) content as ScrollView else null
    private val views = ArrayList<View>()
    fun viewAt(offset: Int): View? = views.getOrNull(model.nodes.indexOfFirst { it.start == offset })
    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val bounds = android.graphics.Rect()
            // Reverse preorder tests the topmost sibling and deepest child first.
            val hit = views.indices.reversed().firstOrNull { index ->
                val view = views[index]
                if (!view.isShown || !view.getLocalVisibleRect(bounds)) return@firstOrNull false
                offsetDescendantRectToMyCoords(view, bounds)
                bounds.contains(e.x.toInt(), e.y.toInt())
            } ?: return false
            pick(model.nodes[hit].start)
            return true
        }
    })

    init {
        fun visit(view: View) {
            val node = model.nodes[views.size]
            val index = views.size
            views.add(view)
            if (view !is android.widget.AdapterView<*>) {
                view.setOnClickListener { pick(model.nodes[index].start) }
            }
            if (node.canContain) {
                val group = view as ViewGroup
                if (node.widget?.textField() == true) visit(LayoutRenderer.fieldInput(group))
                else for (i in 0 until group.childCount) visit(group.getChildAt(i))
            }
        }
        visit(if (content is ScrollView) content.getChildAt(0) else content)
        check(views.size == model.nodes.size)
        if (viewport != null) descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        addView(content)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val handled = gesture.onTouchEvent(event)
        // The embedded designer is a selection surface. Route drags to its single
        // viewport without focusing inputs, toggling controls or zooming photos.
        if (viewport != null) return viewport.onTouchEvent(event) || handled
        if (handled && event.actionMasked == MotionEvent.ACTION_UP) {
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
            } finally { cancel.recycle() }
            return true
        }
        return super.dispatchTouchEvent(event)
    }
}
