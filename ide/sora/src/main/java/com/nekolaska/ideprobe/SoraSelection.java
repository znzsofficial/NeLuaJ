package com.nekolaska.ideprobe;

/** A collapse invalidates any pending class lookup. Further caret moves are silent. */
final class SoraSelection {
    private int left, right, active;

    boolean update(int start, int end, int caret) {
        if (start == end && left == right) return false;
        if (left == start && right == end && active == caret) return false;
        left = start;
        right = end;
        active = caret;
        return true;
    }
}
