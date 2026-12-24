package com.nekolaska.host;

import com.nekolaska.runtime.PageJavaContext.Event;
import java.util.LinkedHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/** Per-page admission for state changes only. No Lua state access and no blocking for capacity. */
final class PageChanges implements AutoCloseable {
    interface Submit {
        void submit(Supplier<Event> start, Runnable finished);
    }

    private static final class Slot {
        Event pending;
        boolean admitted;
    }

    private final Submit submit;
    private final LinkedHashMap<String, Slot> slots = new LinkedHashMap<>();
    private boolean closed;

    PageChanges(Submit submit) { this.submit = submit; }

    synchronized void offer(Event event) {
        if (closed || event.detached()) return;
        String key = event.latestKey();
        if (!slots.containsKey(key) && slots.size() >= 256) {
            slots.values().removeIf(s -> !s.admitted && s.pending.detached());
            if (slots.size() >= 256) throw new RejectedExecutionException("Change listener limit");
        }
        Slot slot = slots.computeIfAbsent(key, unused -> new Slot());
        boolean waiting = slot.pending != null;
        slot.pending = event;
        if (!slot.admitted && !waiting) drain();
    }

    // Every host completion returns capacity, including cancellation of unrelated jobs.
    synchronized void drain() {
        if (closed) return;
        var iterator = slots.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Slot slot = entry.getValue();
            if (slot.admitted) continue;
            if (slot.pending.detached()) {
                iterator.remove();
                continue;
            }
            String key = entry.getKey();
            try {
                submit.submit(() -> take(slot), () -> finished(key, slot));
                slot.admitted = true;
            } catch (RejectedExecutionException full) {
                return;
            }
        }
    }

    // Resolve at execution, so a queued task sees changes that arrived while waiting.
    private synchronized Event take(Slot slot) {
        Event current = slot.pending;
        slot.pending = null;
        return current;
    }

    private synchronized void finished(String key, Slot slot) {
        slots.remove(key);
        if (!closed && slot.pending != null && !slot.pending.detached()) {
            slot.admitted = false;
            slots.put(key, slot); // Yield to older pending bindings before the next drain.
        }
    }

    @Override public synchronized void close() {
        closed = true;
        slots.clear();
    }
}
