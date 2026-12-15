package com.nekolaska.compiler;

import com.nekolaska.artifact.BundleReader;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.junit.Assert.*;

public class ApplicationBundleTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private Path export() throws IOException {
        Path src = temp.newFolder().toPath();
        Files.writeString(src.resolve("main.lua"), "local item = require('items') return item");
        Files.writeString(Files.createDirectory(src.resolve("items")).resolve("init.lua"), "return 42");
        Path out = src.resolveSibling(src.getFileName() + "-bundle");
        var result = ApplicationBundle.export(src, out);
        assertTrue(result.diagnostics().toString(), result.ok());
        assertArrayEquals(ApplicationBundle.manifest(result), Files.readAllBytes(out.resolve("nelua.manifest")));
        return out;
    }

    @Test public void deterministicHandoffIncludesOnlyRuntimePayloads() throws IOException {
        Path first = export(), second = export();
        var files = BundleReader.read(first);
        assertEquals(Set.of("items/init.luac", "main.luac", "modules.list"), files.keySet());
        assertEquals("items/init.lua\nmain.lua\n", Files.readString(first.resolve("modules.list")));
        assertArrayEquals(Files.readAllBytes(first.resolve("nelua.manifest")),
                Files.readAllBytes(second.resolve("nelua.manifest")));
        Files.writeString(first.resolve("modules.list"), "main.lua\n");
        assertEquals("items/init.lua\nmain.lua\n", new String(files.get("modules.list"), java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> BundleReader.read(first));
    }

    @Test public void rejectsEditedBytesUnexpectedFilesAndUnknownVersions() throws IOException {
        Path dir = export();
        Path file = dir.resolve("main.luac");
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> BundleReader.read(dir));
        bytes[bytes.length - 1] ^= 1;
        bytes[4] = 0x54;
        Files.write(file, bytes);
        assertTrue(assertThrows(IOException.class, () -> BundleReader.read(dir)).getMessage().contains("Incompatible chunk"));
        Path extra = export();
        Files.writeString(extra.resolve("source.lua"), "return 0");
        assertThrows(IOException.class, () -> BundleReader.read(extra));
        Path version = export();
        Path manifest = version.resolve("nelua.manifest");
        Files.writeString(manifest, Files.readString(manifest).replace("bundle/1", "bundle/2"));
        assertThrows(IOException.class, () -> BundleReader.read(version));
    }

    @Test public void rejectsPathsAliasesAndBudgetOverflow() throws IOException {
        var valid = BundleReader.read(export());
        for (String invalid : List.of("../a.luac", "c:/a.luac", "a\\b.luac", "MAIN.luac", "items.luac")) {
            var files = new HashMap<>(valid);
            files.put(invalid, valid.get("main.luac"));
            assertThrows(IOException.class, () -> BundleReader.manifest(files));
        }
        var tooBig = new HashMap<>(valid);
        byte[] full = Arrays.copyOf(valid.get("main.luac"), 128 * 1024);
        for (int i = 0; i < 16; i++) tooBig.put("m" + i + ".luac", full);
        assertTrue(assertThrows(IOException.class, () -> BundleReader.manifest(tooBig)).getMessage().contains("budget"));
        Path dir = export();
        Files.write(dir.resolve("main.luac"), new byte[128 * 1024 + 1]);
        assertThrows(IOException.class, () -> BundleReader.read(dir));
    }

    @Test public void failedCompilationCannotProduceManifestOrOutput() throws IOException {
        Path src = temp.newFolder().toPath();
        Path out = src.resolveSibling("invalid");
        var failed = ApplicationBundle.export(src, out);
        assertFalse(failed.ok());
        assertThrows(IOException.class, () -> ApplicationBundle.manifest(failed));
        assertFalse(Files.exists(out));
    }
}
