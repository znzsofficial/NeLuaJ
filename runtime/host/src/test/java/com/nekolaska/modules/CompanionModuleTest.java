package com.nekolaska.modules;

import org.junit.Test;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class CompanionModuleTest {
    // Existing fixture returns this state's seed, increments attempts, and can fail deliberately.
    private static final String TARGET = "Chunk_0123456789abcdef0123456789abcdef_Dynamic";
    private static final String SLOT = "__nl_aot:main.lua";

    private static ModuleBundle bundle(String body) throws IOException {
        byte[] data = LuaPlatform.compileToChunk(body, false);
        return ModuleBundle.packaged(path -> new ByteArrayInputStream(switch (path) {
            case "modules.list" -> ("main.lua\t+" + TARGET).getBytes(UTF_8);
            case "main.luac" -> data;
            default -> throw new AssertionError(path);
        }));
    }

    @Test public void bindingsAreLazyPrivateAndPerState() throws IOException {
        var bundle = bundle("""
                local name,path = ...
                local f = _ENV["__nl_aot:main.lua"][1]
                return function(n) return name,path,f(n) end
                """);
        assertFalse(bundle.contains(SLOT));
        for (int value : new int[]{5, 11}) {
            Globals g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                assertTrue(g.get("attempts").isnil());
                g.execute("seed={function(n) return n+" + value + " end}");
                var result = g.execute("local f,path=require('main'); return path,f(2)");
                assertEquals("main.lua", result.arg1().toJavaString());
                assertEquals("main", result.arg(2).toJavaString());
                assertEquals("main.lua", result.arg(3).toJavaString());
                assertEquals(value + 2, result.arg(4).tolong());
                assertTrue(g.get(SLOT).isnil());
                assertEquals(value + 3, g.execute("seed=nil; local f=require('main'); return f(3)").arg(3).tolong());
                assertEquals(1, g.get("attempts").tolong());
            } finally { g.close(); }
        }
    }

    @Test public void failedFactoryAndFailedChunkNeverReplayOrLeak() throws IOException {
        var bundle = bundle("""
                entered = (entered or 0) + 1
                return _ENV["__nl_aot:main.lua"][1]()
                """);
        Globals g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            g.execute("_ENV['__nl_aot:main.lua']='prior'");
            assertThrows(LuaError.class, () -> g.execute("fail=true; return require('main')"));
            assertEquals(1, g.get("attempts").tolong());
            assertThrows(LuaError.class, () -> g.execute("fail=false; seed={}; return require('main')"));
            assertTrue(g.get("entered").isnil());
            assertThrows(LuaError.class, () -> g.execute("seed={function() return missing() end}; return require('main')"));
            assertEquals(1, g.get("entered").tolong());
            assertEquals(3, g.get("attempts").tolong());
            assertEquals("prior", g.get(SLOT).toJavaString());
            assertEquals(7, g.execute("seed={function() return 7 end}; return require('main')").arg1().tolong());
            assertEquals(2, g.get("entered").tolong());
            assertEquals("prior", g.get(SLOT).toJavaString());
        } finally { g.close(); }
    }
}
