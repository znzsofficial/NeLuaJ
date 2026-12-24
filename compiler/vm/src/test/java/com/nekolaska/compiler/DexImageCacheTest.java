package com.nekolaska.compiler;

import org.junit.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class DexImageCacheTest {
    private final DexImageCache cache = new DexImageCache();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final HybridBudget budget = new HybridBudget(cancelled::get, () -> 0);
    private final Map<String, byte[]> inputs = new LinkedHashMap<>();

    private DexImageCache.Image build() {
        return cache.compile(inputs, 26, true, budget, classes -> new DexImageCache.Image(new byte[] {1, 2}));
    }

    @Test public void allClassNamesBytesOptionsAndOrderParticipateInCanonicalBuild() {
        inputs.put("Ldemo/Java;", new byte[]{2});
        inputs.put("Lcom/nekolaska/generated/Chunk;", new byte[]{1});
        var cold = cache.compile(inputs, 26, true, budget, sorted -> {
            assertEquals(List.of("Lcom/nekolaska/generated/Chunk;", "Ldemo/Java;"), List.copyOf(sorted.keySet()));
            return new DexImageCache.Image(new byte[]{3});
        });
        assertFalse(cold.reused());
        cold.bytes()[0] = 4;
        inputs.put("Ldemo/Java;", inputs.remove("Ldemo/Java;"));
        var warm = build();
        assertTrue(warm.reused());
        assertArrayEquals(new byte[]{3}, warm.bytes());
        warm.bytes()[0] = 5;
        assertArrayEquals(new byte[]{3}, build().bytes());
        assertFalse(cache.compile(inputs, 27, true, budget, c -> new DexImageCache.Image(new byte[]{6})).reused());
        assertFalse(cache.compile(inputs, 26, false, budget, c -> new DexImageCache.Image(new byte[]{7})).reused());
        inputs.get("Ldemo/Java;")[0]++;
        assertFalse(build().reused());
        inputs.get("Lcom/nekolaska/generated/Chunk;")[0]++;
        assertFalse(build().reused());
        inputs.put("Ldemo/Renamed;", inputs.remove("Ldemo/Java;"));
        assertFalse(build().reused());
        inputs.remove("Ldemo/Renamed;");
        assertFalse(build().reused());
    }

    @Test public void failedOversizedAndCancelledOutputsCannotBeReused() {
        inputs.put("Ldemo/Java;", new byte[]{1});
        assertThrows(IOException.class, () -> cache.compile(inputs, 26, true, budget, c -> {
            throw new IOException("descriptor mismatch");
        }));
        assertThrows(IllegalStateException.class, () -> cache.compile(inputs, 26, true, budget,
                c -> new DexImageCache.Image(new byte[HybridBudget.DEX_BYTES + 1])));
        assertThrows(CancellationException.class, () -> cache.compile(inputs, 26, true, budget, c -> {
            cancelled.set(true);
            return new DexImageCache.Image(new byte[]{9});
        }));
        cancelled.set(false);
        assertFalse(build().reused());
        cancelled.set(true);
        assertThrows(CancellationException.class, this::build);
    }

    @Test public void bothLruCountAndTotalByteLimitAreEnforced() {
        for (byte i = 0; i < 4; i++) {
            inputs.put("Ldemo/Java;", new byte[]{i});
            assertFalse(build().reused());
        }
        inputs.put("Ldemo/Java;", new byte[]{0});
        assertTrue(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{4});
        assertFalse(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{0});
        assertTrue(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{1});
        assertFalse(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{5});
        assertFalse(cache.compile(inputs, 26, true, budget, c -> new DexImageCache.Image(new byte[HybridBudget.DEX_BYTES])).reused());
        assertTrue(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{1});
        assertFalse(build().reused());
        inputs.put("Ldemo/Java;", new byte[]{5});
        assertFalse(build().reused());
    }
}
