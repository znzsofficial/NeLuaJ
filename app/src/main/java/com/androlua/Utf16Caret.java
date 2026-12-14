package com.androlua;

/** Snap an offset inside a surrogate pair in the direction of travel. */
final class Utf16Caret {
    private Utf16Caret() {}

    static int boundary(CharSequence text, int offset, boolean forward) {
        if (offset > 0 && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset))) {
            return offset + (forward ? 1 : -1);
        }
        return offset;
    }
}
