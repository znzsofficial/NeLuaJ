package com.nekolaska.compiler;

import com.nekolaska.modules.ModuleBundle;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class HybridModulesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void moduleArgumentsMatchBothVmBackendsAndSurviveInClosures() throws Exception {
        var source = temp.newFolder("arguments").toPath();
        Files.writeString(source.resolve("main.lua"), "return ...");
        Files.writeString(source.resolve("sum.lua"), "local x = 1 x += ... return x, ...");
        Files.writeString(Files.createDirectory(source.resolve("lib")).resolve("init.lua"), """
                local name, path = ...
                local n = 0
                return function(head, ...)
                    n = n + 1
                    return name, path, n, head, ...
                end
                """);
        for (String target : new String[]{"SOURCE", "DIRECT", "CLASS"}) {
            var stage = source.resolveSibling(target);
            boolean hybrid = target.equals("CLASS");
            var result = hybrid ? ApplicationCompiler.project(source, stage, new HybridModules())
                    : ApplicationCompiler.project(source, stage, ApplicationCompiler.Target.valueOf(target));
            assertTrue(result.diagnostics().toString(), result.ok());
            var assets = hybrid ? stage.resolve("assets") : stage;
            if (hybrid) {
                var index = Files.readString(assets.resolve("modules.list"));
                for (String path : new String[]{"main.lua", "sum.lua", "lib/init.lua"})
                    assertTrue(index, index.contains(path + "\t"));
            }
            try (var loader = new URLClassLoader(new URL[]{stage.resolve("classes").toUri().toURL()}, getClass().getClassLoader())) {
                var modules = ModuleBundle.packaged(path -> Files.newInputStream(assets.resolve(path)), loader);
                var g = LuaPlatform.bareGlobals();
                try {
                    modules.install(g);
                    var first = g.execute("return require 'lib'");
                    assertEquals(2, first.narg());
                    assertEquals(LuaValue.valueOf("lib/init.lua"), first.arg(2));
                    var cached = g.execute("return require 'lib'");
                    assertEquals(1, cached.narg());
                    assertSame(first.arg1(), cached.arg1());
                    for (int i = 1; i <= 2; i++) {
                        var args = g.execute("local f = require 'lib' return f(false, nil, 9, nil)");
                        assertEquals(target, 7, args.narg());
                        assertEquals(LuaValue.valueOf("lib"), args.arg1());
                        assertEquals(first.arg(2), args.arg(2));
                        assertEquals(i, args.arg(3).tolong());
                        assertEquals(LuaValue.FALSE, args.arg(4));
                        assertTrue(args.arg(5).isnil());
                        assertEquals(9, args.arg(6).tolong());
                        assertTrue(args.arg(7).isnil());
                    }
                    String load = "local loader = package.searchers[1]('main') return loader";
                    assertEquals(0, g.execute(load + "()").narg());
                    var nil = g.execute(load + "(nil)");
                    assertEquals(1, nil.narg());
                    assertTrue(nil.arg1().isnil());
                    var tail = g.execute(load + "(nil, false, nil)");
                    assertEquals(3, tail.narg());
                    assertTrue(tail.arg1().isnil());
                    assertEquals(LuaValue.FALSE, tail.arg(2));
                    assertTrue(tail.arg(3).isnil());
                    var added = g.execute("local f = package.searchers[1]('sum') return f(41, nil)");
                    assertEquals(3, added.narg());
                    assertEquals(42, added.arg1().tolong());
                    assertEquals(41, added.arg(2).tolong());
                    assertTrue(added.arg(3).isnil());
                } finally { g.close(); }
            }
        }
    }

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
