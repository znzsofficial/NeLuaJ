package com.nekolaska.compiler;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.TreeSet;
import java.util.TreeMap;

/**
 * One cache per D8 instance and option set. No persistent identity: toolchain changes
 * replace the host process/class loader. Entries contain only digests and verified DEX.
 * Callers own all Class buffers, including those supplied by project compilation.
 */
final class DexImageCache {
    private static final int MAX_IMAGES = 4;
    private final LinkedHashMap<ByteBuffer, Image> images = new LinkedHashMap<>(8, 0.75f, true);
    private int retained;

    record Image(byte[] bytes, Set<String> synthetics, boolean reused) {
        Image(byte[] bytes) { this(bytes, Collections.emptySet(), false); }
        Image(byte[] bytes, Set<String> synthetics) {
            this(bytes, Collections.unmodifiableSet(new TreeSet<>(synthetics)), false);
        }
        Image copy(boolean hit) { return new Image(bytes.clone(), synthetics, hit); }
    }

    @FunctionalInterface interface Emitter<E extends Exception> {
        /** Returns only after the entire single-DEX output and its descriptor inventory pass validation. */
        Image emit(Map<String, byte[]> classes) throws E;
    }

    <E extends Exception> Image compile(Map<String, byte[]> classes, int minApi, boolean disableDesugaring,
                                        HybridBudget budget, Emitter<E> emitter) throws E {
        budget.check();
        if (classes.isEmpty()) throw new IllegalArgumentException("No classes");
        // Canonicalize both input order and identity, including all Java and Lua classes.
        var sorted = new TreeMap<>(classes);
        var key = key(sorted, minApi, disableDesugaring, budget);
        budget.check();
        Image hit;
        synchronized (images) { hit = images.get(key); }
        if (hit != null) {
            Image copy = hit.copy(true);
            budget.check();
            return copy;
        }
        Image emitted = emitter.emit(sorted);
        byte[] bytes = emitted.bytes();
        budget.check();
        HybridBudget.checkDexSize(bytes.length);
        Image copy = emitted.copy(false);
        budget.check();
        synchronized (images) {
            Image previous = images.remove(key);
            if (previous != null) retained -= previous.bytes().length;
            var oldest = images.values().iterator();
            while (images.size() >= MAX_IMAGES || retained + bytes.length > HybridBudget.DEX_BYTES) {
                retained -= oldest.next().bytes().length;
                oldest.remove();
            }
            images.put(key, copy);
            retained += bytes.length;
        }
        return emitted;
    }

    private static ByteBuffer key(Map<String, byte[]> sorted, int minApi, boolean disableDesugaring,
                                  HybridBudget budget) {
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        var fields = ByteBuffer.allocate(8);
        hash.update(fields.putInt(0, minApi).putInt(4, sorted.size()).array());
        hash.update((byte) (disableDesugaring ? 1 : 0));
        for (var entry : sorted.entrySet()) {
            budget.check();
            String descriptor = entry.getKey();
            byte[] bytes = entry.getValue();
            hash.update(fields.putInt(0, descriptor.length()).putInt(4, bytes.length).array());
            for (int i = 0; i < descriptor.length(); i++) {
                char c = descriptor.charAt(i);
                hash.update((byte) (c >>> 8));
                hash.update((byte) c);
            }
            hash.update(bytes);
        }
        return ByteBuffer.wrap(hash.digest()).asReadOnlyBuffer();
    }
}
