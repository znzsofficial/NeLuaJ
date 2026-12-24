package com.nekolaska.language;

import com.nekolaska.compiler.AutoClassPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class VmMixedIncrementalTest {
    private static final PhoneBundle.ClassEmitter CLASS = (path, input) -> "Chunk_" + "1".repeat(32) + "_Dynamic";
    private final Map<String,byte[]> files = new HashMap<>(Map.of(
            "main.lua", "return require('api')".getBytes(UTF_8),
            "api.lua", "return require('data')".getBytes(UTF_8),
            "data.lua", "return 42".getBytes(UTF_8)));

    @Before @After public void reset() { VmChunkCache.process().clear(); }

    @Test public void automaticPlanAndDependenciesAlwaysTakePrecedenceOverHits() throws IOException {
        var direct = PhoneBundle.compileVm(files, () -> false);
        var decisions = new HashMap<String,String>();
        var fallback = PhoneBundle.compileAutoBuild(files, CLASS, () -> false,
                input -> input.getSource().contains("42") ? "test VM" : null, decisions::put, null);
        assertEquals(3, fallback.reused());
        assertEquals(0, fallback.compiled());
        assertTrue(decisions.get("api.lua").contains("require"));
        direct.assets().forEach((path, bytes) -> assertArrayEquals(bytes, fallback.assets().get(path)));

        files.put("data.lua", "return 43".getBytes(UTF_8));
        var changed = PhoneBundle.compileAutoBuild(files, CLASS, () -> false,
                input -> input.getSource().contains("43") ? "test VM" : null, decisions::put, null);
        assertEquals(2, changed.reused());
        assertEquals(1, changed.compiled());
        files.remove("data.lua");
        assertThrows(IOException.class, () -> PhoneBundle.compileAutoBuild(files, CLASS, () -> false,
                AutoClassPolicy::rejection, decisions::put, null));
    }

    @Test public void companionChunksCannotLeakAcrossPlans() throws IOException {
        var single = Map.of("main.lua", "local function inc(x) return x+1 end return inc(2)".getBytes(UTF_8));
        var direct = PhoneBundle.compileVm(single, () -> false);
        var split = PhoneBundle.compileAutoBuild(single, CLASS, () -> false,
                AutoClassPolicy::rejection, (path, reason) -> assertTrue(reason.startsWith(PhoneBundle.FUNCTION_DEX)), null);
        assertEquals(0, split.reused());
        String asset = "assets/main.luac";
        assertFalse(java.util.Arrays.equals(direct.assets().get(asset), split.assets().get(asset)));
        assertArrayEquals(direct.assets().get(asset), PhoneBundle.compileDirect(single).get(asset));
    }

    @Test public void probesAndCancelledOrFailedPlansNeverPopulateEntries() throws IOException {
        PhoneBundle.compileAutoBuild(files, CLASS, () -> false, input -> "VM",
                (path, reason) -> {}, new AotProbe("shadow"));
        var cancelled = new AtomicBoolean();
        assertThrows(CancellationException.class, () -> PhoneBundle.compileAutoBuild(files, CLASS,
                cancelled::get, input -> "VM", (path, reason) -> cancelled.set(true), null));
        assertThrows(IOException.class, () -> PhoneBundle.compileMixedBuild(files, List.of("data.lua"),
                (path, input) -> { throw new IOException("failed class"); }, () -> false));
        var cold = PhoneBundle.compileMixedBuild(files, List.of("data.lua"), CLASS, () -> false);
        assertEquals(0, cold.reused());
        assertEquals(2, cold.compiled());
        var warm = PhoneBundle.compileMixedBuild(files, List.of("data.lua"), CLASS, () -> false);
        assertEquals(2, warm.reused());
        assertEquals(0, warm.bindNanos());
        assertFalse(warm.assets().containsKey("assets/data.luac"));
        files.remove("api.lua");
        assertThrows(IOException.class, () -> PhoneBundle.compileMixedBuild(files, List.of("data.lua"), CLASS, () -> false));
    }
}
