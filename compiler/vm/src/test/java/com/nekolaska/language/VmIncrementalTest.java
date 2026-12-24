package com.nekolaska.language;

import org.junit.Test;

import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class VmIncrementalTest {
    private final VmChunkCache cache = new VmChunkCache();
    private final Map<String, byte[]> files = new TreeMap<>(Map.of(
            "main.lua", "return require('lib')".getBytes(UTF_8),
            "lib.lua", "return 1".getBytes(UTF_8)));

    private PhoneBundle.VmBuild build(int hits) throws IOException {
        var result = PhoneBundle.compileVm(files, () -> false, cache);
        assertEquals(hits, result.reused());
        assertEquals(2 - hits, result.compiled());
        var clean = PhoneBundle.compileVm(files, () -> false, new VmChunkCache()).assets();
        assertEquals(clean.keySet(), result.assets().keySet());
        clean.forEach((path, bytes) -> assertArrayEquals(path, bytes, result.assets().get(path)));
        return result;
    }

    @Test public void updatesRollbackAndResourcesAreIndependent() throws Exception {
        var first = build(0);
        first.assets().get("assets/main.luac")[0] = 0;
        files.put("nelua.json", "{}".getBytes(UTF_8));
        var warm = build(2);
        assertEquals(0, warm.bindNanos());
        assertEquals(0, warm.emitNanos());
        var before = files.put("lib.lua", "return 42".getBytes(UTF_8));
        build(1);
        files.put("lib.lua", before);
        files.put("nelua.json", "{ \"v\":1 }".getBytes(UTF_8));
        build(2);
    }

    @Test public void warmImportsAreCheckedAgainstCurrentGraph() throws Exception {
        build(0);
        files.put("new.lua", files.remove("lib.lua"));
        var hot = assertThrows(IOException.class, () -> PhoneBundle.compileVm(files, () -> false, cache));
        var cold = assertThrows(IOException.class, () -> PhoneBundle.compileVm(files, () -> false, new VmChunkCache()));
        assertEquals(cold.getMessage(), hot.getMessage());
        assertTrue(hot.getMessage().contains("Missing module lib"));
        files.put("main.lua", "return require('new')".getBytes(UTF_8));
        build(0);
    }

    @Test public void failedAndCancelledBatchesDoNotPublish() throws Exception {
        var main = files.put("main.lua", "local =".getBytes(UTF_8));
        assertThrows(IOException.class, () -> PhoneBundle.compileVm(files, () -> false, cache));
        files.put("main.lua", main);
        var count = new AtomicInteger();
        PhoneBundle.compileVm(files, () -> { count.incrementAndGet(); return false; }, new VmChunkCache());
        assertThrows(CancellationException.class, () -> PhoneBundle.compileVm(files,
                () -> count.decrementAndGet() == 0, cache));
        build(0);
        assertThrows(CancellationException.class, () -> PhoneBundle.compileVm(files, () -> true, cache));
    }
}
