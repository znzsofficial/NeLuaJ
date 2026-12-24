package com.nekolaska.host;

import org.junit.Test;
import org.luajvm.core.LuaValue;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

import static org.junit.Assert.*;

public class VmDebuggerTest {
    private static java.util.List<VmDebugger.Snapshot> over(String source, int line) {
        var stops = new java.util.ArrayList<VmDebugger.Snapshot>();
        var ref = new VmDebugger[1];
        try (var vm = new VmDebugger(Map.of("src/main.lua", Set.of(line)), pause -> {
            stops.add(pause);
            assertTrue(ref[0].advance(stops.size() == 1 ? VmDebugger.Motion.OVER : VmDebugger.Motion.CONTINUE));
        })) {
            ref[0] = vm;
            run(vm, source);
        }
        return stops;
    }

    @Test public void tailReplacementIsNotTheOriginalInvocation() {
        var stops = over("local function b(x)\n local y=x+1\n return y\nend\nlocal function a(x)\n return b(x)\nend\nlocal n=a(41)\nreturn n", 6);
        assertEquals(9, stops.get(1).line());
        assertEquals(stops.get(0).frames().get(1).invocation(), stops.get(1).frames().get(0).invocation());
        var recursive = over("local function f(n)\n if n==0 then return 42 end\n return f(n-1)\nend\nlocal n=f(1)\nreturn n", 3);
        assertEquals(6, recursive.get(1).line());
    }

    @Test public void sameNameAndSlotDoNotImplySameDeclaration() {
        var stops = over("local y=0\ndo local x=1\n y=x end do local x=2\n y=x end\nreturn y", 3);
        var a = stops.get(0).frames().get(0);
        var b = stops.get(1).frames().get(0);
        assertEquals(a.invocation(), b.invocation());
        assertEquals(a.declarations().get(0), b.declarations().get(0));
        assertNotEquals(a.declarations().get(1), b.declarations().get(1));
    }

    @Test public void localOverflowIsReported() {
        var frame = over("local a,b,c,d,e,f,g,h,i,j,k,l,m,n,o,p\nlocal answer=42\nreturn answer", 3).get(0).frames().get(0);
        assertEquals(16, frame.locals().size());
        assertTrue(frame.localsTruncated());
    }
    private static long run(VmDebugger debug, String source) {
        var state = LuaTaskHost.newState();
        try {
            var chunk = LuaTaskHost.load(state, "src/main.lua", source);
            debug.install(state);
            return state.invoke(chunk, LuaValue.NONE).arg1().tolong();
        } finally {
            state.close();
        }
    }

