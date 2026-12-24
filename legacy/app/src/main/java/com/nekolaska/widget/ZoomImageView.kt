package com.nekolaska.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.pow

/** IDE image preview. The existing image loader owns decoding, caching and request cancellation. */
class ZoomImageView(context: Context) : ImageView(context) {
    private val viewport = ImageViewport()
    private val transform = Matrix()
    private var animation: ValueAnimator? = null
    private var ready = false
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var x = 0f
        private var y = 0f
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            x = detector.focusX
            y = detector.focusY
            return ready
        }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            viewport.transform(detector.scaleFactor, x, y, detector.focusX - x, detector.focusY - y)
            x = detector.focusX
            y = detector.focusY
            display()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent) = hasOnClickListeners() && performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            toggle(e.x, e.y)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (e2.pointerCount != 1 || pinch.isInProgress || viewport.zoom <= 1f) return false
            viewport.transform(1f, 0f, 0f, -distanceX, -distanceY)
            display()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
        isFocusable = true
    }

    override fun setImageDrawable(drawable: Drawable?) {
        val changed = drawable !== this.drawable
        super.setImageDrawable(drawable)
        // ImageView may call this override from its constructor.
        if (changed && width > 0 && height > 0) resize(true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resize(false)
    }

    private fun resize(reset: Boolean) {
        animation?.cancel()
        val iw = drawable?.intrinsicWidth ?: 0
        val ih = drawable?.intrinsicHeight ?: 0
        ready = minOf(iw, ih, width, height) > 0
        if (!ready) return
        viewport.resize(width, height, iw, ih, reset)
        display()
    }

    private fun display() {
        transform.setScale(viewport.scale, viewport.scale)
        transform.postTranslate(viewport.x, viewport.y)
        imageMatrix = transform
    }

    private fun toggle(x: Float, y: Float) {
        animation?.cancel()
        val target = if (viewport.zoom > 1.01f) 1f else 3f
        if (!ValueAnimator.areAnimatorsEnabled()) {
            viewport.transform(target / viewport.zoom, x, y)
            display()
            return
        }
        animation = ValueAnimator.ofFloat(viewport.zoom, target).apply {
            duration = 180
            addUpdateListener {
                viewport.transform((it.animatedValue as Float) / viewport.zoom, x, y)
                display()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!ready || !isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                animation?.cancel()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        pinch.onTouchEvent(event)
        taps.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean {
        if (super.performClick()) return true
        if (!ready) return false
        toggle(width / 2f, height / 2f)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (ready && event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (delta != 0f) {
                animation?.cancel()
                viewport.transform(1.25f.pow(delta.coerceIn(-8f, 8f)), event.x, event.y)
                display()
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        animation = null
        super.onDetachedFromWindow()
    }
}
