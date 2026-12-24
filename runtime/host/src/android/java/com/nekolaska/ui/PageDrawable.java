package com.nekolaska.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import com.nekolaska.runtime.PageJavaContext;
import java.util.Objects;

/** The page Java bridge owns the synchronous painter and detaches it on disposal. */
public final class PageDrawable extends Drawable {
    @FunctionalInterface
    public interface Painter extends PageJavaContext.SynchronousCallback {
        void draw(Canvas canvas, int width, int height);
    }

    private final Painter painter;
    private final Paint layer = new Paint();
    private boolean drawing;

    PageDrawable(Painter painter) { this.painter = Objects.requireNonNull(painter); }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (drawing || bounds.isEmpty() || layer.getAlpha() == 0) return;
        int checkpoint = canvas.save();
        drawing = true;
        try {
            if (!canvas.clipRect(bounds)) return;
            int width = bounds.width(), height = bounds.height();
            canvas.translate(bounds.left, bounds.top);
            // Normal handwriting frames need no offscreen surface.
            if (layer.getAlpha() != 255 || layer.getColorFilter() != null)
                canvas.saveLayer(0, 0, width, height, layer);
            painter.draw(canvas, width, height);
        } finally {
            drawing = false;
            canvas.restoreToCount(checkpoint);
        }
    }

    @Override public int getAlpha() { return layer.getAlpha(); }
    @Override public void setAlpha(int alpha) {
        int value = Math.max(0, Math.min(255, alpha));
        if (layer.getAlpha() == value) return;
        layer.setAlpha(value);
        invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return layer.getColorFilter(); }
    @Override public void setColorFilter(ColorFilter filter) {
        if (layer.getColorFilter() == filter) return;
        layer.setColorFilter(filter);
        invalidateSelf();
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
