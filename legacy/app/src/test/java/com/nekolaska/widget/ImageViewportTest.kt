package com.nekolaska.widget

import org.junit.Assert.*
import org.junit.Test

class ImageViewportTest {
    @Test fun fitThenZoomAroundFocusAndBoundDrag() {
        val v = ImageViewport()
        v.resize(400, 400, 800, 400)
        assertEquals(0.5f, v.scale, 0f)
        assertEquals(100f, v.y, 0f)
        v.transform(3f, 100f, 200f)
        assertEquals(100f, 200 * v.scale + v.x, 0.001f)
        assertEquals(200f, 200 * v.scale + v.y, 0.001f)
        v.transform(1f, 0f, 0f, -5000f, 5000f)
        assertEquals(-800f, v.x, 0f)
        assertEquals(0f, v.y, 0f)
        v.transform(0.01f, 0f, 0f)
        assertEquals(1f, v.zoom, 0f)
        assertEquals(100f, v.y, 0f)
    }

    @Test fun resizeKeepsFocusAndReplacementResetsEvenAtTheSameSize() {
        val v = ImageViewport()
        v.resize(400, 200, 400, 400)
        v.transform(4f, 200f, 100f, 80f, -40f)
        v.resize(200, 400, 400, 400)
        assertEquals(160f, (100 - v.x) / v.scale, 0.001f)
        assertEquals(220f, (200 - v.y) / v.scale, 0.001f)
        v.transform(100f, 100f, 100f)
        v.transform(Float.NaN, 0f, 0f)
        assertEquals(8f, v.zoom, 0f)
        v.resize(200, 400, 400, 400, true)
        assertEquals(1f, v.zoom, 0f)
        assertEquals(100f, v.y, 0f)
    }
}
