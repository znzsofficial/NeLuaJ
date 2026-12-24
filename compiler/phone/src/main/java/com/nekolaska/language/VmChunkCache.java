package com.nekolaska.language;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Process-local LRU for full APPLICATION VM chunks only. The process fixes the compiler
 * version and emission options. Never share with rewritten companion modules or another
 * dialect. The caller must recheck imports against each new graph and charge bytecode
 * budgets even on a hit. No source buffers, IR trees or runtime values are retained.
 */
final class VmChunkCache {
    private static final VmChunkCache PROCESS = new VmChunkCache();

    static VmChunkCache process() { return PROCESS; }

    private final int maxEntries;
    private final int maxBytes;
    private final LinkedHashMap<Key, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private int retained;

    VmChunkCache() { this(64, 1024 * 1024); }

    VmChunkCache(int maxEntries, int maxBytes) {
        if (maxEntries <= 0 || maxBytes <= 0) throw new IllegalArgumentException("Invalid VM cache budget");
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
    }

    /** Path participates in equality because the chunk contains its source name. */
    static final class Key {
        private final String path;
        private final byte[] digest;

        private Key(String path, byte[] digest) {
            this.path = path;
            this.digest = digest;
        }

        @Override public boolean equals(Object other) {
            return other instanceof Key that && path.equals(that.path) && Arrays.equals(digest, that.digest);
        }

        @Override public int hashCode() { return 31 * path.hashCode() + Arrays.hashCode(digest); }
    }

    static Key key(String path, byte[] source) {
        try {
            return new Key(path, MessageDigest.getInstance("SHA-256").digest(source));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static final class Entry {
        private final byte[] chunk;
        private final Set<String> imports;
        private final int weight;

        private Entry(byte[] chunk, Set<String> imports, int weight) {
            this.chunk = chunk.clone();
            this.imports = Collections.unmodifiableSet(new LinkedHashSet<>(imports));
            this.weight = weight;
        }

        byte[] chunk() { return chunk.clone(); }
        Set<String> imports() { return imports; }
    }

    synchronized Entry get(Key key) { return cache.get(key); }

    void put(Key key, byte[] chunk, Set<String> imports) {
        // Estimate metadata separately from the exact chunk size. The entry cap bounds
        // map/object overhead even for tiny modules. Reject oversize items before copying.
        long weight = chunk.length + 2L * key.path.length() + key.digest.length;
        if (chunk.length == 0 || weight > maxBytes) return;
        for (String name : imports) {
            weight += 64L + 2L * name.length();
            if (weight > maxBytes) return;
        }
        Entry entry = new Entry(chunk, imports, (int) weight);
        synchronized (this) {
            Entry previous = cache.remove(key);
            if (previous != null) retained -= previous.weight;
            var oldest = cache.values().iterator();
            while (cache.size() >= maxEntries || retained > maxBytes - entry.weight) {
                retained -= oldest.next().weight;
                oldest.remove();
            }
            cache.put(key, entry);
            retained += entry.weight;
        }
    }

    synchronized void clear() {
        cache.clear();
        retained = 0;
    }
}
