package com.nekolaska.ui;

import java.util.Objects;

/** Main-thread child request identity. Never recycle a code while an old result could arrive. */
final class PageResults<T> {
    private static final int FIRST = 1031, LAST = 0xffff;
    private int next = FIRST, pending = -1;
    private T owner;
    private boolean initialized;

    int begin(T reply) {
        if (pending != -1 || next > LAST) return -1;
        owner = Objects.requireNonNull(reply);
        initialized = true;
        return pending = next++;
    }

    void cancel(T reply) {
        if (owner == reply && reply != null) clear();
    }

    void clear() {
        owner = null;
        pending = -1;
    }

    boolean matches(int code) { return code >= FIRST && pending == code; }

    T take(int code) {
        if (!matches(code)) throw new IllegalStateException("Unexpected child result");
        T reply = owner;
        clear();
        return reply;
    }

    int next() { return next; }
    int pending() { return pending; }

    boolean orphaned() { return pending != -1 && owner == null; }

    /** A saved cursor may initialize a fresh instance only. Replaying it after a
     * result was consumed would reuse its code and revive its continuation. */
    boolean restore(int nextCode, int pendingCode) {
        if (initialized || nextCode < FIRST || nextCode > LAST + 1) return false;
        initialized = true;
        next = nextCode;
        pending = pendingCode >= FIRST && pendingCode == next - 1 ? pendingCode : -1;
        owner = null;
        return true;
    }
}
