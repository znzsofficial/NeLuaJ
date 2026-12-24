package com.nekolaska.compiler;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.junit.Assert.*;

public class ProjectEntryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void memorySnapshotChecksUnsavedImportsAndReportsSuspensionBindings() {
        String main = """
                local dep = require 'study.deck'
                local key = 'id'
                await('store.put', key, java.text)
                return dep
                """;
        var files = new HashMap<>(Map.of("main.lua", main));
        var first = ApplicationCompiler.compile(files);
        assertFalse(first.ok());
        assertTrue(first.artifacts().isEmpty());
        assertEquals("main.lua", first.diagnostics().getFirst().path());
        assertTrue(first.diagnostics().getFirst().message().contains("study.deck"));
        files.put("study/deck/init.lua", "return {}");
        var second = ApplicationCompiler.compile(files);
        assertTrue(second.diagnostics().toString(), second.ok());
        var report = second.reports().getFirst();
        assertEquals("main", report.module());
        assertEquals(List.of("study.deck"), report.imports());
        var site = report.suspensions().getFirst();
        assertEquals(main.indexOf("await"), site.offset());
        assertEquals(List.of(main.indexOf("dep")), site.locals());
        assertEquals("DISCARD", site.results());
        assertFalse(site.pendingValues());
        assertEquals(files.keySet(), second.artifacts().keySet());
        assertThrows(UnsupportedOperationException.class, () -> second.artifacts().clear());
        files.put("study/deck.lua", "return {}");
        assertFalse(ApplicationCompiler.compile(files).ok());
        assertEquals(2, second.artifacts().size());
    }

    @Test public void multipleErrorsGiveNoPartialBytecodeAndBoundsAreCheckedBeforeParsing() {
        var result = ApplicationCompiler.compile(Map.of("main.lua", "return {}",
                "broken.lua", "return missing", "unsafe.lua", "io.open('x')"));
        assertEquals(2, result.diagnostics().size());
        assertEquals("FRONTEND", result.diagnostics().getFirst().stage());
        assertTrue(result.artifacts().isEmpty());
        for (String invalid : List.of("--\ud800", "--" + "卡".repeat(50000))) {
            var error = ApplicationCompiler.compile(Map.of("main.lua", invalid));
            assertEquals("PROJECT", error.diagnostics().getFirst().stage());
        }
        var large = new HashMap<>(Map.of("main.lua", "return 0"));
        for (int i = 0; i < 17; i++) large.put("m" + i + ".lua", "--" + "a".repeat(127000));
        assertFalse(ApplicationCompiler.compile(large).ok());
    }

    @Test public void checkDoesNotPublishAndProjectRequiresFreshDisjointDestination() throws IOException {
        Path root = temp.newFolder("source").toPath();
        Path out = root.resolveSibling("compiled");
        Files.writeString(root.resolve("main.lua"), "return 42");
        var result = ApplicationCompiler.check(root);
        assertTrue(result.ok());
        assertFalse(Files.exists(out));
        assertThrows(IOException.class, () -> ApplicationCompiler.project(root, root.resolve("bad")));
        assertThrows(IOException.class, () -> ApplicationCompiler.project(root, root.getParent()));
        assertThrows(IOException.class, () -> ApplicationCompiler.project(root, temp.newFolder("occupied").toPath()));
        assertTrue(ApplicationCompiler.project(root, out).ok());
        assertArrayEquals(result.artifacts().get("main.lua").bytecode(), Files.readAllBytes(out.resolve("main.luac")));
        assertEquals("main.lua\n", Files.readString(out.resolve("modules.list")));
        assertThrows(IOException.class, () -> ApplicationCompiler.project(root, out));
    }

    @Test public void linkedRootsOutputsAndDescendantsAreRejectedWhenLinksAreAvailable() throws IOException {
        Path root = temp.newFolder("source").toPath();
        Files.writeString(root.resolve("main.lua"), "return 1");
        Path link = root.resolveSibling("linked");
        try { Files.createSymbolicLink(link, root); }
        catch (FileSystemException | UnsupportedOperationException unavailable) {
            // Windows developer mode may be disabled. Traversal must still fail in memory.
            assertFalse(ApplicationCompiler.compile(Map.of("main.lua", "", "../m.lua", "")).ok());
            return;
        }
        try {
            assertThrows(IOException.class, () -> ApplicationCompiler.check(link));
            assertThrows(IOException.class, () -> ApplicationCompiler.project(root, link.resolve("out")));
        } finally { Files.delete(link); }
        Path child = Files.createSymbolicLink(root.resolve("copy.lua"), root.resolve("main.lua"));
        try { assertThrows(IOException.class, () -> ApplicationCompiler.check(root)); }
        finally { Files.delete(child); }
    }
}
