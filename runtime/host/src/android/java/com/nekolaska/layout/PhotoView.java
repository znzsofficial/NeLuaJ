package com.nekolaska.layout;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** A zoomable image with no loader or page ownership of its own. */
public class PhotoView extends ImageView {
    private final PhotoViewport viewport = new PhotoViewport();
    private final Matrix matrix = new Matrix();
    private PhotoViewport.Fit fit = PhotoViewport.Fit.FIT;
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private ValueAnimator animation;
    private boolean ready;

    public PhotoView(Context context) {
        super(context);
        super.setScaleType(ScaleType.MATRIX);
        setClickable(true);
        setFocusable(true);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            float x, y;
            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                x = d.getFocusX();
                y = d.getFocusY();
                return ready;
            }
            @Override public boolean onScale(ScaleGestureDetector d) {
                viewport.move(d.getScaleFactor(), x - getPaddingLeft(), y - getPaddingTop(),
                        d.getFocusX() - x, d.getFocusY() - y);
                x = d.getFocusX();
                y = d.getFocusY();
                display();
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                return isAttachedToWindow() && isEnabled() && hasOnClickListeners() && performClick();
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                toggle(event.getX() - getPaddingLeft(), event.getY() - getPaddingTop());
                return true;
            }
            @Override public boolean onScroll(MotionEvent start, MotionEvent end, float dx, float dy) {
                if (end.getPointerCount() != 1 || pinch.isInProgress()) return false;
                float x = viewport.x, y = viewport.y;
                viewport.move(1, 0, 0, -dx, -dy);
                if (viewport.x == x && viewport.y == y) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    return false;
                }
                display();
                return true;
            }
        });
    }

    @Override public void setScaleType(ScaleType type) {
        fit = switch (type) {
            case CENTER_CROP -> PhotoViewport.Fit.CROP;
            case CENTER -> PhotoViewport.Fit.CENTER;
            default -> PhotoViewport.Fit.FIT;
        };
        super.setScaleType(ScaleType.MATRIX);
        resetZoom();
    }

    @Override public void setImageDrawable(Drawable image) {
        super.setImageDrawable(image);
        resetZoom();
    }

    @Override public void setImageResource(int id) {
        super.setImageResource(id);
        resetZoom();
    }

    public void resetZoom() { resize(true); }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        resize(false);
    }

    private void resize(boolean reset) {
        if (viewport == null) return; // Superclass construction.
        stop();
        Drawable d = getDrawable();
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        ready = w > 0 && h > 0 && d != null && d.getIntrinsicWidth() > 0 && d.getIntrinsicHeight() > 0;
        if (!ready) return;
        viewport.resize(w, h, d.getIntrinsicWidth(), d.getIntrinsicHeight(), fit, reset);
        display();
    }

    private void display() {
        matrix.setScale(viewport.scale(), viewport.scale());
        matrix.postTranslate(viewport.x, viewport.y);
        setImageMatrix(matrix);
    }

    private void toggle(float x, float y) {
        stop();
        float target = viewport.zoom > 1.01f ? 1f : 3f;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            viewport.move(target / viewport.zoom, x, y, 0, 0);
            display();
            return;
        }
        animation = ValueAnimator.ofFloat(viewport.zoom, target);
        animation.setDuration(180);
        animation.addUpdateListener(frame -> {
            viewport.move((float) frame.getAnimatedValue() / viewport.zoom, x, y, 0, 0);
            display();
        });
        animation.start();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!ready || !isEnabled()) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) stop();
        if (getParent() != null && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN))
            getParent().requestDisallowInterceptTouchEvent(event.getPointerCount() > 1 ||
                    viewport.zoom > 1 || fit != PhotoViewport.Fit.FIT);
        pinch.onTouchEvent(event);
        gestures.onTouchEvent(event);
        if (getParent() != null && (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP))
            getParent().requestDisallowInterceptTouchEvent(false);
        return true;
    }

    private void stop() {
        if (animation != null) animation.cancel();
        animation = null;
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }
}
