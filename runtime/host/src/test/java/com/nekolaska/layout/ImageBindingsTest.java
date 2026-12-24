package com.nekolaska.layout;

import org.junit.Test;
import static org.junit.Assert.*;

public class ImageBindingsTest {
    @Test public void nightSwitchReplacesAllSharedImagesWithoutExceedingTheLiveBudget() {
        var cache = new ImageBindings<Object,String>();
        var changes = new java.util.LinkedHashMap<Object,String>();
        for (int i = 0; i < ImageAsset.MAX_IMAGES; i++) {
            for (int j = 0; j < 2; j++) {
                var view = new Object();
                cache.bind(view, "assets/day/" + i + ".png");
                changes.put(view, "assets/night/" + i + ".png");
            }
        }
        var stale = cache.next();
        Object first = changes.keySet().iterator().next();
        assertThrows(IllegalArgumentException.class, () -> cache.bindTheme(
            java.util.Map.of(first, changes.get(first)), v -> false, (v, b) -> fail()));
        assertTrue(stale.views.contains(first));
        var displayed = new java.util.HashSet<Object>();
        cache.bindTheme(changes, v -> false, (v, b) -> { assertNull(b); displayed.add(v); });
        assertEquals(changes.keySet(), displayed);
        assertTrue(stale.views.isEmpty());
        for (int i = 0; i < ImageAsset.MAX_IMAGES; i++) {
            var next = cache.next();
            assertEquals("assets/night/" + i + ".png", next.path);
            assertEquals(2, next.views.size());
            next.pending = false;
        }
        assertNull(cache.next());
    }

    @Test public void photoResolutionIsBoundedAndPicksCannotBecomeAssetNames() throws Exception {
        var cache = new ImageBindings<Object,String>();
        assertFalse(ImageAsset.valid("picked:1"));
        assertEquals(2, ImageAsset.sample(2048, 2048, ImageAsset.PHOTO_PIXELS));
        assertThrows(java.io.IOException.class, () -> ImageAsset.sample(128, 128, 0));
        assertThrows(java.io.IOException.class, () -> ImageAsset.sample(128, 128, ImageAsset.PHOTO_PIXELS + 1));
        for (int i = 1; i <= 3; i++) {
            cache.bind(new Object(), "picked:" + i, true);
            var item = cache.next();
            assertEquals(i <= 2 ? ImageAsset.PHOTO_PIXELS : ImageAsset.MAX_PIXELS, item.pixels);
            item.pending = false;
            item.bitmap = "decoded";
        }
    }
    @Test public void staleDeliveryCannotReachReboundOrClosedView() {
        var cache = new ImageBindings<Object,String>();
        var a = new Object();
        var b = new Object();
        cache.bind(a, "assets/a.jpg");
        var first = cache.next();
        cache.bind(b, "assets/a.jpg");
        assertSame(first, cache.next());
        cache.bind(a, "assets/b.jpg");
        assertFalse(first.views.contains(a));
        assertTrue(first.views.contains(b));
        cache.bind(b, "assets/b.jpg");
        assertTrue(first.views.isEmpty());
        var second = cache.next();
        assertEquals("assets/b.jpg", second.path);
        assertEquals(2, second.views.size());
        cache.clear();
        assertTrue(second.views.isEmpty());
        assertNull(cache.next());
    }

    @Test public void cacheReusesDecodedResultsAndEvictsInactivePathsOnly() {
        var cache = new ImageBindings<Object,String>();
        var view = new Object();
        cache.bind(view, "assets/0.png");
        cache.next().bitmap = "cached";
        cache.next().pending = false;
        for (int i = 1; i < ImageAsset.MAX_IMAGES; i++) {
            cache.bind(view, "assets/" + i + ".png");
            cache.next().bitmap = "value";
            cache.next().pending = false;
        }
        assertEquals("cached", cache.bind(view, "assets/0.png"));
        assertNull(cache.next());
        cache.bind(new Object(), "assets/new.png");
        assertNull(cache.bind(new Object(), "assets/1.png"));
        assertEquals("cached", cache.bind(view, "assets/0.png"));
    }

    @Test public void budgetFailurePreservesCurrentBindings() {
        var cache = new ImageBindings<Object,String>();
        for (int i = 0; i < ImageAsset.MAX_IMAGES; i++) cache.bind(new Object(), "assets/" + i + ".png");
        var shared = new Object();
        cache.bind(shared, "assets/0.png");
        assertThrows(IllegalArgumentException.class, () -> cache.bind(shared, "assets/extra.png"));
        assertThrows(IllegalArgumentException.class, () -> cache.bind(shared, "assets/../bad.png"));
        assertThrows(IllegalArgumentException.class, () -> cache.bind(shared, "assets/new.png"));
    }

    @Test public void viewportRetainsFocusAndBoundsZoomOnReplacement() {
        var v = new PhotoViewport();
        v.resize(200, 200, 400, 200, PhotoViewport.Fit.FIT, true);
        assertEquals(.5f, v.scale(), 0);
        assertEquals(50, v.y, 0);
        v.move(3, 40, 100, 0, 0);
        assertEquals(-80, v.x, .001);
        assertEquals(-50, v.y, .001);
        v.move(Float.NaN, 100, 100, 0, 0);
        assertEquals(3, v.zoom, 0);
        v.move(99, 0, 0, -9999, 9999);
        assertEquals(8, v.zoom, 0);
        assertEquals(-1400, v.x, .001);
        assertEquals(0, v.y, 0);
        v.resize(200, 200, 400, 200, PhotoViewport.Fit.CROP, true);
        assertEquals(1, v.zoom, 0);
        assertEquals(-100, v.x, 0);
        v.resize(200, 200, 80, 50, PhotoViewport.Fit.CENTER, true);
        assertEquals(60, v.x, 0);
        assertEquals(75, v.y, 0);
    }
}
