package com.nekolaska.ui;

import android.graphics.Canvas;
import android.view.View;
import com.nekolaska.runtime.PageJavaContext;
import java.util.Objects;

/** Runtime ABI for generated View subclasses. The page owns and detaches the proxy. */
public final class ViewFrame {
    @FunctionalInterface
    public interface Painter extends PageJavaContext.SynchronousCallback {
        void draw(View view, Canvas canvas);
    }

    private final Painter painter;
    private boolean drawing;

    public ViewFrame(Painter painter) { this.painter = Objects.requireNonNull(painter, "onDraw"); }

    public void draw(View view, Canvas canvas) {
        if (drawing) return;
        int checkpoint = canvas.save();
        drawing = true;
        try {
            painter.draw(view, canvas);
        } finally {
            drawing = false;
            canvas.restoreToCount(checkpoint);
        }
    }
}
