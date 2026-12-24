package com.nekolaska.language;

import org.junit.Test;

import java.util.LinkedHashSet;
import java.util.Set;

import static com.nekolaska.language.VmChunkCache.key;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class VmChunkCacheTest {
    private final byte[] source = "return '你好'\r\n".getBytes(UTF_8);

    @Test public void identityIsExactSourceAndPathAndContentsNeverAlias() {
        var cache = new VmChunkCache();
        var bytes = source.clone();
        var chunk = new byte[] {1, 2};
        var imports = new LinkedHashSet<>(Set.of("lib.dependency"));
        cache.put(key("main.lua", bytes), chunk, imports);
        bytes[0]++;
        chunk[0]++;
        imports.clear();
        assertNull(cache.get(key("main.lua", bytes)));
        assertNull(cache.get(key("main.lua", "return '你好'\n".getBytes(UTF_8))));
        assertNull(cache.get(key("other.lua", source)));
        var hit = cache.get(key("main.lua", source));
        assertEquals(Set.of("lib.dependency"), hit.imports());
        assertThrows(UnsupportedOperationException.class, () -> hit.imports().clear());
        hit.chunk()[0]++;
        assertArrayEquals(new byte[] {1, 2}, cache.get(key("main.lua", source)).chunk());
        cache.clear();
        assertNull(cache.get(key("main.lua", source)));
        assertArrayEquals(new byte[] {1, 2}, hit.chunk());
    }

    @Test public void readsPromoteAndEvictionIsLeastRecentlyUsed() {
        var cache = new VmChunkCache(2, 1000);
        var a = key("a.lua", source);
        var b = key("b.lua", source);
        var c = key("c.lua", source);
        cache.put(a, source, Set.of());
        cache.put(b, source, Set.of());
        assertNotNull(cache.get(a));
        cache.put(c, source, Set.of());
        assertNull(cache.get(b));
        assertNotNull(cache.get(a));
        assertNotNull(cache.get(c));
    }

    @Test public void oversizeBypassesAndReplacementRefundsRetainedBytes() {
        var cache = new VmChunkCache(5, 256);
        var a = key("a.lua", source);
        var b = key("b.lua", source);
        var c = key("c.lua", source);
        cache.put(a, new byte[200], Set.of());
        cache.put(b, new byte[257], Set.of());
        cache.put(c, new byte[1], Set.of("x".repeat(100)));
        assertNotNull(cache.get(a));
        assertNull(cache.get(b));
        assertNull(cache.get(c));
        cache.put(a, new byte[10], Set.of("f"));
        cache.put(b, new byte[50], Set.of());
        assertEquals(10, cache.get(a).chunk().length);
        assertNotNull(cache.get(b));
        cache.put(c, new byte[200], Set.of());
        assertNull(cache.get(a));
        assertNull(cache.get(b));
        assertNotNull(cache.get(c));
    }
}
