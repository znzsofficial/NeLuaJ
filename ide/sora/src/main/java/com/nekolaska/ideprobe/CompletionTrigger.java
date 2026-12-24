package com.nekolaska.ideprobe;

/** One input gesture. IME commits can finish without another content event. */
final class CompletionTrigger {
    private int end = -1;
    private int insidePair = -1;
    private int attempts;
    private boolean automatic = true;
    private boolean explicit;
    private int minimum = 2;

    void configuration(boolean enabled) {
        reset();
        minimum = enabled ? 1 : 2;
    }

    boolean accepts(int caret) { return caret >= minimum; }
    private boolean dispatched;

    void reset() {
        end = insidePair = -1;
        dispatched = false;
        explicit = false;
    }

    void automatic(boolean enabled) {
        automatic = enabled;
        reset();
    }

    void manual(int caret) {
        reset();
        explicit = true;
        end = caret;
        attempts = 0;
    }

    boolean explicit(int caret) { return explicit && pending(caret); }

    void inserted(int offset, int units) {
        reset();
        if (automatic && units > 0 && units <= 80) {
            end = offset;
            attempts = 0;
        }
    }

    void inserted(int offset, CharSequence text) {
        inserted(offset, text.length());
        if (!accepts(end)) return;
        if (text.length() == 2 && (text.charAt(0) == '(' && text.charAt(1) == ')' ||
                minimum == 1 && text.charAt(0) == '{' && text.charAt(1) == '}'))
            insidePair = offset - 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n' || text.charAt(i) == '\r') {
                reset();
                return;
            }
        }
    }

    void deleted(CharSequence remaining, int start, CharSequence removed) {
        reset();
        if (!accepts(start) || start > remaining.length() || removed.length() < 1 || removed.length() > 2
                || Character.codePointCount(removed, 0, removed.length()) != 1
                || removed.charAt(0) == '\n' || removed.charAt(0) == '\r') return;
        char before = remaining.charAt(start - 1);
        if (Character.isJavaIdentifierPart(before) || ".:(,".indexOf(before) >= 0 ||
                minimum == 1 && before == '{') inserted(start, 1);
    }

    void selection(int caret, boolean selected, boolean tapped) {
        if (selected || tapped) reset();
        else if (accepts(insidePair) && caret == insidePair) inserted(caret, 1);
        else if (caret != end) reset();
    }

    boolean pending(int caret) { return accepts(end) && caret == end; }

    // Keep the gesture valid through async validation, but never let a duplicate
    // selection notification start a second query that cancels the accepted edit.
    boolean requested(int caret) { return dispatched && pending(caret); }

    void dispatched() { dispatched = true; }

    boolean deferWhileComposing(int caret) {
        if (!requested(caret)) return false;
        dispatched = false;
        return true;
    }

    // Check only cheap view state. Never finish composing text or poll indefinitely.
    int nextCommitDelay() {
        if (!accepts(end) || attempts >= 8) return 0;
        return Math.min(240, 60 + 40 * attempts++);
    }
}
