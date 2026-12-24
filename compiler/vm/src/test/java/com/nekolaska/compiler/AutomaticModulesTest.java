package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class AutomaticModulesTest {
    @Test public void compiledPageHooksUseTheActualOwnerEnvironment() throws IOException {
        var assets = PhoneBundle.compileDirect(Map.of("main.lua", """
                local events = ''
                function onResume() events = events .. 'R' end
                function onPause() events = events .. 'P' end
                function onDestroy() print(events .. 'D') end
                """.getBytes(UTF_8)));
        var modules = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)));
        var log = new StringBuilder();
        try (var page = new com.nekolaska.host.OwnerLuaPage(g -> {
            modules.install(g);
            g.set("print", new org.luajvm.core.LuaFunction() {
                @Override public org.luajvm.core.Varargs call(org.luajvm.core.Varargs args) {
                    log.append(args.arg1().toJavaString());
                    return NONE;
                }
            });
        }, () -> {})) {
            page.startModule("main");
            page.resume();
            page.pause();
            page.resume();
        }
        assertEquals("RPRD", log.toString());
    }

    private static final byte[] VALIDATOR = """
            return function(n)
                local score = n * 4
                if score > 4 then return true, '通过' end
                return false, '重试'
            end
            """.getBytes(UTF_8);
    private static final PhoneBundle.ClassEmitter NEVER = (path, input) -> { throw new AssertionError(path); };

    static class Loader extends ClassLoader implements PhoneBundle.ClassEmitter {
        Loader() { super(AutomaticModulesTest.class.getClassLoader()); }

        public String emit(String path, CompilerInput.Locals input) {
            var artifact = PhoneClassCompiler.emit(path, input);
            byte[] bytes = artifact.bytecode();
            return defineClass(artifact.binaryName(), bytes, 0, bytes.length).getSimpleName();
        }
    }

    @Test public void vmCallsSelectedValidatorAcrossBothBranches() throws IOException {
        var snapshot = Map.of("main.lua", "return require('rules')".getBytes(UTF_8),
                "rules/init.lua", VALIDATOR, "assets/icon.png", new byte[]{1, 2});
        var loader = new Loader();
        var decisions = new LinkedHashMap<String, String>();
        var apk = PhoneBundle.compileAuto(snapshot, loader, () -> false, AutoClassPolicy::rejection, decisions::put);
        assertEquals(List.of("main.lua", "rules/init.lua"), List.copyOf(decisions.keySet()));
        assertNotNull(decisions.get("main.lua"));
        assertNull(decisions.get("rules/init.lua"));
        assertFalse(apk.containsKey("assets/rules/init.luac"));
        assertArrayEquals(snapshot.get("assets/icon.png"), apk.get("assets/icon.png"));
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(apk.get("assets/" + path)), loader);
        var globals = LuaPlatform.bareGlobals();
        try {
            bundle.install(globals);
            var result = globals.execute("local check=require('main') local ok,msg=check(1) return ok,msg,check(2)");
            assertEquals(4, result.narg());
            assertFalse(result.arg1().checkboolean());
            assertEquals("重试", result.arg(2).checkJavaString());
            assertTrue(result.arg(3).checkboolean());
            assertEquals("通过", result.arg(4).checkJavaString());
        } finally { globals.close(); }
    }

    @Test public void automaticClassModulesRunLoopsClosuresTablesAndLengthWithoutVmChunks() throws IOException {
        var snapshot = Map.of(
                "main.lua", "return require('rules')".getBytes(UTF_8),
                "rules.lua", """
                        local prefix = "v="
                        return function(limit)
                            local t = {total=0}
                            local function add(n)
                                t.total += n
                                return t.total
                            end
                            local function label(n)
                                return prefix .. n .. ":" .. #t
                            end
                            for i = 1, limit do
                                add(i)
                            end
                            if t.total > 3 then return add(1), label(t.total) end
                            return t.total, label(t.total)
                        end
                        """.getBytes(UTF_8));
        var loader = new Loader();
        var decisions = new LinkedHashMap<String, String>();
        var apk = PhoneBundle.compileAuto(snapshot, loader, () -> false, AutoClassPolicy::rejection, decisions::put);
        assertNotNull(decisions.get("main.lua"));
        assertNull(decisions.get("rules.lua"));
        assertFalse(apk.containsKey("assets/rules.luac"));
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(apk.get("assets/" + path)), loader);
        var globals = LuaPlatform.bareGlobals();
        try {
            bundle.install(globals);
            var result = globals.execute("local f=require('main') local n,s=f(3) return n,s");
            assertEquals("v=7:0", result.arg(2).checkJavaString());
            assertEquals(7L, result.arg1().tolong());
        } finally { globals.close(); }
    }

    @Test public void compiledRequireUsesSessionCacheAndPreservesLoaderResults() throws IOException {
        var snapshot = Map.of("main.lua", "return require('api')".getBytes(UTF_8),
                "api.lua", """
                    local f, path = require('lib.check')
                    local again, cached = require('lib.check')
                    return function(x) return f == again, path, cached, f(x) end
                    """.getBytes(UTF_8),
                "lib/check/init.lua", "return function(x) return type(x), x, nil end".getBytes(UTF_8));
        var loader = new Loader();
        var decisions = new HashMap<String, String>();
        var mixed = PhoneBundle.compileAuto(snapshot, loader, () -> false, AutoClassPolicy::rejection, decisions::put);
        assertNull(decisions.get("api.lua"));
        assertNull(decisions.get("lib/check/init.lua"));
        for (var assets : List.of(PhoneBundle.compileDirect(snapshot), mixed)) {
            var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)), loader);
            var globals = LuaPlatform.bareGlobals();
            try {
                org.luajvm.vm.LuaCall.callLua(new org.luajvm.lib.BaseLib(),
                        org.luajvm.core.Varargs.of(org.luajvm.core.LuaValue.valueOf(""), globals));
                bundle.install(globals);
                var out = globals.execute("local f=require('main') return f(42)");
                assertEquals(6, out.narg());
                assertTrue(out.arg1().checkboolean());
                assertEquals("lib/check/init.lua", out.arg(2).checkJavaString());
                assertTrue(out.arg(3).isnil());
                assertEquals("number", out.arg(4).checkJavaString());
                assertEquals(42L, out.arg(5).tolong());
                assertTrue(out.arg(6).isnil());
            } finally { globals.close(); }
        }
    }

    @Test public void cyclicAndSuspendingDependenciesNeverStartEmission() throws IOException {
        var snapshot = Map.of("main.lua", VALIDATOR,
                "a.lua", "return require('b')".getBytes(UTF_8),
                "b.lua", "return require('a')".getBytes(UTF_8),
                "c.lua", "return require('d')".getBytes(UTF_8),
                "d.lua", "return require('e')".getBytes(UTF_8),
                "e.lua", "local async function f() return 1 end return f".getBytes(UTF_8));
        var decisions = new HashMap<String, String>();
        PhoneBundle.compileAuto(snapshot, NEVER, () -> false, AutoClassPolicy::rejection, decisions::put);
        for (var path : List.of("a.lua","b.lua","c.lua","d.lua"))
            assertTrue(decisions.get(path).contains("require"));
        assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot, List.of("c.lua"), NEVER));
    }

    @Test public void synchronousIteratorSelectedOnlyOffThePageOwner() throws IOException {
        var snapshot = Map.of("main.lua", "return require('data')".getBytes(UTF_8),
                "data.lua", "return function(t) for k,v in pairs(t) do return v end end".getBytes(UTF_8));
        var choices = new HashMap<String,String>();
        var compiled = PhoneBundle.compileAuto(snapshot, new Loader(), () -> false, AutoClassPolicy::rejection, choices::put);
        assertTrue(choices.containsKey("data.lua"));
        assertNull(choices.get("data.lua"));
        assertFalse(compiled.containsKey("assets/data.luac"));
        var nativePage = PhoneBundle.compileAuto(snapshot, NEVER, () -> false, AutoClassPolicy::ownerRejection, choices::put);
        assertNotNull(choices.get("data.lua"));
        assertTrue(nativePage.containsKey("assets/data.luac"));
    }

    @Test public void entryAndUnsupportedModulesMatchDirectBundleByteForByte() throws IOException {
        var snapshot = Map.of("main/init.lua", VALIDATOR, "data.lua", "return function(t) for k,v in pairs(t) do defer print(k) return v end end".getBytes(UTF_8),
                "capture.lua", "local async function f() return 1 end return f".getBytes(UTF_8));
        var decisions = new HashMap<String, String>();
        var apk = PhoneBundle.compileAuto(snapshot, NEVER, () -> false, AutoClassPolicy::rejection, decisions::put);
        assertEquals(snapshot.keySet(), decisions.keySet());
        decisions.values().forEach(reason -> assertFalse(reason.isBlank()));
        var direct = PhoneBundle.compileDirect(snapshot);
        assertEquals(direct.keySet(), apk.keySet());
        direct.forEach((path, bytes) -> assertArrayEquals(path, bytes, apk.get(path)));
    }

    @Test public void pathOrderControlsLastSlotWhileIndexUsesModuleNames() throws IOException {
        var snapshot = new LinkedHashMap<String, byte[]>();
        snapshot.put("z/init.lua", VALIDATOR);
        snapshot.put("z/a.lua", VALIDATOR);
        snapshot.put("main.lua", VALIDATOR);
        for (int i = 14; i >= 0; i--) snapshot.put("a" + i + ".lua", VALIDATOR);
        var reports = new ArrayList<String>();
        var apk = PhoneBundle.compileAuto(snapshot, new Loader(), () -> false, AutoClassPolicy::rejection,
                (path, reason) -> {
                    reports.add(path);
                    assertEquals(path, path.equals("main.lua") || path.equals("z/init.lua"), reason != null);
                });
        assertEquals(snapshot.keySet().stream().sorted().toList(), reports);
        assertTrue(apk.containsKey("assets/z/init.luac"));
        assertFalse(apk.containsKey("assets/z/a.luac"));
        assertTrue(new String(apk.get("assets/modules.list"), UTF_8).contains("z/init.lua\nz/a.lua\tChunk_"));
    }

    @Test public void oversizedCandidateLeavesRemainingSourceBudgetForExactFit() throws IOException {
        var snapshot = new LinkedHashMap<String, byte[]>();
        int max = 128 * 1024;
        String source = new String(VALIDATOR, UTF_8);
        for (String path : List.of("a.lua", "b.lua", "c.lua", "d.lua")) {
            int size = path.equals("d.lua") ? max - VALIDATOR.length : max;
            snapshot.put(path, (source + "--" + " ".repeat(size - VALIDATOR.length - 2)).getBytes(UTF_8));
        }
        snapshot.put("e.lua", (source + " ").getBytes(UTF_8));
        snapshot.put("f.lua", VALIDATOR);
        snapshot.put("main.lua", VALIDATOR);
        var decisions = new LinkedHashMap<String, String>();
        var apk = PhoneBundle.compileAuto(snapshot, new Loader(), () -> false, AutoClassPolicy::rejection, decisions::put);
        assertEquals(snapshot.keySet(), decisions.keySet());
        assertEquals(Set.of("assets/modules.list", "assets/main.luac", "assets/e.luac"), apk.keySet());
        assertNotNull(decisions.get("e.lua"));
        assertNull(decisions.get("f.lua"));
    }

    @Test public void malformedOrUnresolvedSourcePreventsAnyEmission() {
        for (byte[] invalid : new byte[][]{{(byte) 0x80}, "local =".getBytes(UTF_8),
                "return require('missing')".getBytes(UTF_8)}) {
            var snapshot = Map.of("a.lua", VALIDATOR, "main.lua", VALIDATOR, "z.lua", invalid);
            assertThrows(IOException.class, () -> PhoneBundle.compileAuto(snapshot, NEVER,
                    () -> false, AutoClassPolicy::rejection, (path, reason) -> {}));
        }
    }

    @Test public void failedOrInvalidEmissionCannotRetryAsVm() {
        var snapshot = Map.of("main.lua", VALIDATOR, "check.lua", VALIDATOR);
        var failure = new IOException("class budget exceeded");
        assertSame(failure, assertThrows(IOException.class, () -> PhoneBundle.compileAuto(snapshot,
                (path, input) -> { throw failure; }, () -> false, AutoClassPolicy::rejection, (p, r) -> {})));
        assertThrows(IOException.class, () -> PhoneBundle.compileAuto(snapshot,
                (path, input) -> "invalid", () -> false, AutoClassPolicy::rejection, (p, r) -> {}));
    }

    @Test public void cancellationStopsPlanningAndDiscardsLastEmission() {
        var snapshot = Map.of("main.lua", VALIDATOR, "check.lua", VALIDATOR);
        assertThrows(CancellationException.class, () -> PhoneBundle.compileAuto(Map.of(), NEVER,
                () -> true, AutoClassPolicy::rejection, (p, r) -> {}));
        var cancelled = new AtomicBoolean();
        assertThrows(CancellationException.class, () -> PhoneBundle.compileAuto(snapshot, NEVER,
                cancelled::get, input -> { cancelled.set(true); return null; }, (p, r) -> {}));
        cancelled.set(false);
        assertThrows(CancellationException.class, () -> PhoneBundle.compileAuto(snapshot, NEVER,
                cancelled::get, AutoClassPolicy::rejection, (p, r) -> assertFalse(cancelled.getAndSet(true))));
        cancelled.set(false);
        assertThrows(CancellationException.class, () -> PhoneBundle.compileAuto(snapshot, (path, input) -> {
            cancelled.set(true);
            return new Loader().emit(path, input);
        }, cancelled::get, AutoClassPolicy::rejection, (p, r) -> {}));
    }
}
