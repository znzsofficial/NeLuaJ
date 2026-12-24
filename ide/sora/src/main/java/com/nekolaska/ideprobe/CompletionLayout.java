package com.nekolaska.ideprobe;

/** Geometry in editor-local pixels. Sora's character Y is the bottom of the visual row. */
final class CompletionLayout {
    final int x, y, height;

    private CompletionLayout(int x, int y, int height) {
        this.x = x;
        this.y = y;
        this.height = height;
    }

    static CompletionLayout place(int left, int top, int right, int bottom, int caretX, int caretY,
                                  int rowHeight, int width, int height, int gap, int minHeight) {
        if (caretX < left || caretX > right || caretY <= top || caretY - rowHeight >= bottom
                || width > right - left) return null;
        int above = caretY - rowHeight - top - gap;
        int below = bottom - caretY - gap;
        boolean flip = below < height && above > below;
        height = Math.min(height, flip ? above : below);
        if (height < minHeight) return null;
        int x = Math.max(left, Math.min(caretX, right - width));
        int y = flip ? caretY - rowHeight - gap - height : caretY + gap;
        return new CompletionLayout(x, y, height);
    }

    // Prefer complete rows. A very short window can show only fragments of two rows.
    static int visibleChoice(int current, int first, int count, boolean clippedTop,
                             boolean clippedBottom, java.util.function.IntPredicate enabled) {
        int start = first + (clippedTop ? 1 : 0);
        int end = first + count - (clippedBottom ? 1 : 0);
        if (current >= start && current < end && enabled.test(current)) return current;
        for (int i = start; i < end; i++) if (enabled.test(i)) return i;
        for (int i = first; i < first + count; i++) if (enabled.test(i)) return i;
        return -1;
    }

    // Overlap one row between pages. Inspect at most one viewport of a lazy result.
    static int pageChoice(int current, int visible, int total, boolean down,
                          java.util.function.IntPredicate enabled) {
        int span = Math.max(1, visible - 1);
        int target = down ? Math.min(total - 1, current + span) : Math.max(0, current - span);
        for (int i = target; i != current; i += down ? -1 : 1)
            if (enabled.test(i)) return i;
        return current;
    }

    // JavaCatalog reports erased types. The same type can occur more than once.
    static int activeStart(String label, int index, String type) {
        int start = label.indexOf('(') + 1;
        if (start == 0 || type.isEmpty() || index < 1) return -1;
        for (int i = 1; i < index; i++) {
            start = label.indexOf(',', start) + 1;
            if (start == 0) return -1;
        }
        while (start < label.length() && label.charAt(start) == ' ') start++;
        int end = start + type.length();
        return end < label.length() && label.startsWith(type, start)
                && (label.charAt(end) == ',' || label.charAt(end) == ')') ? start : -1;
    }
}
