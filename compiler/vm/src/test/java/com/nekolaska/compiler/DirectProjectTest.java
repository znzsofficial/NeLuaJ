package com.nekolaska.compiler;

import com.nekolaska.artifact.BundleReader;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.nekolaska.compiler.ApplicationCompiler.Target.DIRECT;
import static org.junit.Assert.*;

public class DirectProjectTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private Path project(Map<String, String> files) throws IOException {
        Path root = temp.newFolder().toPath();
        for (var file : files.entrySet()) {
            Path path = root.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        return root;
    }

    private static ModuleBundle modules(Map<String, byte[]> files) throws IOException {
        return ModuleBundle.packaged(path -> {
            byte[] bytes = files.get(path);
            if (bytes == null) throw new IOException("Unexpected asset " + path);
            return new ByteArrayInputStream(bytes);
        });
    }

    @Test public void directProjectSurvivesExportAndPackagedRequire() throws IOException {
        var sources = Map.of(
                "main.lua", "local m=require('items') local again=require('items') return m.add(again.add(20))",
                "items/init.lua", "--!nelua\nlocal delta: Int = 11\nreturn {add=function(x) return x+delta end}");
        var compiled = ApplicationCompiler.compile(sources, DIRECT);
        assertTrue(compiled.diagnostics().toString(), compiled.ok());
        assertEquals(List.of("items"), compiled.reports().stream().filter(r -> r.path().equals("main.lua"))
                .findFirst().orElseThrow().imports());

        Path root = project(sources), out = root.resolveSibling("bundle");
        var exported = ApplicationBundle.export(root, out, DIRECT);
        assertTrue(exported.diagnostics().toString(), exported.ok());
        var files = BundleReader.read(out);
        assertEquals(Set.of("items/init.luac", "main.luac", "modules.list"), files.keySet());
        for (var file : sources.entrySet()) {
            var direct = DirectVmBackend.compile(file.getKey(), file.getValue());
            assertTrue(direct.toString(), direct instanceof LuaCompiler.Compiled);
            byte[] expected = ((LuaCompiler.Compiled) direct).bytecode();
            assertArrayEquals(expected, compiled.artifacts().get(file.getKey()).bytecode());
            assertArrayEquals(expected, files.get(file.getKey() + "c"));
        }
        var g = LuaPlatform.bareGlobals();
        try {
            modules(files).install(g);
            assertEquals(42L, g.execute("return require('main')").arg1().tolong());
        } finally { g.close(); }
    }

    @Test public void missingDependencyPreventsPartialPublication() throws IOException {
        var sources = Map.of("main.lua", "return require('missing')", "other.lua", "return 1");
        var result = ApplicationCompiler.compile(sources, DIRECT);
        assertFalse(result.ok());
        assertTrue(result.artifacts().isEmpty());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.path().equals("main.lua")
                && d.message().contains("missing")));
        Path root = project(sources), out = root.resolveSibling("invalid");
        assertFalse(ApplicationBundle.export(root, out, DIRECT).ok());
        assertFalse(Files.exists(out));
    }

    @Test public void preservesOriginalModuleLinesForDiagnosticsAndExecution() throws IOException {
        String main = "return require('check')";
        var invalid = ApplicationCompiler.compile(Map.of("main.lua", main,
                "check.lua", "--!nelua\r\n-- 😀\r\nlocal n: Int = 'oops'\r\nreturn n"), DIRECT);
        assertFalse(invalid.ok());
        assertTrue(invalid.diagnostics().toString(), invalid.diagnostics().stream().anyMatch(d ->
                d.path().equals("check.lua") && Integer.valueOf(3).equals(d.originalLine())));

        Path root = project(Map.of("main.lua", main, "check.lua", "-- 😀\r\nlocal v=nil\r\nreturn v+1"));
        Path out = root.resolveSibling("broken");
        var exported = ApplicationBundle.export(root, out, DIRECT);
        assertTrue(exported.diagnostics().toString(), exported.ok());
        var g = LuaPlatform.bareGlobals();
        try {
            modules(BundleReader.read(out)).install(g);
            var failure = assertThrows(LuaError.class, () -> g.execute("return require('main')"));
            assertTrue(failure.getMessage(), failure.getMessage().contains("check.lua:3:"));
        } finally { g.close(); }
    }
}
