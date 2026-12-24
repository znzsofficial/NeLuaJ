package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class MixedPreflightTest {
    private static final PhoneBundle.ClassEmitter NEVER = (path, input) -> {
        throw new AssertionError("Unexpected class emission: " + path);
    };

    @Test public void selectedBudgetCountsUtf8BytesAndExcludesVmSource() throws IOException {
        var snapshot = new HashMap<String, byte[]>();
        snapshot.put("main.lua", "return 1".getBytes(UTF_8));
        var paths = List.of("d.lua", "c.lua", "b.lua", "a.lua", "e.lua");
        String prefix = "return 1 --中文";
        byte[] module = (prefix + " ".repeat(128 * 1024 - prefix.getBytes(UTF_8).length)).getBytes(UTF_8);
        for (String path : paths) snapshot.put(path, module);
        snapshot.put("d.lua", java.util.Arrays.copyOf(module, module.length - 8));
        snapshot.put("e.lua", "return 1".getBytes(UTF_8));
        var emitted = new ArrayList<String>();
        var assets = PhoneBundle.compileMixed(snapshot, paths, (path, input) -> {
            emitted.add(path);
            return "Chunk_" + "0".repeat(31) + emitted.size() + "_Dynamic";
        });
        assertEquals(List.of("a.lua", "b.lua", "c.lua", "d.lua", "e.lua"), emitted);
        assertTrue(assets.containsKey("assets/main.luac"));

        snapshot.put("e.lua", "return 1 ".getBytes(UTF_8));
        snapshot.put("main.lua", "return require('missing')".getBytes(UTF_8));
        var failure = assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot, paths, NEVER));
        assertTrue(failure.getMessage(), failure.getMessage().contains("512 KiB"));
        assertThrows(CancellationException.class, () -> PhoneBundle.compileMixed(snapshot, paths, NEVER, () -> true));
    }

    @Test public void lateClassDependencyFailurePreventsFirstClassEmission() {
        var snapshot = Map.of("a.lua", "return 1".getBytes(UTF_8),
                "main.lua", "return require('a')".getBytes(UTF_8),
                "z.lua", "return require('missing')".getBytes(UTF_8));
        var failure = assertThrows(IOException.class, () ->
                PhoneBundle.compileMixed(snapshot, List.of("a.lua", "z.lua"), NEVER));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Missing module missing"));
    }
}