    @Test public void exactPathPauseSnapshotStepAndResume() throws Exception {
        var events = new LinkedBlockingQueue<VmDebugger.Snapshot>();
        var executor = Executors.newSingleThreadExecutor();
        try (var debug = new VmDebugger(Map.of("main.lua", Set.of(1), "src/main.lua", Set.of(4)), events::add)) {
            assertFalse(debug.resume());
            var result = executor.submit(() -> run(debug, """
                    local label = "hello"
                    local function inc(n)
                      local t = {}
                      n = n + 1
                      return n
                    end
                    local answer = inc(41)
                    return answer
                    """));
            var pause = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(pause);
            assertEquals("src/main.lua", pause.path());
            assertEquals(4, pause.line());
            assertEquals(2, pause.frames().size());
            assertEquals(7, pause.frames().get(1).line());
            assertTrue(pause.frames().get(1).locals().contains(new VmDebugger.Local("label", "\"hello\"", "string")));
            var before = pause.frames().get(0).locals();
            assertTrue(before.contains(new VmDebugger.Local("n", "41", "integer")));
            assertTrue(before.contains(new VmDebugger.Local("t", "{}", "table")));
            assertThrows(UnsupportedOperationException.class, before::clear);
            assertTrue(debug.step());
            var step = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(step);
            assertEquals(5, step.line());
            assertTrue(step.frames().get(0).locals().contains(new VmDebugger.Local("n", "42", "integer")));
            assertTrue(debug.resume());
            assertEquals(42L, result.get(5, TimeUnit.SECONDS).longValue());
            assertTrue(before.contains(new VmDebugger.Local("n", "41", "integer")));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void rawTableSnapshotsAreBoundedAndNeverExecuteMetamethods() throws Exception {
        var events = new LinkedBlockingQueue<VmDebugger.Snapshot>();
        var executor = Executors.newSingleThreadExecutor();
        try (var debug = new VmDebugger(Map.of("src/main.lua", Set.of(8)), events::add)) {
            var result = executor.submit(() -> run(debug, """
                    local calls = 0
                    local function fired() calls = calls + 1 end
                    local item = {3, nested = {label = "hello"}}
                    item.self = item
                    setmetatable(item, {__pairs = fired, __tostring = fired, __index = fired})
                    local many = {}
                    for i = 1, 200 do many[i] = i end
                    item[1] = 9
                    return calls
                    """));
            var locals = events.poll(5, TimeUnit.SECONDS).frames().get(0).locals();
            String item = locals.stream().filter(l -> l.name().equals("item")).findFirst().orElseThrow().value();
            var children = locals.stream().filter(l -> l.name().equals("item")).findFirst().orElseThrow().children();
            assertThrows(UnsupportedOperationException.class, children::clear);
            assertTrue(children.contains(new VmDebugger.Local("[1]", "3", "integer")));
            assertTrue(children.contains(new VmDebugger.Local("[\"self\"]", "<cycle>", "table")));
            var nested = children.stream().filter(l -> l.name().equals("[\"nested\"]")).findFirst().orElseThrow();
            assertEquals("\"hello\"", nested.children().get(0).value());
            assertTrue(item, item.contains("[1] = 3"));
            assertTrue(item, item.contains("[\"nested\"] = {[\"label\"] = \"hello\"}"));
            assertTrue(item, item.contains("[\"self\"] = <cycle>"));
            String many = locals.stream().filter(l -> l.name().equals("many")).findFirst().orElseThrow().value();
            assertTrue(many, many.endsWith("…}") && many.length() < 240);
            assertTrue(debug.resume());
            assertEquals(0L, result.get(5, TimeUnit.SECONDS).longValue());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void stepOutUsesActualFramesBeyondVisibleStack() {
        var stops = new java.util.ArrayList<Integer>();
        var ref = new VmDebugger[1];
        try (var debug = new VmDebugger(Map.of("src/main.lua", Set.of(2)), pause -> {
            stops.add(pause.line());
            if (stops.size() <= 20) assertTrue(ref[0].resume());
            else if (stops.size() == 21) {
                assertEquals(16, pause.frames().size());
                assertTrue(pause.framesTruncated());
                assertTrue(ref[0].advance(VmDebugger.Motion.OUT));
            } else assertTrue(ref[0].resume());
        })) {
            ref[0] = debug;
            assertEquals(20, run(debug, """
                    local function recurse(n)
                      if n == 0 then return 0 end
                      local x = recurse(n-1)
                      return x+1
                    end
                    local answer = recurse(20)
                    return answer
                    """));
            assertEquals(22, stops.size());
            assertEquals(4, stops.get(21).intValue());
        }
    }

    @Test public void stopReleasesPausedWorkerAndDoesNotResume() throws Exception {
        var events = new LinkedBlockingQueue<VmDebugger.Snapshot>();
        var executor = Executors.newSingleThreadExecutor();
        try (var debug = new VmDebugger(Map.of(), events::add)) {
            var result = executor.submit(() -> run(debug, "local x = 1\nreturn x"));
            assertNotNull(events.poll(5, TimeUnit.SECONDS));
            debug.stop();
            assertTrue(debug.stopped());
            assertFalse(debug.resume());
            var exception = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            assertTrue(exception.getCause() instanceof VmDebugger.Stopped);
            assertFalse(((VmDebugger.Stopped) exception.getCause()).limitExceeded());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test(timeout = 15000) public void instructionLimitAlsoAppliesWhenNoBreakpointCanMatch() {
        try (var debug = new VmDebugger(Map.of("other.lua", Set.of(1)), ignored -> fail())) {
            var limit = assertThrows(VmDebugger.Stopped.class, () -> run(debug, "while true do end"));
            assertTrue(limit.limitExceeded());
            assertTrue(debug.stopped());
        }
    }
}
