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
