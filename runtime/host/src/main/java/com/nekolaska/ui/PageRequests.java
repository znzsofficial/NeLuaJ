package com.nekolaska.ui;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** One main-thread result slot per screen for navigation, system dialogs and external activities. */
final class PageRequests<T> {
    enum Kind { CHILD, DOCUMENT, PERMISSION, EXPORT, EXTERNAL }
    private final PageResults<T> results = new PageResults<>();
    private Kind kind;
    private String permission;
    private ChildResult restored;
    private Retention retention;
    private final Predicate<T> active;
    private Launch<T> dispatching, pendingLaunch;
    private boolean closed;

    PageRequests() { this(owner -> true); }
    PageRequests(Predicate<T> active) { this.active = Objects.requireNonNull(active); }

    private record Launch<T>(T owner, AtomicBoolean cancelled) {}

    private boolean released(Launch<T> launch) {
        return launch != null && (launch.cancelled.get() || !active.test(launch.owner));
    }
    private boolean interactive;
    // Only page-owned launch completions enter here, already on the main thread.
    // They retain a slot in the request scope until the callback is consumed.
    private final java.util.ArrayDeque<Runnable> deferred = new java.util.ArrayDeque<>();

    void whenResumed(Runnable action) {
        if (closed) return;
        if (interactive) action.run();
        else deferred.addLast(action);
    }

    void drain(Consumer<Runnable> post) {
        while (interactive && !deferred.isEmpty()) {
            Runnable next = deferred.removeFirst();
            post.accept(() -> whenResumed(next));
        }
    }
    private Consumer<T> delivery;
    private ChildResult arrivedChild;

    // No Java or Lua continuation survives recreation. Keep only the bounded
    // scalar and the same failure reason a live page.open would have received.
    record ChildResult(Object value, String reason) {
        static ChildResult success(Object value) { return new ChildResult(value, null); }
        static ChildResult cancelled() { return new ChildResult(null, "cancelled"); }
        static ChildResult failed() { return new ChildResult(null, "failed"); }

        static ChildResult saved(Object value, String reason) {
            if (reason == null) return success(value); // Includes old scalar-only saved state.
            return switch (reason) {
                case "cancelled" -> cancelled();
                case "failed" -> failed();
                default -> null;
            };
        }
    }

    T completeChild(int code, ChildResult result) {
        Objects.requireNonNull(result);
        if (!matches(Kind.CHILD, code)) return null;
        boolean inherited = results.orphaned();
        T listener = take(Kind.CHILD, code);
        if (inherited) restored = result;
        return listener;
    }

    ChildResult restored() { return restored; }

    boolean interactive() { return interactive; }
    void paused() { interactive = false; }

    // A platform callback can precede resume. Waking Lua in that interval
    // makes a chained request fail as busy, or grants a URI to a dying page.
    // Keep the slot cancellable. Opaque external data stays in this live delivery
    // only; snapshot() persists a bounded child scalar and the request cursor.
    void arrive(Kind type, int code, ChildResult child, Consumer<T> callback) {
        if (!matches(type, code) || delivery != null) return;
        if ((type == Kind.CHILD) != (child != null)) throw new IllegalArgumentException();
        delivery = Objects.requireNonNull(callback);
        arrivedChild = child;
        if (interactive) dispatch();
    }

    private void dispatch() {
        Consumer<T> callback = delivery;
        int code = results.pending();
        boolean inherited = results.orphaned();
        T listener = kind == Kind.CHILD ? completeChild(code, arrivedChild) : take(kind, code);
        if (listener != null || inherited) callback.accept(listener);
    }

    private void discardDelivery() {
        delivery = null;
        arrivedChild = null;
    }

    /** On return Android dispatches the result before resuming the parent.
     * A recreated parent may instead return alone (the child task was lost).
     * Only retire an inherited code, never a request owned by a live page. */
    void resumed() {
        if (closed) return;
        interactive = true;
        if (delivery != null) dispatch();
        else if (kind == Kind.CHILD && results.orphaned())
            completeChild(results.pending(), ChildResult.cancelled());
    }

    ChildResult consumeRestored() {
        ChildResult result = restored;
        restored = null;
        return result;
    }

