package com.nekolaska.modules;

import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.io.*;
import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ModuleBundleTest {
    private static final String GENERATED = "Chunk_0123456789abcdef0123456789abcdef_Dynamic";

    @Test public void hybridRequiresLinkToCurrentStateAndKeepPackageCache() throws Exception {
        byte[] main = LuaPlatform.compileToChunk("return require 'lib'", false);
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(switch (path) {
            case "modules.list" -> ("main.lua\nlib/init.lua\t" + GENERATED).getBytes(UTF_8);
            case "main.luac" -> main;
            default -> throw new AssertionError(path);
        }));
        for (int seed : new int[]{11, 22}) {
            Globals g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                LuaError error = assertThrows(LuaError.class, () -> g.execute("fail=true; return require 'lib'"));
                assertTrue(error.getMessage(), error.getMessage().contains("module failed"));
                assertEquals(1, g.get("attempts").tolong());
                var result = g.execute("fail=false; seed=" + seed + "; return require 'lib'");
                assertEquals(seed, result.arg1().tolong());
                assertEquals("lib/init.lua", result.arg(2).toJavaString());
                assertEquals(seed, g.execute("seed=0; return require 'main'").arg1().tolong());
                assertEquals(2, g.get("attempts").tolong()); // One explicit retry, then a cache hit.
            } finally { g.close(); }
        }
    }

    @Test public void hybridNeverSearchesForArbitraryClassesOrFallbackBytecode() {
        String entry = "main.lua\t" + GENERATED;
        for (String inventory : new String[]{"main.lua\tjava.lang.System", entry + "\t", entry.replace("ab", "AB"),
                entry + "\nother.lua\t" + GENERATED, entry + "\nmain/init.lua", entry.replace('0', '1')}) {
            assertThrows(IOException.class, () -> ModuleBundle.packaged(path -> {
                assertEquals("modules.list", path);
                return new ByteArrayInputStream(inventory.getBytes(UTF_8));
            }));
        }
        ModuleBundle.Assets never = path -> { throw new AssertionError(path); };
        assertThrows(IOException.class, () -> ModuleBundle.compiled(never, entry));
        assertThrows(IOException.class, () -> new ModuleBundle(never, entry));
    }

    @Test public void packagedModulesRequireAValidInventory() throws Exception {
        byte[] chunk = LuaPlatform.compileToChunk("return 4", false);
        for (String inventory : new String[]{"", "lib.lua\n", "../main.lua\n", "a".repeat(241),
                "main.lua\nmain/init.lua\n", "main.lua\n\n"}) {
            assertThrows(IOException.class, () -> ModuleBundle.packaged(path -> new ByteArrayInputStream(
                    path.equals("modules.list") ? inventory.getBytes(UTF_8) : chunk)));
        }
        ModuleBundle.packaged(path -> new ByteArrayInputStream(switch (path) {
            case "modules.list" -> "main.lua\nstudy/deck.lua\n".getBytes(UTF_8);
            case "main.luac", "study/deck.luac" -> chunk;
            default -> throw new AssertionError(path);
        }));
    }

    @Test public void bundledBytecodeUsesLogicalSourceNamesAndNeverFallsBackToText() throws Exception {
        byte[] bytes = LuaPlatform.compileToChunk("return 19", false);
        ModuleBundle compiled = ModuleBundle.compiled(p -> {
            assertEquals("study/deck.luac", p);
            return new ByteArrayInputStream(bytes);
        }, "study/deck.lua");
        Globals g = LuaPlatform.bareGlobals();
        try {
            compiled.install(g);
            var result = g.execute("return require 'study.deck'");
            assertEquals(19, result.arg1().tolong());
            assertEquals("study/deck.lua", result.arg(2).toJavaString());
        } finally { g.close(); }
        assertThrows(IOException.class, () -> ModuleBundle.compiled(
                p -> new ByteArrayInputStream("return 10".getBytes(UTF_8)), "study.lua"));
    }

    private ModuleBundle bundle(Map<String,String> files) throws IOException {
        return new ModuleBundle(p -> new ByteArrayInputStream(files.get(p).getBytes(UTF_8)),
                files.keySet().toArray(String[]::new));
    }

    @Test public void cacheBelongsToStateAndPreservesLoaderData() throws Exception {
        var bundle = bundle(Map.of("lib/cards/init.lua", "local name, path = ...; return {name, path}"));
        for (int i = 0; i < 2; i++) {
            Globals g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                var values = g.execute("""
                        local t, path = require 'lib.cards'
                        local first = t[1]
                        t[1] = 'changed'
                        return first, t[2], path, require('lib.cards')[1], package.searchpath
                        """);
                assertEquals("lib.cards", values.arg1().toJavaString());
                assertEquals("lib/cards/init.lua", values.arg(2).toJavaString());
                assertEquals("lib/cards/init.lua", values.arg(3).toJavaString());
                assertEquals("changed", values.arg(4).toJavaString());
                assertTrue(values.arg(5).isnil());
            } finally { g.close(); }
        }
    }

    @Test public void loopAndMissingSourceDoNotPoisonCache() throws Exception {
        var bundle = bundle(Map.of("a.lua", "if retry then return 42 end return require 'b'",
                "b.lua", "return require 'a'"));
        Globals g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            assertThrows(LuaError.class, () -> g.execute("return require 'a'"));
            assertThrows(LuaError.class, () -> g.execute("return require '../a'"));
            assertEquals(42, g.execute("retry=true; return require 'a'").arg1().tolong());
        } finally { g.close(); }
    }

    @Test public void rejectsUnboundedInvalidAndAmbiguousInputs() {
        for (String path : new String[]{"../a.lua", "/a.lua", "a//b.lua", "x.luac", "x\\a.lua"})
            assertThrows(IOException.class, () -> new ModuleBundle(p -> {throw new AssertionError();}, path));
        assertThrows(IOException.class, () -> bundle(Map.of("a.lua", "", "a/init.lua", "")));
        assertThrows(IOException.class, () -> bundle(Map.of("big.lua", "a".repeat(131073))));
        assertThrows(IOException.class, () -> new ModuleBundle(
                p -> new ByteArrayInputStream(new byte[]{(byte) 0xff}), "bad.lua"));
    }
}
