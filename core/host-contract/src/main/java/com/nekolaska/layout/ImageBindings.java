package com.nekolaska.layout;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Main-lane cache owned by one immutable project render. Never evict a displayed bitmap. */
final class ImageBindings<V, B> {
    static final class Entry<V, B> {
        final String path;
        final Set<V> views = Collections.newSetFromMap(new IdentityHashMap<>());
        B bitmap;
        boolean pending = true;
        int pixels = ImageAsset.MAX_PIXELS;

        Entry(String path) { this.path = path; }
    }

    private final LinkedHashMap<String, Entry<V, B>> cache = new LinkedHashMap<>(16, .75f, true);
    private final IdentityHashMap<V, Entry<V, B>> bindings = new IdentityHashMap<>();

    B bind(V view, String path) {
        return bind(view, path, false);
    }

    // A theme can replace every shared path at once. Check the final set, not
    // a transient union of old and new paths while walking the view tree.
    void bindTheme(Map<V,String> changes, Predicate<V> photo, BiConsumer<V,B> display) {
        if (changes.isEmpty()) return;
        Set<String> active = new HashSet<>();
        for (String path : changes.values()) {
            if (!ImageAsset.valid(path)) throw new IllegalArgumentException("Invalid image path");
            active.add(path);
        }
        bindings.forEach((view, entry) -> {
            if (!changes.containsKey(view)) active.add(entry.path);
        });
        if (active.size() > ImageAsset.MAX_IMAGES)
            throw new IllegalArgumentException("Too many active image paths");
        changes.forEach((view, path) -> {
            Entry<V,B> previous = bindings.get(view);
            if (previous != null && !previous.path.equals(path)) {
                bindings.remove(view);
                detach(view, previous);
            }
        });
        changes.forEach((view, path) -> display.accept(view, bind(view, path, photo.test(view))));
    }

    private void detach(V view, Entry<V,B> previous) {
        previous.views.remove(view);
        if (previous.views.isEmpty() && (previous.bitmap == null || previous.pixels > ImageAsset.MAX_PIXELS ||
                previous.path.startsWith("picked:"))) cache.remove(previous.path);
    }

    B bind(V view, String path, boolean photo) {
        if (!ImageAsset.valid(path) && (path == null || !path.matches("picked:[1-9][0-9]{0,18}")))
            throw new IllegalArgumentException("Invalid image path");
        Entry<V, B> previous = bindings.get(view);
        Entry<V, B> target = cache.get(path);
        if (target == null) {
            if (cache.size() == ImageAsset.MAX_IMAGES) {
                Entry<V, B> victim = null;
                for (Entry<V, B> candidate : cache.values()) {
                    if (candidate.views.isEmpty()) { victim = candidate; break; }
                }
                if (victim == null && previous != null && previous.views.size() == 1) victim = previous;
                if (victim == null) throw new IllegalArgumentException("Too many active image paths");
                cache.remove(victim.path);
            }
            target = new Entry<>(path);
            cache.put(path, target);
        }
        if (previous != null && previous != target) detach(view, previous);
        // Limit large decodes to two active paths. Shared paths keep one sample size.
        if (photo && target.views.isEmpty() && target.bitmap == null) {
            int large = 0;
            for (Entry<V, B> item : cache.values()) if (item.pixels > ImageAsset.MAX_PIXELS) large++;
            if (large < 2) target.pixels = ImageAsset.PHOTO_PIXELS;
        }
        target.views.add(view);
        bindings.put(view, target);
        target.pending = target.bitmap == null;
        return target.bitmap;
    }

    Entry<V, B> next() {
        for (Entry<V, B> item : cache.values()) if (item.pending) return item;
        return null;
    }

    void clear() {
        for (Entry<V, B> item : cache.values()) item.views.clear();
        bindings.clear();
        cache.clear();
    }
}
