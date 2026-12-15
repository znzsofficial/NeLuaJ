package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.language.RunSnapshot;
import java.io.*;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhoneBundleTest {
    @Test public void snapshotMatchesDesktopAndKeepsBinaryAssets() throws IOException {
        var sources = Map.of("main.lua", "local m = require('lib.data')\nreturn function() return m end",
                             "lib/data.lua", "return 42");
        var output = new ByteArrayOutputStream();
        byte[] icon = {0,-1,1};
        RunSnapshot.write(output, sources, Map.of("assets/icon.png", icon, "nelua.json", new byte[]{123,125}));
        var apk = PhoneBundle.compile(RunSnapshot.read(new ByteArrayInputStream(output.toByteArray())));
        var result = ApplicationCompiler.compile(sources);
        assertTrue(result.diagnostics().toString(), result.ok());
        for (var name : sources.keySet())
            assertArrayEquals(result.artifacts().get(name).bytecode(), apk.get("assets/" + name + "c"));
        assertArrayEquals(icon, apk.get("assets/icon.png"));
        assertArrayEquals(new byte[]{123,125}, apk.get("assets/nelua.json"));
        assertEquals("lib/data.lua\nmain.lua\n", new String(apk.get("assets/modules.list")));
        assertFalse(apk.containsKey("assets/main.lua"));
    }

    @Test public void refusesConflictingModulesOrResources() {
        byte[] empty = {};
        assertThrows(IOException.class, () -> PhoneBundle.compile(Map.of(
                "main.lua", empty, "lib.lua", empty, "lib/init.lua", empty)));
        for (String name : new String[]{"assets/modules.list","assets/../x","assets/main.luac","assets/nelua.json"})
            assertThrows(IOException.class, () -> RunSnapshot.write(new ByteArrayOutputStream(),
                    Map.of("main.lua", ""), Map.of(name, empty)));
    }
}
