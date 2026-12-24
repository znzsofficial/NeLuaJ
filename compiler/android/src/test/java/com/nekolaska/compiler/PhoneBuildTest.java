package com.nekolaska.compiler;

import java.io.RandomAccessFile;
import com.nekolaska.config.ModuleSelection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PhoneBuildTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();

    @Test public void resourceArchiveIsSharedAndCannotReferenceAbsentAssets() throws Exception {
        String path = "assets/chat/send.png";
        var archive = com.nekolaska.layout.ResourceArchive.pack(Map.of(
                "res/values/images.chat.json", "{\"send\":\"assets/chat/send.png\"}".getBytes()),
                java.util.Set.of(path));
        var sources = new java.util.HashMap<String,byte[]>();
        sources.put("main.lua", "return 1".getBytes());
        sources.put("assets/nelua.values", archive.bytes);
        assertThrows(java.io.IOException.class,
                () -> PhoneBuild.compile(dir.getRoot(), sources, ModuleSelection.VM, () -> false));
        sources.put(path, new byte[]{1, 2, 3});
        var image = PhoneBuild.compile(dir.getRoot(), sources, ModuleSelection.VM, () -> false);
        assertArrayEquals(archive.bytes, image.assets().get("assets/nelua.values"));
        assertTrue(image.resourceSummary().contains("1 个分片"));
        assertTrue(image.report().contains(image.resourceSummary()));
    }

    @Test public void realNativeEntryKeepsHooksOnVmAndCompilesStaticLayoutAndValidator() throws Exception {
        var root = java.nio.file.Path.of("../../tests/runtime/pipeline/Probe26");
        var sources = new java.util.LinkedHashMap<String, byte[]>();
        for (String path : List.of("main.lua", "res/layout/main.lua", "validate.lua", "nelua.json"))
            sources.put(path, java.nio.file.Files.readAllBytes(root.resolve(path)));
        var image = PhoneBuild.compile(dir.getRoot(), sources,
                ModuleSelection.forPage(true, false, List.of()), () -> false);
        assertTrue(image.assets().containsKey("assets/main.luac"));
        assertEquals(!MixedPack.AVAILABLE, image.assets().containsKey("assets/res/layout/main.luac"));
        assertEquals(MixedPack.AVAILABLE, image.dex() != null);
        assertEquals(!MixedPack.AVAILABLE, image.assets().containsKey("assets/validate.luac"));
    }

    @Test public void ownerOnlyCompilesBoundedValidatorsAndHonorsVmOptOut() throws Exception {
        var sources = Map.of("main.lua", "return require('validate')".getBytes(),
                "validate.lua", "return function(s) if s == '' then return 'Required' end return 'Accepted' end".getBytes(),
                "other.lua", "return function(s) return s + 1 end".getBytes());
        var vm = PhoneBuild.compile(dir.getRoot(), sources, ModuleSelection.VM, () -> false);
        assertNull(vm.dex());
        assertEquals(3, vm.metrics().compiled() + vm.metrics().reused());
        assertEquals(0, vm.metrics().d8Ns());
        assertEquals(0, vm.metrics().whole());
        assertTrue(vm.report(), vm.report().contains("缓存查询"));
        assertFalse(vm.report().contains("运行收益"));
        assertTrue(vm.assets().containsKey("assets/validate.luac"));
        var image = PhoneBuild.compile(dir.getRoot(), sources,
                ModuleSelection.forPage(true, false, List.of()), () -> false);
        assertTrue(image.assets().containsKey("assets/other.luac"));
        assertTrue(image.assets().containsKey("assets/main.luac"));
        if (MixedPack.AVAILABLE) {
            assertNotNull(image.dex());
            assertFalse(image.assets().containsKey("assets/validate.luac"));
            assertTrue(image.report(), image.report().contains("DEX  validate.lua"));
            assertEquals(1, image.metrics().whole());
            assertEquals(2, image.metrics().compiled() + image.metrics().reused());
            assertEquals(0, image.metrics().partial());
            assertTrue(image.report(), image.report().contains("VM  other.lua"));
            assertTrue(image.report(), image.report().contains("Lua AOT 覆盖 1/3 个模块\n整模块 1"));
            assertTrue(image.report(), image.report().contains("纯 VM 2"));
            assertTrue(image.report(), image.report().contains("DEX " + image.dex().length + " B"));
        } else {
            assertNull(image.dex());
            assertTrue(image.assets().containsKey("assets/validate.luac"));
        }
    }

    @Test public void releasesUsesDexForLookupAndTwoStaticLayoutsOnly() throws Exception {
        if (!MixedPack.AVAILABLE) return;
        var root = java.nio.file.Path.of("../../samples/lua-releases/phone");
        var sources = new java.util.LinkedHashMap<String, byte[]>();
        for (String path : List.of("main.lua", "detail.lua", "lookup_status.lua", "res/layout/main.lua",
                "res/layout/detail.lua", "nelua.json"))
            sources.put(path, java.nio.file.Files.readAllBytes(root.resolve(path)));
        var vm = PhoneBuild.compile(dir.getRoot(), sources, ModuleSelection.VM, () -> false);
        long start = System.nanoTime();
        var image = PhoneBuild.compile(dir.getRoot(), sources,
                ModuleSelection.forPage(true, false, List.of()), () -> false);
        long elapsed = System.nanoTime() - start;
        for (var path : List.of("main.lua", "detail.lua"))
            assertArrayEquals(vm.assets().get("assets/" + path + "c"), image.assets().get("assets/" + path + "c"));
        int replaced = 0;
        assertTrue(image.report(), image.report().contains("Lua AOT 覆盖 3/5 个模块"));
        for (var path : List.of("lookup_status.lua", "res/layout/main.lua", "res/layout/detail.lua")) {
            assertTrue(image.report(), image.report().contains("DEX  " + path));
            assertFalse(image.assets().containsKey("assets/" + path + "c"));
            replaced += vm.assets().get("assets/" + path + "c").length;
        }
        System.out.printf("Releases desktop: 3/5 DEX, %d ns, %d DEX bytes vs %d luac bytes%n",
                elapsed, image.dex().length, replaced);
    }

    @Test public void dependencyChainUsesOneDexAndKeepsEntryOnVm() throws Exception {
        var sources = Map.of("main.lua", "return require('api')".getBytes(),
                "api.lua", "local f=require('util') return function(x) return f(x) end".getBytes(),
                "util.lua", "return function(x) return string.upper(x) end".getBytes());
        var image = PhoneBuild.compile(dir.getRoot(), sources,
                ModuleSelection.forPage(false, false, List.of()), () -> false);
        assertTrue(image.assets().containsKey("assets/main.luac"));
        for (String name : List.of("api", "util"))
            assertEquals(!MixedPack.AVAILABLE, image.assets().containsKey("assets/" + name + ".luac"));
        assertEquals(MixedPack.AVAILABLE, image.dex() != null);
    }

    @Test public void automaticPagesCompileLoopsClosuresTablesAndLengthIntoDex() throws Exception {
        var sources = new java.util.LinkedHashMap<String, byte[]>();
        sources.put("main.lua", "return require('rules')".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        sources.put("rules.lua", ("""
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
                        """).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var image = PhoneBuild.compile(dir.getRoot(), sources,
                ModuleSelection.forPage(false, false, List.of()), () -> false);
        assertTrue(image.assets().containsKey("assets/main.luac"));
        assertEquals(!MixedPack.AVAILABLE, image.assets().containsKey("assets/rules.luac"));
        assertEquals(MixedPack.AVAILABLE, image.dex() != null);
        if (MixedPack.AVAILABLE) {
            assertTrue(image.report(), image.report().contains("DEX  rules.lua"));
            String dex = new String(image.dex(), java.nio.charset.StandardCharsets.ISO_8859_1);
            assertTrue(dex.contains("Lcom/nekolaska/generated/Chunk_"));
        }
    }

    @Test public void cancelledSnapshotIsNeverParsed() throws Exception {
        for (var paths : List.of(List.<String>of(), List.of("missing.lua"))) {
            try {
                PhoneBuild.compile(dir.getRoot(), Map.of(), ModuleSelection.forPage(false, true, paths), () -> true);
                fail();
            } catch (CancellationException expected) {
                assertEquals(0, dir.getRoot().list().length);
            }
        }
    }

    @Test public void sameNameDraftReplacesCodeAndRevertingRestoresIdentity() throws Exception {
        var sources = new java.util.LinkedHashMap<String, byte[]>();
        sources.put("main.lua", "return require('validate')".getBytes());
        var original = "return function(s) if s == '' then return 'Empty' end return 'Yes' end".getBytes();
        sources.put("validate.lua", original);
        var selection = ModuleSelection.forPage(true, false, List.of());
        var root = dir.getRoot();
        var first = PhoneBuild.compile(root, sources, selection, () -> false);
        assertTrue(first.report().contains(first.codeSha256()));
        sources.put("validate.lua", "return function(s) if s == '' then return 'Retry' end return 'Yes' end".getBytes());
        var edited = PhoneBuild.compile(root, sources, selection, () -> false);
        assertNotEquals(first.codeSha256(), edited.codeSha256());
        if (MixedPack.AVAILABLE) {
            assertNotNull(edited.dex());
            assertFalse(java.util.Arrays.equals(first.dex(), edited.dex()));
        }
        sources.put("assets/title.txt", "unrelated".getBytes());
        sources.put("validate.lua", original);
        sources.put("main.lua", sources.remove("main.lua"));
        assertEquals(first.codeSha256(), PhoneBuild.compile(root, sources, selection, () -> false).codeSha256());
    }

    @Test public void vmCancellationStopsBeforeProcessingAnInvalidLaterModule() throws Exception {
        var inputs = new java.util.LinkedHashMap<String,byte[]>();
        inputs.put("main.lua", "return 1".getBytes());
        inputs.put("other.lua", new byte[]{27});
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(CancellationException.class, () -> PhoneBuild.compile(dir.getRoot(), inputs,
                ModuleSelection.VM, () -> checks.incrementAndGet() >= 3));
    }

    @Test public void busyCompilerDoesNotAttemptVmFallback() throws Exception {
        try (var file = new RandomAccessFile(dir.newFile("nelua-d8.lock"), "rw");
             var held = file.getChannel().lock()) {
            try {
                PhoneBuild.compile(dir.getRoot(), Map.of(), ModuleSelection.forPage(false, true, List.of("missing.lua")), () -> false);
                fail();
            } catch (java.io.IOException expected) {
                assertTrue(expected.getMessage().contains("已有混合编译"));
                assertTrue(held.isValid());
            }
        }
    }
}
