package com.androlua;

/**
 * UI-thread connection between a minimap and one editor. All lines are logical
 * source lines, zero-based. A line's center is its index plus one half.
 */
public interface MinimapViewport {
    final class Range {
        public final int first;
        public final int last;
        public final float center;

        /** Both endpoints are inclusive. The center can differ from their midpoint when wrapped. */
        public Range(int first, int last, float center) {
            this.first = first;
            this.last = last;
            this.center = center;
        }
    }

    String readText();
    int getScrollY();
    int getHeight();

    /** Compute from layout geometry without copying the editor text. */
    Range visibleRange(int logicalLineCount);
    void jumpToLine(int line);
    void centerOnLine(float center, int logicalLineCount);

    /** Report scroll position changes and layout changes, including line reflow. */
    void listen(Runnable onScroll, Runnable onLayout);
    void stopListening();
}
