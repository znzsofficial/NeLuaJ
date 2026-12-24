package com.nekolaska.ide

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/** Height is a user preference in pixels for this window. IME/split-screen caps are temporary. */
internal class PanelSpace(private val header: Int, private val minimumBody: Int,
                          private val alwaysShowHeader: Boolean = false) {
    var expanded = false
        private set
    val visible get() = expanded || alwaysShowHeader
    private var preferred = 0
    fun expand(open: Boolean) { expanded = open }
    fun drag(height: Int, limit: Int) {
        expanded = height >= header + minimumBody / 2
        if (expanded) preferred = height.coerceAtLeast(header + minimumBody).coerceAtMost(limit)
    }
    fun height(suggested: Int, limit: Int, fitForm: Boolean = false): Int {
        if (!visible) return 0
        val minimum = if (fitForm) maxOf(minimumBody, suggested) else minimumBody
        val desired = if (!expanded) header else maxOf(header + minimum, preferred.takeIf { it > 0 } ?: header + suggested)
        return desired.coerceAtMost(limit)
    }
}

/** Intercept only vertical drags that start in the header. Lists and search fields own all other gestures. */
internal class WorkbenchPanel(context: Context, private val alwaysShowHeader: Boolean,
                              private val change: (Boolean) -> Unit) : LinearLayout(context) {
    constructor(context: Context, change: (Boolean) -> Unit) : this(context, false, change)

    val header = context.dp(if (alwaysShowHeader) 58 else 48)
    private val reserve = context.dp(208)
    private val space = PanelSpace(header, context.dp(100), alwaysShowHeader)
    val expanded get() = space.expanded
    private var suggested = context.dp(152)
    private var fitForm = false
    private var limit = 0
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startY = 0f
    private var startX = 0f
    private var startHeight = 0
    private var armed = false
    private var dragging = false

    init {
        orientation = VERTICAL
        visibility = if (space.visible) VISIBLE else GONE
    }

    fun showBody(open: Boolean, suggestedHeight: Int = suggested, fitForm: Boolean = false) {
        suggested = suggestedHeight
        this.fitForm = fitForm
        if (expanded != open && !dragging && !alwaysShowHeader) (parent as? LinearLayout)?.fadeControls(this)
        space.expand(open)
        visibility = if (space.visible) VISIBLE else GONE
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(heightMeasureSpec)
        // Let search borrow space from the editor while the keyboard is up.
        val body = if (fitForm) suggested else context.dp(104)
        limit = minOf((available - context.dp(56)).coerceAtLeast(0),
            maxOf(header + body, available - reserve))
        val height = space.height(suggested, limit, fitForm)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = event.rawY
                startX = event.rawX
                startHeight = height
                armed = event.y < header
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (armed) {
                val dy = abs(event.rawY - startY)
                val dx = abs(event.rawX - startX)
                if (dx > slop && dx > dy) armed = false
                else if (dy > slop) dragging = true
            }
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val wasOpen = expanded
                space.drag(startHeight + (startY - event.rawY).toInt(), limit)
                if (wasOpen != expanded) change(expanded)
                requestLayout()
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}
