package com.nekolaska.layout;

/** Maps image coordinates to the padded content rectangle, with zoom relative to the base fit. */
final class PhotoViewport {
    enum Fit { FIT, CROP, CENTER }
    private int width, height, iw, ih;
    private float base = 1;
    float zoom = 1, x, y;

    float scale() { return base * zoom; }

    void resize(int w, int h, int imageWidth, int imageHeight, Fit fit, boolean reset) {
        boolean replace = reset || iw != imageWidth || ih != imageHeight;
        float cx = replace ? imageWidth / 2f : (width / 2f - x) / scale();
        float cy = replace ? imageHeight / 2f : (height / 2f - y) / scale();
        width = w;
        height = h;
        iw = imageWidth;
        ih = imageHeight;
        float sx = (float) w / iw, sy = (float) h / ih;
        base = switch (fit) {
            case FIT -> Math.min(sx, sy);
            case CROP -> Math.max(sx, sy);
            case CENTER -> 1;
        };
        if (replace) zoom = 1;
        position(w / 2f - cx * scale(), h / 2f - cy * scale());
    }

    void move(float factor, float fx, float fy, float dx, float dy) {
        if (!(factor > 0) || !Float.isFinite(factor) || !Float.isFinite(fx) ||
                !Float.isFinite(fy) || !Float.isFinite(dx) || !Float.isFinite(dy)) return;
        float previous = zoom;
        zoom = Math.max(1, Math.min(8, zoom * factor));
        float ratio = zoom / previous;
        position(fx + (x - fx) * ratio + dx, fy + (y - fy) * ratio + dy);
    }

    private void position(float left, float top) {
        x = bound(left, width - iw * scale());
        y = bound(top, height - ih * scale());
    }

    private static float bound(float offset, float space) {
        return space >= 0 ? space / 2 : Math.min(0, Math.max(space, offset));
    }
}
