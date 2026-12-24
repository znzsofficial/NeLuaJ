package com.nekolaska.ide

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import com.nekolaska.editor.LayoutPreviewPicker
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.layout.LayoutImages
import com.nekolaska.layout.LayoutPalette
import com.nekolaska.layout.LayoutRenderer
import com.nekolaska.layout.LayoutTheme
import github.znzsofficial.neluaj.R
import java.io.File

/** Only the grid and selection belong to the IDE. The preview has its own configuration. */
internal class LayoutCanvas(
    private val screen: EditorActivity,
    private val onSelect: (Int) -> Unit
) : FrameLayout(screen) {
    private val spacing = screen.dp(12)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = screen.ideColor(R.color.primary)
        alpha = 60
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = screen.ideColor(R.color.primary)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.5f
    }
    private val marker = Paint().apply { color = screen.ideColor(R.color.paper) }
    private val bounds = Rect()
    private var picker: LayoutPreviewPicker? = null
    private var viewport: ScrollView? = null
    private var selected: View? = null
    private var images: LayoutImages? = null
    private var restoreY: Int? = null
    private var closed = false

    init {
        setBackgroundColor(screen.ideColor(R.color.base))
        setWillNotDraw(false)
        isSaveFromParentEnabled = false
    }

    fun render(plan: NeLuaLayoutPreview.Plan, offset: Int): String? {
        if (closed || screen.isFinishing || screen.isDestroyed) return "页面已关闭"
        val root = plan.root ?: return plan.problem ?: "无法预览此布局"
        val model = plan.model ?: return "缺少布局节点"
        val pending = LayoutImages()
        val scroll: ScrollView
        val next: LayoutPreviewPicker
        try {
            val page = NeLuaLayoutPreview.page(screen, plan)
            val content = LayoutRenderer.render(page, root, linkedMapOf(), pending, LayoutTheme(plan.night))
            scroll = content as? ScrollView ?: ScrollView(page).apply {
                isFillViewport = true
                addView(content, FILL, WRAP)
            }
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> invalidate() }
            next = LayoutPreviewPicker(scroll, model, embedded = true) {
                select(it)
                onSelect(it)
            }.apply {
                background = GradientDrawable().apply {
                    setColor(LayoutPalette.of(plan.night).surface())
                    cornerRadius = screen.dp(10).toFloat()
                }
                clipToOutline = true
                elevation = screen.dp(2).toFloat()
            }
            plan.project?.takeIf { it.isNotBlank() }?.let { path ->
                pending.start { NeLuaLayoutPreview.image(File(path), it) }
            }
        } catch (failure: RuntimeException) {
            pending.close()
            return failure.message?.take(300) ?: "无法预览此布局"
        }

        // Keep the old tree and its image requests alive until preparation succeeds.
        if (restoreY == null) restoreY = viewport?.scrollY ?: 0
        images?.close()
        images = pending
        viewport = scroll
        picker = next
        selected = next.viewAt(offset)
        removeAllViews()
        addView(next, LayoutParams(FILL, FILL).apply {
            val inset = screen.dp(16)
            setMargins(inset, inset, inset, inset)
        })
        return null
    }

    fun select(offset: Int) {
        selected = picker?.viewAt(offset)
        if (restoreY == null) reveal()
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        restoreY?.let {
            viewport?.scrollTo(0, it)
            restoreY = null
            reveal()
        }
    }

    private fun reveal() {
        val frame = picker ?: return
        val view = selected ?: return
        view.getDrawingRect(bounds)
        offsetDescendantRectToMyCoords(view, bounds)
        if (bounds.bottom <= frame.top || bounds.top >= frame.bottom)
            viewport?.scrollBy(0, bounds.top - frame.top - spacing)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (x in spacing / 2 until width step spacing)
            for (y in spacing / 2 until height step spacing)
                canvas.drawCircle(x.toFloat(), y.toFloat(), spacing / 14f, grid)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val view = selected ?: return
        if (!view.getLocalVisibleRect(bounds)) return
        offsetDescendantRectToMyCoords(view, bounds)
        val l = bounds.left.toFloat()
        val r = bounds.right.toFloat()
        val t = bounds.top.toFloat()
        val b = bounds.bottom.toFloat()
        canvas.drawRect(l, t, r, b, edge)
        corner(canvas, l, t)
        corner(canvas, r, t)
        corner(canvas, r, b)
        corner(canvas, l, b)
    }

    private fun corner(canvas: Canvas, x: Float, y: Float) {
        val d = edge.strokeWidth * 1.8f
        canvas.drawRect(x - d, y - d, x + d, y + d, marker)
        canvas.drawRect(x - d, y - d, x + d, y + d, edge)
    }

    fun close() {
        closed = true
        images?.close()
        images = null
        picker = null
        viewport = null
        selected = null
        removeAllViews()
    }
}
