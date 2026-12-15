package com.nekolaska.compiler;

import com.nekolaska.modules.ModuleBundle;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luajvm.vm.LuaPlatform;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class HybridModulesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void vmCallsGeneratedFunctionThroughRequire() throws Exception {
        var source = temp.newFolder("source").toPath();
        var stage = source.resolveSibling("stage");
        Files.writeString(source.resolve("main.lua"), "local add = require('maths') return add(19,23)");
        Files.writeString(source.resolve("maths.lua"), "--!nelua\nlocal function add(a: Int,b: Int): Int return a+b end\nreturn add");
        var result = ApplicationCompiler.project(source, stage, new HybridModules());
        assertTrue(result.diagnostics().toString(), result.ok());
        var assets = stage.resolve("assets");
        assertTrue(Files.exists(assets.resolve("main.luac")));
        assertFalse(Files.exists(assets.resolve("maths.luac")));
        String report = Files.readString(stage.resolve("targets.tsv"));
        assertTrue(report, report.contains("main.lua\tVM\t") && report.contains("maths.lua\tCLASS\t")
                && report.contains("fn0@2"));
        try (var loader = new URLClassLoader(new URL[]{stage.resolve("classes").toUri().toURL()}, getClass().getClassLoader())) {
            var modules = ModuleBundle.packaged(path -> Files.newInputStream(assets.resolve(path)), loader);
            var g = LuaPlatform.bareGlobals();
            try {
                modules.install(g);
                assertEquals(42, g.execute("return require 'main'").arg1().tolong());
            } finally { g.close(); }
        }
    }

    @Test public void noOutputForBrokenDependency() throws Exception {
        var source = temp.newFolder("bad").toPath();
        var stage = source.resolveSibling("stage");
        Files.writeString(source.resolve("main.lua"), "return require 'missing'");
        assertFalse(ApplicationCompiler.project(source, stage, new HybridModules()).ok());
        assertFalse(Files.exists(stage));
    }
}
