package com.nekolaska.widget

import kotlin.math.min

/** Image coordinates map to viewport pixels as p * scale + offset. */
internal class ImageViewport {
    var zoom = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var fit = 1f
    val scale get() = fit * zoom
    private var width = 0
    private var height = 0
    private var imageWidth = 0
    private var imageHeight = 0

    fun resize(w: Int, h: Int, iw: Int, ih: Int, reset: Boolean = false) {
        require(minOf(w, h, iw, ih) > 0)
        val replace = reset || iw != imageWidth || ih != imageHeight
        val cx = if (replace) iw / 2f else (width / 2f - x) / scale
        val cy = if (replace) ih / 2f else (height / 2f - y) / scale
        width = w
        height = h
        imageWidth = iw
        imageHeight = ih
        fit = min(w.toFloat() / iw, h.toFloat() / ih)
        if (replace) zoom = 1f
        position(w / 2f - cx * scale, h / 2f - cy * scale)
    }

    fun transform(factor: Float, focusX: Float, focusY: Float, dx: Float = 0f, dy: Float = 0f) {
        if (!factor.isFinite() || factor <= 0 || !focusX.isFinite() || !focusY.isFinite() ||
            !dx.isFinite() || !dy.isFinite()) return
        val previous = zoom
        zoom = (zoom * factor).coerceIn(1f, 8f)
        val ratio = zoom / previous
        position(focusX + (x - focusX) * ratio + dx, focusY + (y - focusY) * ratio + dy)
    }

    private fun position(left: Float, top: Float) {
        fun bound(offset: Float, space: Float) =
            if (space >= 0) space / 2 else offset.coerceIn(space, 0f)
        x = bound(left, width - imageWidth * scale)
        y = bound(top, height - imageHeight * scale)
    }
}
