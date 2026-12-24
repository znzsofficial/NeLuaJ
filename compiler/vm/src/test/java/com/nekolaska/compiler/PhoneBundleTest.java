package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.language.RunSnapshot;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.vm.LuaPlatform;
import java.io.*;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class PhoneBundleTest {
    @Test public void mixedCancellationPreemptsValidationAndPreservesHostExceptions() {
        PhoneBundle.ClassEmitter never = (path, input) -> { throw new AssertionError(path); };
        var snapshot = Map.of("main.lua", new byte[]{27});
        var paths = List.of("main.lua");
        assertThrows(CancellationException.class, () ->
                PhoneBundle.compileMixed(snapshot, paths, never, () -> true));
        var failure = new IllegalStateException("Host closed");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                PhoneBundle.compileMixed(snapshot, paths, never, () -> { throw failure; })));
    }

    @Test public void mixedCancellationStopsBeforeFurtherEmissionsAndDiscardsLastResult() {
        var snapshot = Map.of("main.lua", "return 1".getBytes(UTF_8),
                "x.lua", "return 2".getBytes(UTF_8), "a.lua", "return 3".getBytes(UTF_8));
        for (int stopAfter : new int[]{1, 2}) {
            var emitted = new AtomicInteger();
            assertThrows(CancellationException.class, () -> PhoneBundle.compileMixed(snapshot,
                    List.of("main.lua", "x.lua"), (path, input) ->
                            "Chunk_" + "a".repeat(31) + emitted.incrementAndGet() + "_Dynamic",
                    () -> emitted.get() >= stopAfter));
            assertEquals(stopAfter, emitted.get());
        }
    }

    @Test public void selectedClassesLinkToPackagedVmModulesWithoutDuplicateChunks() throws IOException {
        class Loader extends ClassLoader {
            Loader() { super(PhoneBundleTest.class.getClassLoader()); }
            String emit(String path, CompilerInput.Locals input) {
                var artifact = PhoneClassCompiler.emit(path, input);
                byte[] bytes = artifact.bytecode();
                return defineClass(artifact.binaryName(), bytes, 0, bytes.length).getSimpleName();
            }
        }
        var loader = new Loader();
        var snapshot = Map.of("main.lua", "local f=require('lib') return f(40)".getBytes(UTF_8),
                "lib/init.lua", "--!nelua\nreturn function(x: Int) return x+2 end".getBytes(UTF_8),
                "lib/a.lua", "return 7".getBytes(UTF_8), "assets/icon.png", new byte[]{1,2,3});
        var apk = PhoneBundle.compileMixed(snapshot, List.of("lib/a.lua", "lib/init.lua"), loader::emit);
        assertArrayEquals(snapshot.get("assets/icon.png"), apk.get("assets/icon.png"));
        assertArrayEquals(PhoneBundle.compileDirect(snapshot).get("assets/main.luac"), apk.get("assets/main.luac"));
        assertFalse(apk.containsKey("assets/lib/init.luac"));
        assertFalse(apk.containsKey("assets/lib/a.luac"));
        String index = new String(apk.get("assets/modules.list"), UTF_8);
        assertTrue(index, index.matches("lib/init\\.lua\tChunk_[a-f0-9]{32}_Dynamic\n" +
                "lib/a\\.lua\tChunk_[a-f0-9]{32}_Dynamic\nmain\\.lua\n"));
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(apk.get("assets/" + path)), loader);
        var g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            assertEquals(42L, g.execute("return require('main')").arg1().tolong());
            assertEquals(7L, g.execute("return require('lib.a')").arg1().tolong());
        } finally { g.close(); }
    }

    @Test public void invalidSelectionsCannotReachClassEmitter() {
        var snapshot = Map.of("main.lua", new byte[0], "assets/x.png", new byte[0]);
        PhoneBundle.ClassEmitter never = (path, source) -> { throw new AssertionError(path); };
        for (var selected : List.of(List.<String>of(), List.of("main.lua", "main.lua"), List.of("assets/x.png"),
                List.of("main.lua", "missing.lua"), List.of("main"), List.of("MAIN.lua"), List.of("../main.lua")))
            assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot, selected, never));
        var large = new HashMap<>(snapshot);
        var paths = java.util.stream.IntStream.range(0, 17).mapToObj(i -> "m" + i + ".lua").toList();
        paths.forEach(path -> large.put(path, "return 1".getBytes(UTF_8)));
        assertThrows(IOException.class, () -> PhoneBundle.compileMixed(large, paths, never));
        var broken = Map.of("main.lua", new byte[0], "z.lua", "return require('missing')".getBytes(UTF_8));
        assertThrows(IOException.class, () -> PhoneBundle.compileMixed(broken, List.of("main.lua"), never));
    }

    @Test public void emitterMustSupplyDistinctValidNamesAndNeverFallsBack() {
        var snapshot = Map.of("main.lua", "return 1".getBytes(UTF_8), "x.lua", "return 2".getBytes(UTF_8));
        String valid = "Chunk_" + "a".repeat(32) + "_Dynamic";
        for (String name : new String[]{null, "", valid + "\n", "com.nekolaska.generated." + valid,
                valid.replace("a", "A"), "Chunk_bad_Dynamic"})
            assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot, List.of("main.lua"), (p,s) -> name));
        assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot,
                List.of("main.lua", "x.lua"), (p,s) -> valid));
        IOException failure = new IOException("Class budget exceeded");
        assertSame(failure, assertThrows(IOException.class, () -> PhoneBundle.compileMixed(snapshot,
                List.of("main.lua"), (p,s) -> { throw failure; })));
    }

    @Test public void snapshotIndexMatchesDesktopManifestAcrossNestedInitModules() throws IOException {
        var project = Map.of("main.lua", "return require('lib')",
                "lib/init.lua", "return require('lib.a')", "lib/a.lua", "return 1");
        var snapshot = new HashMap<String, byte[]>();
        project.forEach((key,value) -> snapshot.put(key, value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var direct = PhoneBundle.compileDirect(snapshot);
        var desktop = ApplicationCompiler.compile(project, ApplicationCompiler.Target.DIRECT);
        assertTrue(desktop.diagnostics().toString(), desktop.ok());
        var assets = new HashMap<String,byte[]>();
        direct.forEach((key,value) -> assets.put(key.substring("assets/".length()), value));
        assertArrayEquals(ApplicationBundle.manifest(desktop), com.nekolaska.artifact.BundleReader.manifest(assets));
        assertArrayEquals(direct.get("assets/modules.list"), PhoneBundle.compile(snapshot).get("assets/modules.list"));
        snapshot.put("LIB.lua", new byte[0]);
        assertThrows(IOException.class, () -> PhoneBundle.compileDirect(snapshot));
        assertFalse(ApplicationCompiler.compile(Map.of("main.lua", "", "lib/init.lua", "", "LIB.lua", "")).ok());
    }

    @Test public void originalSourcesMatchDirectProjectIncludingForwardModuleAndAssets() throws IOException {
        var sources = Map.of(
                "main.lua", "--!nelua\nlocal values=require('values')\nlocal n: Int = 1\nn += values.n\nreturn n",
                "values/init.lua", "return {n=41}");
        byte[] icon = {0,-1,1}, config = {123,125};
        var output = new ByteArrayOutputStream();
        RunSnapshot.write(output, sources, Map.of("assets/icon.png", icon, "nelua.json", config));
        var snapshot = RunSnapshot.read(new ByteArrayInputStream(output.toByteArray()));
        var apk = PhoneBundle.compileDirect(snapshot);
        var result = ApplicationCompiler.compile(sources, ApplicationCompiler.Target.DIRECT);
        assertTrue(result.diagnostics().toString(), result.ok());
        for (var path : sources.keySet()) {
            assertArrayEquals(result.artifacts().get(path).bytecode(), apk.get("assets/" + path + "c"));
            assertFalse(apk.containsKey("assets/" + path));
        }
        assertArrayEquals(icon, apk.get("assets/icon.png"));
        assertArrayEquals(config, apk.get("assets/nelua.json"));
        assertEquals("main.lua\nvalues/init.lua\n", new String(apk.get("assets/modules.list"),
                java.nio.charset.StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> PhoneBundle.compile(snapshot));
    }

    @Test public void directSnapshotRejectsMissingDuplicateUntrustedAndOversizedEntries() {
        var empty = new byte[0];
        assertThrows(IOException.class, () -> PhoneBundle.compileDirect(Map.of(
                "main.lua", "return require('absent')".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        assertThrows(IOException.class, () -> PhoneBundle.compileDirect(Map.of(
                "main.lua", empty, "m.lua", empty, "m/init.lua", empty)));
        assertThrows(IOException.class, () -> PhoneBundle.compileDirect(Map.of("other.lua", empty)));
        for (byte[] invalid : new byte[][]{new byte[131073], {27, 76, 117, 97}, {(byte) 0x80}})
            assertThrows(IOException.class, () -> PhoneBundle.compileDirect(Map.of("main.lua", invalid)));
        for (String name : new String[]{"assets/modules.list", "assets/a.luac", "assets/a.lua", "../a.lua", "MAIN.lua"})
            assertThrows(IOException.class, () -> PhoneBundle.compileDirect(Map.of("main.lua", empty, name, empty)));
        var tooMany = new HashMap<String, byte[]>();
        tooMany.put("main.lua", empty);
        for (int i=0; i<128; i++) tooMany.put("m" + i + ".lua", empty);
        assertThrows(IOException.class, () -> PhoneBundle.compileDirect(tooMany));
    }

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
