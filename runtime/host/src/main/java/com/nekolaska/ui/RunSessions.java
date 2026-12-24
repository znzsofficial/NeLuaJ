package com.nekolaska.ui;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Each page pins the image it opened. Only configuration changes can leave a
 * temporarily ownerless image, and delayed callbacks never retain the image. */
final class RunSessions<P> {
    private static final int MAX_RECREATING = 2;
    private final Map<String, P> projects = new HashMap<>();
    private final Map<String, Integer> owners = new HashMap<>();
    private final LinkedHashMap<String, Object> recreating = new LinkedHashMap<>();
    private final Consumer<Runnable> later;
    private final Consumer<P> dispose;

    RunSessions(Consumer<Runnable> later) { this(later, ignored -> {}); }
    RunSessions(Consumer<Runnable> later, Consumer<P> dispose) {
        this.later = later;
        this.dispose = dispose;
    }

    synchronized void start(String id, P project) {
        if (projects.putIfAbsent(id, project) != null) throw new IllegalStateException("Duplicate session");
        owners.put(id, 1);
    }

    synchronized P acquire(String id) throws IOException {
        P project = tryAcquire(id);
        if (project == null) throw new IOException("Runner session expired");
        return project;
    }

    synchronized P tryAcquire(String id) {
        P project = projects.get(id);
        if (project == null) return null;
        recreating.remove(id);
        owners.merge(id, 1, Integer::sum);
        return project;
    }

    synchronized void release(String id, boolean changingConfiguration) {
        int count = owners.getOrDefault(id, 0);
        if (count == 0) throw new IllegalStateException("Unowned session");
        if (count > 1) {
            owners.put(id, count - 1);
            return;
        }
        owners.remove(id);
        if (!changingConfiguration) {
            dispose.accept(projects.remove(id));
            return;
        }
        if (recreating.size() == MAX_RECREATING) {
            String oldest = recreating.keySet().iterator().next();
            recreating.remove(oldest);
            dispose.accept(projects.remove(oldest));
        }
        Object generation = new Object();
        recreating.put(id, generation);
        try {
            later.accept(() -> expire(id, generation));
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            expire(id, generation);
        }
    }

    private synchronized void expire(String id, Object generation) {
        if (recreating.remove(id, generation)) dispose.accept(projects.remove(id));
    }
}