    /** Registration and release may originate off the UI thread. A cancellation
     * before dispatch must not consume a result, finish a screen or open a dialog. */
    Runnable post(T owner, Consumer<Runnable> queue, Runnable action) {
        var launch = new Launch<>(owner, new AtomicBoolean());
        queue.accept(() -> {
            if (closed || released(launch)) return;
            // Capture this token in begin(), before the platform can synchronously
            // call back. Off-thread release can precede its queued UI cleanup.
            Launch<T> previous = dispatching;
            dispatching = launch;
            try { action.run(); }
            finally { dispatching = previous; }
        });
        return () -> {
            if (launch.cancelled.compareAndSet(false, true)) queue.accept(() -> {
                if (pendingLaunch == launch) cancel(owner);
            });
        };
    }

    int begin(Kind type, T owner, String requested) {
        Objects.requireNonNull(type);
        if (type == Kind.PERMISSION) Objects.requireNonNull(requested);
        if (closed || released(dispatching)) return -1;
        if (released(pendingLaunch)) {
            results.clear();
            pendingLaunch = null;
            discardDelivery();
        }
        int code = results.begin(owner);
        if (code >= 0) {
            pendingLaunch = dispatching;
            kind = type;
            permission = requested;
            // A newer navigation supersedes any unclaimed scalar from an old child.
            if (type == Kind.CHILD) restored = null;
        }
        return code;
    }

    boolean matches(Kind type, int code) {
        return type == kind && results.matches(code);
    }

    /** A detached owner has no right to receive a result or grant page access. */
    T take(Kind type, int code) {
        if (!matches(type, code)) throw new IllegalStateException("Unexpected page result");
        T owner = results.take(code);
        discardDelivery();
        boolean cancelled = released(pendingLaunch);
        pendingLaunch = null;
        return cancelled ? null : owner;
    }

    void cancel(T owner) {
        results.cancel(owner);
        if (results.pending() < 0) {
            pendingLaunch = null;
            discardDelivery();
        }
    }
    void clear() {
        if (closed) return;
        if (retention != null) {
            retention.latest = snapshot();
            retention = null;
        }
        closed = true;
        deferred.clear();
        results.clear();
        discardDelivery();
        interactive = false;
        restored = null;
        kind = null;
        permission = null;
        pendingLaunch = null;
    }
    int next() { return results.next(); }
    // Only a child scalar can reach page.restored. System and external results
    // belong exclusively to their original continuation.
    int childCode() { return kind == Kind.CHILD && !released(pendingLaunch) ? results.pending() : -1; }
    record Snapshot(int next, int child, ChildResult outcome) {}
    // A result can arrive after Android saved the Bundle. Retain only the latest
    // scalar state, never the old Activity, a URI grant, a listener or its queue.
    static final class Retention {
        private Snapshot latest;
        private Retention(Snapshot snapshot) { latest = snapshot; }
    }

    Retention retain() {
        if (retention == null) retention = new Retention(snapshot());
        return retention;
    }

    void restore(Retention state) {
        Snapshot latest = state.latest;
        restore(latest.next(), latest.child(), latest.outcome());
    }
    Snapshot snapshot() {
        int code = childCode();
        if (code >= 0 && arrivedChild != null) return new Snapshot(next(), -1, arrivedChild);
        return new Snapshot(next(), code, restored);
    }
    void restore(int next, int child) { restore(next, child, null); }
    void restore(int next, int child, ChildResult saved) {
        if (closed || !results.restore(next, child)) return;
        kind = Kind.CHILD;
        restored = child == -1 ? saved : null;
    }

    enum Decision { GRANTED, DENIED, CANCELLED }

    private static final String FINE = "android.permission.ACCESS_FINE_LOCATION";
    private static final String COARSE = "android.permission.ACCESS_COARSE_LOCATION";

    static String[] permissionGroup(String permission) {
        return FINE.equals(permission) ? new String[]{FINE, COARSE} : new String[]{permission};
    }

    Decision decision(String[] names, int[] grants, int granted) {
        if (kind != Kind.PERMISSION || results.pending() < 0 || names == null || grants == null ||
                names.length != grants.length || !java.util.Arrays.equals(names, permissionGroup(permission)))
            return Decision.CANCELLED;
        return grants[0] == granted ? Decision.GRANTED : Decision.DENIED;
    }

    private static final Pattern MIME = Pattern.compile(
            "[a-z0-9][a-z0-9!#$&^_.+~-]{0,126}/(?:[*]|[a-z0-9][a-z0-9!#$&^_.+~-]{0,126})");

    static boolean validMime(String type) {
        return type != null && type.length() <= 255 && ("*/*".equals(type) || MIME.matcher(type).matches());
    }
}
