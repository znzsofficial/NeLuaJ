package com.nekolaska.embedded;

import org.junit.Test;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class ScriptDebugSessionTest {
    @Test public void stopAcknowledgementAllowsImmediateRestart() throws Exception {
        var events = new LinkedBlockingQueue<Object>();
        for (int i = 0; i < 32; i++) {
            try (var debug = new ScriptDebugSession("main.lua", "local n=1\nreturn n", 1, events::add, events::add)) {
                debug.start();
                assertTrue(event(events) instanceof ScriptDebugSession.Snapshot);
                debug.stopWhenReleased(() -> events.add("released"));
                assertEquals("released", event(events));
            }
        }
    }

    @Test public void tailCallOverReturnsToCallerInBothModes() throws Exception {
        String code = "local function b(x)\n local y=x+1\n return y\nend\nlocal function a(x)\n return b(x)\nend\nlocal n=a(41)\nreturn n";
        for (boolean project : new boolean[]{true, false}) {
            var events = new LinkedBlockingQueue<Object>();
            try (var debug = new ScriptDebugSession("main.lua", Map.of("main.lua", code), Map.of("main.lua", Set.of(6)),
                    project, events::add, events::add)) {
                debug.start();
                assertEquals(6, ((ScriptDebugSession.Snapshot) event(events)).line);
                assertTrue(debug.stepOver());
                assertEquals(9, ((ScriptDebugSession.Snapshot) event(events)).line);
                assertTrue(debug.resume());
                assertEquals("返回值：42", event(events));
            }
        }
    }
    @Test public void stepModesRespectCalledModulesAndExplicitBreakpoints() throws Exception {
        var sources = Map.of("entry.lua", "local inc=require('maths')\nlocal result=inc(41)\nreturn result",
                "maths.lua", "local function inc(n)\n  local value=n\n  value=value+1\n  return value\nend\nreturn inc");
        for (int mode = 0; mode < 3; mode++) {
            var events = new LinkedBlockingQueue<Object>();
            var points = mode == 2 ? Map.of("entry.lua", Set.of(2), "maths.lua", Set.of(3)) : Map.of("entry.lua", Set.of(2));
            try (var debug = new ScriptDebugSession("entry.lua", sources, points, true, events::add, events::add)) {
                assertFalse(debug.stepOut());
                debug.start();
                assertEquals(2, ((ScriptDebugSession.Snapshot) event(events)).line);
                assertTrue(mode == 0 ? debug.step() : debug.stepOver());
                var at = (ScriptDebugSession.Snapshot) event(events);
                if (mode != 1) {
                    assertEquals("maths.lua", at.path);
                    assertEquals(mode == 0 ? 2 : 3, at.line);
                    assertTrue(debug.stepOut());
                    at = (ScriptDebugSession.Snapshot) event(events);
                }
                assertEquals("entry.lua", at.path);
                assertEquals(3, at.line);
                assertTrue(debug.resume());
                assertEquals("返回值：42", event(events));
            }
        }
    }
    @Test public void stepFromTypedModuleToCallerWithExactFileAndLocal() throws Exception {
        var events = new LinkedBlockingQueue<Object>();
        var sources = Map.of(
                "entry.lua", "local inc = require('maths')\nlocal result = inc(41)\nreturn result",
                "maths/init.lua", "local function inc(n: Int): Int\n  local value = n\n  value += 1\n  return value\nend\nreturn inc");
        try (var debug = new ScriptDebugSession("entry.lua", sources,
                Map.of("maths/init.lua", Set.of(3), "entry.lua", Set.of(3)), true, events::add, events::add)) {
            debug.start();
            var first = (ScriptDebugSession.Snapshot) event(events);
            assertEquals("maths/init.lua", first.path);
            assertEquals(3, first.line);
            assertTrue(first.frames.get(0).locals.stream().anyMatch(v -> v.name.equals("value") && v.value.equals("41")));
            assertEquals("entry.lua", first.frames.get(1).path);
            assertTrue(debug.step());
            assertEquals(4, ((ScriptDebugSession.Snapshot) event(events)).line);
            assertTrue(debug.resume());
            assertEquals("entry.lua", ((ScriptDebugSession.Snapshot) event(events)).path);
            assertTrue(debug.resume());
            assertEquals("返回值：42", event(events));
        }
    }

    @Test public void projectVmUsesOnlyBundledSourcesAndNoHostBindings() throws Exception {
        var events = new LinkedBlockingQueue<Object>();
        var files = Map.of("entry.lua", "assert(not java and not activity and not ui)\n" +
                "local a=require('a')\nassert(a==require('a'))\nreturn a.x", "a.lua", "return {x=19}");
        try (var debug = new ScriptDebugSession("entry.lua", files, Map.of("entry.lua", Set.of(99)), true,
                events::add, events::add)) {
            debug.start();
            assertEquals("返回值：19", event(events));
        }
        // APPLICATION rejects these globals before a VM can execute the chunk.
        for (String name : new String[]{"io", "os", "load", "package"}) {
            try (var debug = new ScriptDebugSession("entry.lua", Map.of("entry.lua", "return " + name),
                    Map.of("entry.lua", Set.of(99)), true, events::add, events::add)) {
                debug.start();
                String result = (String) event(events);
                assertTrue(result, result.contains("entry.lua:1") && result.contains(name));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> new ScriptDebugSession("entry.lua", files,
                Map.of("other.lua", Set.of(1)), true, events::add, events::add));
        assertThrows(IllegalArgumentException.class, () -> new ScriptDebugSession("entry.lua",
                Map.of("entry.lua", "return 1", "../outside.lua", "return 2"), Map.of(), true, events::add, events::add));
    }

    private static Object event(LinkedBlockingQueue<Object> events) throws InterruptedException {
        Object result = events.poll(10, TimeUnit.SECONDS);
        assertNotNull("debugger did not reply", result);
        return result;
    }

    @Test public void uncaughtAndCompileErrorsNavigateOnlyToSnapshotLocations() throws Exception {
        var events = new LinkedBlockingQueue<Object>();
        for (String source : new String[]{
                "local value = nil\nreturn value.missing",
                "local value = 1\nreturn io"}) {
            var files = Map.of("main.lua", "local value = require('child')\nreturn value", "child.lua", source);
            try (var debug = new ScriptDebugSession("main.lua", files, Map.of("main.lua", Set.of(99)), true,
                    events::add, events::add)) {
                debug.start();
                var result = (String) event(events);
                assertEquals(result, "child.lua", debug.errorPath());
                assertEquals(result, 2, debug.errorLine());
            }
        }
        try (var debug = new ScriptDebugSession("main.lua", "print('main.lua:1: example')", 99,
                events::add, events::add)) {
            debug.start();
            assertTrue(((String) event(events)).contains("main.lua:1: example"));
            assertNull(debug.errorPath());
            assertEquals(0, debug.errorLine());
        }
    }

    private static String run(String source) throws InterruptedException {
        var events = new LinkedBlockingQueue<Object>();
        try (var debug = new ScriptDebugSession("entry.lua", source, 999, events::add, events::add)) {
            debug.start();
            return (String) event(events);
        }
    }

    @Test public void lineBreakpointSeesTheLocalAndCanStepAndResume() throws Exception {
        var events = new LinkedBlockingQueue<Object>();
        String path = "scripts/示例.lua";
        String text = "local x = 40\nx = x + 2\nprint(x)\nreturn x";
        try (var debug = new ScriptDebugSession(path, text, 2, events::add, events::add)) {
            assertFalse(debug.resume());
            debug.start();
            var first = (ScriptDebugSession.Snapshot) event(events);
            assertEquals(path, first.path);
            assertEquals(2, first.line);
            assertTrue(first.frames.get(0).locals.stream().anyMatch(v -> "x".equals(v.name) && "40".equals(v.value)));
            assertTrue(debug.step());
            assertEquals(3, ((ScriptDebugSession.Snapshot) event(events)).line);
            assertTrue(debug.resume());
            assertEquals("42\n返回值：42", event(events));
            assertFalse(debug.resume());
        }
    }

    @Test public void noLoaderJavaIoOrImplicitStringMethodsAndNoStateSharing() throws Exception {
        assertEquals("返回值：42", run("assert(not java and not luajava and not io and not os and not debug " +
            "and not require and not load and not loadfile and not dofile and not package and not coroutine " +
            "and not activity and not string and not table and not utf8)\n" +
            "shared = 123\nreturn math.floor(42.5)"));
        assertEquals("返回值：nil", run("return shared"));
        assertTrue(run("return ('text'):sub(1)").contains("脚本错误"));
        assertTrue(run("return )").contains("脚本错误"));
    }

    @Test public void boundedOutputAndRunawayComputationTerminate() throws Exception {
        String result = run("for i=1,500 do print(i, 'xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx') end return 123");
        assertTrue(result.length() <= 4096);
        assertTrue(result.endsWith("返回值：123"));
        String stopped = run("while true do end");
        assertTrue(stopped, stopped.contains("指令") || stopped.contains("超时"));
    }

    @Test public void invalidPathsAndOversizeInputNeverStart() {
        for (String path : new String[]{"../main.lua", "/main.lua", "C:/test.lua", "a\\b.lua", "a.lua\n.lua"})
            assertThrows(IllegalArgumentException.class,
                () -> new ScriptDebugSession(path, "return 1", 0, a -> {}, b -> {}));
        assertThrows(IllegalArgumentException.class, () ->
            new ScriptDebugSession("a.lua", "x".repeat(131073), 0, a -> {}, b -> {}));
        var debug = new ScriptDebugSession("a.lua", "return 1", 0, a -> fail(), b -> fail());
        debug.close();
        assertThrows(IllegalStateException.class, debug::start);
    }
}
