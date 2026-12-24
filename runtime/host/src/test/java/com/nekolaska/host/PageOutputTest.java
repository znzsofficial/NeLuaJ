package com.nekolaska.host;

import java.util.ArrayList;
import java.util.List;
import org.luajvm.core.LuaValue;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class PageOutputTest {
    @Test public void structuredLocationsComeFromTheVmCallerOnly() {
        var g = LuaTaskHost.newState();
        var events = new ArrayList<PageOutput.Event>();
        String path = "lib/" + "longName".repeat(12) + ".lua";
        try (var output = PageOutput.structured(events::add)) {
            g.runGuarded(() -> PageOutput.install(g, output));
            output.buildReport("report.lua:19: details");
            g.execute("print('main.lua:88: fake')");
            byte[] source = "-- 😀\r\nlocal function run()\r\nprint('other.lua:42: fake')\r\nend\r\nrun()".getBytes(UTF_8);
            for (String name : List.of("@" + path, "@../out.lua", "@C:/out.lua", "=fake.lua")) {
                var fn = g.withExecutionLock(() -> g.loadBytes(source, name, "t", g).arg1().checkfunction());
                g.invoke(fn, LuaValue.NONE);
            }
            assertEquals(6, events.size());
            assertEquals(new PageOutput.Event("report.lua:19: details", null, 0, false, true), events.get(0));
            assertEquals(new PageOutput.Event("main.lua:88: fake", null, 0, false, false), events.get(1));
            assertEquals(new PageOutput.Event("other.lua:42: fake", path, 3, false, false), events.get(2));
            for (var event : events.subList(3, events.size())) {
                assertNull(event.module());
                assertEquals(0, event.line());
            }
        } finally { g.close(); }
    }

    @Test public void truncationIsVisibleAndCannotConsumeTheErrorAllowance() {
        var events = new ArrayList<PageOutput.Event>();
        var errors = new ArrayList<Throwable>();
        var problem = new IllegalStateException("test");
        try (var output = PageOutput.structured(events::add, errors::add)) {
            output.buildReport("x".repeat(PageOutput.LINE_UNITS + 1));
            assertTrue(events.get(0).truncated());
            for (int i=0; i<PageOutput.EVENTS; i++) output.buildReport("next");
            assertEquals(PageOutput.EVENTS, events.size());
            var last = events.get(events.size() - 1);
            assertTrue(last.truncated());
            assertTrue(last.text().contains("上限"));
            for (int i=0; i<20; i++) output.report(problem);
            assertEquals(8, errors.size());
            assertSame(problem, errors.get(0));
        }
        var output = PageOutput.structured(events::add, errors::add);
        output.close();
        output.report(problem);
        assertEquals(8, errors.size());
    }

    @Test public void exhaustedTextLeavesRoomForOneNoticeWithinTheBudget() {
        var events = new ArrayList<PageOutput.Event>();
        try (var output = PageOutput.structured(events::add)) {
            for (int i=0; i<PageOutput.EVENTS; i++) output.buildReport("😀".repeat(1024));
            var last = events.get(events.size() - 1);
            assertTrue(last.truncated());
            assertTrue(last.text().contains("上限"));
            assertTrue(UTF_8.newEncoder().canEncode(last.text()));
            assertTrue(events.stream().mapToInt(event -> event.text().length()).sum() <= PageOutput.TOTAL_UNITS);
        }
    }

    @Test public void printUsesPageStringConversionAndReturnsNoValues() {
        var g = LuaTaskHost.newState();
        var lines = new ArrayList<String>();
        var output = new PageOutput(lines::add);
        try {
            assertEquals(0, g.execute("return print('silent')").narg());
            g.runGuarded(() -> PageOutput.install(g, output));
            assertEquals(0, g.execute("return print('题目', 7, false, nil)").narg());
            g.execute("print() local old=tostring tostring=function(x) return '['..old(x)..']' end print(8)");
            assertEquals(List.of("题目\t7\tfalse\tnil", "", "[8]"), lines);
            output.close();
            assertEquals(2, g.execute("local n=0 tostring=function(x) n=n+1 return 'v' end print(1,2) return n")
                    .arg1().toint());
            assertEquals(3, lines.size());
        } finally { g.close(); }
    }

    @Test public void parentAndChildShareCountAndTextBudgets() {
        var parent = LuaTaskHost.newState();
        var child = LuaTaskHost.newState();
        var lines = new ArrayList<String>();
        var output = new PageOutput(lines::add);
        try {
            parent.runGuarded(() -> PageOutput.install(parent, output));
            child.runGuarded(() -> PageOutput.install(child, output));
            parent.execute("print('parent')");
            child.execute("for i=1,100 do print(i) end");
            parent.execute("print('late')");
            assertEquals(PageOutput.EVENTS, lines.size());
            assertEquals("parent", lines.get(0));
            assertEquals("1", lines.get(1));
            lines.clear();
            var next = new PageOutput(lines::add);
            parent.runGuarded(() -> PageOutput.install(parent, next));
            String longText = "a".repeat(PageOutput.LINE_UNITS - 2) + "😀尾";
            parent.execute("for i=1,100 do print('" + longText + "') end");
            assertTrue(lines.get(0).endsWith("a…"));
            assertTrue(lines.stream().mapToInt(String::length).sum() <= PageOutput.TOTAL_UNITS);
            assertTrue(lines.size() < PageOutput.EVENTS);
        } finally { child.close(); parent.close(); }
    }

    @Test public void receiverFailureDoesNotFailThePage() {
        var g = LuaTaskHost.newState();
        var lines = new ArrayList<String>();
        var output = new PageOutput(text -> {
            lines.add(text);
            throw new IllegalStateException("receiver closed");
        });
        try {
            g.runGuarded(() -> PageOutput.install(g, output));
            assertEquals(42, g.execute("print('a') print('b') return 42").arg1().toint());
            assertEquals(List.of("a"), lines);
        } finally { g.close(); }
    }
}
