package com.nekolaska.ui;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Owner of an editor run's store. Only the serial host queue accesses its values. */
final class RunStorage {
    final String preferences;
    private final Map<String, Object> temporary;
    private static final int MAX_KEYS = 256;
    private static final int MAX_CHARS = 256 * 1024;
    private int chars;

    RunStorage(String scope, String packageName) {
        if (scope == null) {
            // Old callers without an IDE workspace identity cannot recover a persistent
            // store. Do not leave an unreachable preferences file after every run.
            preferences = null;
            temporary = new HashMap<>();
        } else {
            UUID id = UUID.fromString(scope);
            if (!id.toString().equalsIgnoreCase(scope)) throw new IllegalArgumentException("Invalid storage scope");
            // Preserve the previous scoped file name. Never open a package-only store.
            preferences = "run-" + id + "-" +
                    UUID.nameUUIDFromBytes(packageName.getBytes(StandardCharsets.UTF_8));
            temporary = null;
        }
    }

    private static int length(Object value) { return value instanceof String text ? text.length() : 0; }

    Object[] transientRequest(String op, String key, Object value) {
        if (temporary == null) throw new IllegalStateException("Persistent store");
        Object old = temporary.get(key);
        if (op.equals("store.get")) return new Object[]{old};
        if (op.equals("store.remove")) {
            temporary.remove(key);
            chars -= length(old);
        } else if (op.equals("store.put")) {
            int next = chars - length(old) + length(value);
            if (next > MAX_CHARS || (old == null && temporary.size() >= MAX_KEYS))
                return new Object[]{null, "storage"};
            temporary.put(key, value);
            chars = next;
        } else return new Object[]{null, "unknown"};
        return new Object[]{true};
    }
}
