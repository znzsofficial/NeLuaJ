package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class FunctionAotTest {
    private static final class Loader extends ClassLoader implements PhoneBundle.ClassEmitter {
        Loader() { super(FunctionAotTest.class.getClassLoader()); }

        @Override public String emit(String path, CompilerInput.Locals input) {
            assertEquals("main.lua", path);
            var artifact = PhoneClassCompiler.emit(path, input);
            byte[] bytes = artifact.bytecode();
            return defineClass(artifact.binaryName(), bytes, 0, bytes.length).getSimpleName();
        }
    }

    private static Map<String, byte[]> compile(Map<String, byte[]> snapshot, Loader loader) throws IOException {
        var assets = PhoneBundle.compileAuto(snapshot, loader, () -> false,
                AutoClassPolicy::rejection, (path, reason) -> {});
        assertTrue(assets.containsKey("assets/main.luac"));
        assertTrue(new String(assets.get("assets/modules.list"), UTF_8).startsWith("main.lua\t+Chunk_"));
        return assets;
    }

    @Test public void entryKeepsVmLoaderArgumentsAndUsesBothGeneratedFunctions() throws IOException {
        var snapshot = Map.of("main.lua", """
                local name, path = ...
                local function add(a) return a+1 end
                local double = function(a) return a*2 end
                local original = add
                local initial = add(double(20))
                add = double
                return {name, path, original, double, initial, add(21)}
                """.getBytes(UTF_8));
        var loader = new Loader();
        var mixed = compile(snapshot, loader);
        for (var assets : List.of(PhoneBundle.compileDirect(snapshot), mixed)) {
            var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)), loader);
            var g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                var result = g.execute("""
                        local t, path = require('main')
                        local cached, second = require('main')
                        return t[1], t[2], path, cached == t, second, t[3], t[4],
                            t[5], t[6], t[3](10, 20), t[4](10)
                        """);
                assertEquals(11, result.narg());
                assertEquals("main", result.arg(1).checkJavaString());
                assertEquals("main.lua", result.arg(2).checkJavaString());
                assertEquals("main.lua", result.arg(3).checkJavaString());
                assertTrue(result.arg(4).checkboolean());
                assertTrue(result.arg(5).isnil());
                for (int i : new int[]{6, 7})
                    assertEquals(assets == mixed, result.arg(i).checkfunction().getClass().getClassLoader() == loader);
                assertEquals(41, result.arg(8).tolong());
                assertEquals(42, result.arg(9).tolong());
                assertEquals(11, result.arg(10).tolong());
                assertEquals(20, result.arg(11).tolong());
                assertTrue(g.get("__nl_aot:main.lua").isnil());
            } finally { g.close(); }
        }
    }

    @Test public void failedEntryDoesNotLeaveFunctionsOrPoisonModuleCache() throws IOException {
        var loader = new Loader();
        var assets = compile(Map.of("main.lua", """
                local function add(a) return a+1 end
                return add(nil)
                """.getBytes(UTF_8)), loader);
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)), loader);
        var g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            for (int i = 0; i < 2; i++) {
                var error = assertThrows(LuaError.class, () -> g.execute("return require('main')"));
                assertFalse(error.getMessage(), error.getMessage().contains("loop or previous error"));
                assertTrue(g.get("__nl_aot:main.lua").isnil());
            }
        } finally { g.close(); }
    }

    @Test public void ineligibleEntryFunctionsKeepOriginalBytecode() throws IOException {
        for (String source : List.of(
                "local x=1 local function f(a) return a+x end return f",
                "local async function f(a) return a+1 end return f",
                "local function f() return require('main') end return f",
                "local function f(a) while a>0 do a=a-1 end return a end return f")) {
            var snapshot = Map.of("main.lua", source.getBytes(UTF_8));
            var direct = PhoneBundle.compileDirect(snapshot);
            var mixed = PhoneBundle.compileAuto(snapshot, (path, input) -> { throw new AssertionError(source); },
                    () -> false, AutoClassPolicy::rejection, (path, reason) -> {});
            assertEquals(source, direct.keySet(), mixed.keySet());
            direct.forEach((path, bytes) -> assertArrayEquals(source, bytes, mixed.get(path)));
        }
    }
}
