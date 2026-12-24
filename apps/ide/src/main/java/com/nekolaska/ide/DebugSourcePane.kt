package com.nekolaska.ide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import com.nekolaska.ideprobe.SourcePane
import github.znzsofficial.neluaj.R
import io.github.rosemoe.sora.event.ClickEvent
import io.github.rosemoe.sora.event.EditorMotionEvent

/** Fold chevrons own the side-icon region. Breakpoints use only the line numbers. */
internal class DebugSourcePane(context: Context) : SourcePane(context) {
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.ideColor(R.color.error_ink) }
    var onNumber: (Int) -> Boolean = { false }
    private val linePaint = Paint()
    var executionLine = 0
        set(value) { field = value; invalidate() }
    var inspectedLine = 0
        set(value) { field = value; invalidate() }

    private fun drawLine(canvas: Canvas, number: Int, color: Int) {
        val line = number - 1
        if (line !in 0 until lineCount || isLineFoldedAway(line)) return
        val top = getCharOffsetY(line, 0) - rowHeight
        val bottom = getCharOffsetY(line, text.getColumnCount(line))
        linePaint.color = color
        linePaint.alpha = 34
        canvas.drawRect(0f, top, width.toFloat(), bottom, linePaint)
        linePaint.alpha = 255
        canvas.drawRect(0f, top, 2f * dpUnit, bottom, linePaint)
    }
    var marks: Set<Int> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        setLineNumberMarginLeft(11f * dpUnit)
        subscribeEvent(ClickEvent::class.java) { event, _ ->
            if (event.motionRegion == EditorMotionEvent.REGION_LINE_NUMBER &&
                event.motionBound == EditorMotionEvent.IN_BOUND && !isSelectText &&
                onNumber(event.line + 1)) event.intercept()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (executionLine > 0) drawLine(canvas, executionLine, context.ideColor(R.color.primary))
        if (inspectedLine > 0 && inspectedLine != executionLine)
            drawLine(canvas, inspectedLine, context.ideColor(R.color.subtle))
        if (marks.isEmpty() || !isLineNumberEnabled) return
        val x = 5.5f * dpUnit - if (isLineNumberPinned || isWordwrap) 0f else offsetX.toFloat()
        val first = firstVisibleLine
        val last = lastVisibleLine
        for (number in marks) {
            val line = number - 1
            if (line !in first..last || line >= lineCount || isLineFoldedAway(line)) continue
            canvas.drawCircle(x, getCharOffsetY(line, 0) - rowHeight / 2f, 4f * dpUnit, marker)
        }
    }
}
