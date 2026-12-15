package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaMembers;
import com.nekolaska.editor.LegacyDiagnostics;
import com.nekolaska.editor.LuaSyntax;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luaj.LuaTable;
import org.luaj.LuaValue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class LuaDiagnosticsTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static DiagnosticRegion region(String text, LuaSyntax.Result result) {
        return LuaDiagnostics.region(text, result, "第 %d 行：%s");
    }

    @Test public void compilerErrorHasANativeDetailAndUtf16Range() {
        String source = "-- 中文😀\r\n  local x = )  \r\n";
        var result = LuaSyntax.check(source);
        var error = region(source, result);
        assertNotNull(error);
        assertEquals(DiagnosticRegion.SEVERITY_ERROR, error.severity);
        assertEquals("第 2 行：LuaJ++", error.detail.getBriefMessage());
        assertEquals(result.getMessage(), error.detail.getDetailedMessage());
        assertEquals("local x = )", source.substring(error.startIndex, error.endIndex));
        assertNull(error.detail.getQuickfixes());
    }

    @Test public void menuOrdersProblemsAndDropsCallbacksOnReset() {
        var state = new LuaDiagnostics();
        var second = region("print(1)\nlocal x=)", LuaSyntax.check("print(1)\nlocal x=)"));
        var first = region("local y=)", LuaSyntax.check("local y=)"));
        state.addLocal(second);
        state.addLocal(first);
        var rows = state.problems(i -> "offset " + i);
        assertEquals(2, rows.size());
        assertEquals(0, rows.get(0).getOffset());
        assertTrue(rows.get(0).getLabel().startsWith("offset 0"));
        assertThrows(UnsupportedOperationException.class, rows::clear);
        state.reset();
        assertEquals(2, rows.size());
        assertTrue(state.problems(i -> "").isEmpty());

        var legacy = LegacyDiagnostics.problems(rows);
        assertEquals(2, legacy.rawlen());
        assertEquals(rows.get(0).getOffset(), legacy.get(1).get("offset").checkint());
        assertEquals(rows.get(1).getLabel(), legacy.get(2).get("label").checkjstring());
        assertNull(LegacyDiagnostics.problems(null));
        assertEquals(0, LegacyDiagnostics.problems(state.problems(i -> "")).rawlen());
    }

    @Test public void trailingBlankLineAnchorsAtLastCompleteCodePoint() {
        String source = "a\r\n😀 \n\t\n";
        var result = new LuaSyntax.Result(LuaSyntax.Status.ERROR, 4, "unexpected EOF");
        var error = region(source, result);
        assertEquals("😀", source.substring(error.startIndex, error.endIndex));
        assertEquals("第 4 行：LuaJ++", error.detail.getBriefMessage());
    }

    @Test public void neverInventsLocationsForMissingOrInvalidDiagnostics() {
        assertNull(region("return", LuaSyntax.check("return")));
        assertNull(region("x", LuaSyntax.check("\u0000")));
        for (int line : new int[]{0, 3, 9999}) {
            assertNull(region("one\ntwo", new LuaSyntax.Result(LuaSyntax.Status.ERROR, line, "error")));
        }
        assertNull(region("  \t", new LuaSyntax.Result(LuaSyntax.Status.ERROR, 1, "error")));
    }

    private static LuaTable issue(int offset, String symbol, int line) {
        var item = new LuaTable();
        item.set("relative", "app/tasks.lua");
        item.set("symbol", symbol);
        item.set("offset", offset);
        item.set("line", line);
        return item;
    }

    private static void publish(LuaDiagnostics state, String source, LuaTable issues) {
        state.setModules(source, LegacyDiagnostics.members(issues), "第 %d 行：%s", "%s 未导出函数 %s");
    }

    @Test public void moduleBoundaryCopiesOnlyRawConfirmedRows() {
        var rows = new LuaTable();
        var original = issue(6, "loda", 1);
        rows.set(1, original);
        rows.set(2, issue(6, "x".repeat(129), 1));
        var decoded = LegacyDiagnostics.members(rows);
        original.set("symbol", "other");
        assertEquals(1, decoded.size());
        assertEquals("loda", decoded.get(0).getSymbol());
        assertTrue(LegacyDiagnostics.members(null).isEmpty());
    }

    @Test public void realModuleReportUsesUnsavedSourceAndTemplateExports() throws IOException {
        Path root = temp.getRoot().getCanonicalFile().toPath();
        Path main = Files.writeString(root.resolve("main.lua"), "-- disk");
        String template = Files.readString(Path.of("src/main/assets/templates/list/files/app/tasks.lua.tpl"));
        Path module = Files.createDirectory(root.resolve("app")).resolve("tasks.lua");
        Files.writeString(module, template.replace("{{packageNameLua}}", "'demo'"));
        String source = "-- 中文😀\r\nlocal Tasks=require('app.tasks')\nTasks.load()\nTasks.loda()";
        var state = new LuaDiagnostics();
        publish(state, source, LuaMembers.diagnose(root.toString(), main.toString(), source).checktable());
        var regions = state.snapshot().getRegions();
        assertEquals(1, regions.size());
        var item = regions.get(0);
        assertEquals(source.indexOf("loda"), item.startIndex);
        assertEquals(item.startIndex + 4, item.endIndex);
        assertEquals("第 4 行：LuaJ++", item.detail.getBriefMessage());
        assertEquals("app/tasks.lua 未导出函数 loda", item.detail.getDetailedMessage());
        assertEquals("-- disk", Files.readString(main));
    }

    @Test public void partialReportMarksOnlyTheTwoConfirmedNamesInUtf16() {
        String source = "-- 中文😀\r\nTasks.loda()\nTasks:read()";
        var state = new LuaDiagnostics();
        var issues = new LuaTable();
        issues.set("partial", LuaValue.TRUE);
        issues.set(1, issue(source.indexOf("loda"), "loda", 2));
        issues.set(2, issue(source.indexOf("read"), "read", 3));
        publish(state, source, issues);
        var names = state.snapshot().getRegions();
        assertEquals(2, names.size());
        var first = names.get(0);
        assertEquals("loda", source.substring(first.startIndex, first.endIndex));
        assertEquals(DiagnosticRegion.SEVERITY_ERROR, first.severity);
        assertEquals("第 2 行：LuaJ++", first.detail.getBriefMessage());
        assertEquals("app/tasks.lua 未导出函数 loda", first.detail.getDetailedMessage());
        var second = names.get(1);
        assertEquals("read", source.substring(second.startIndex, second.endIndex));
        assertNotEquals(first.id, second.id);
    }

    @Test public void syntaxAndModuleReportsCanArriveInEitherOrderAndExpireSeparately() {
        String source = "Tasks.loda()\nlocal x = )";
        var syntax = region(source, LuaSyntax.check(source));
        assertNotNull(syntax);
        var issues = new LuaTable();
        issues.set(1, issue(source.indexOf("loda"), "loda", 1));
        var state = new LuaDiagnostics();
        publish(state, source, issues);
        state.setSyntax(syntax);
        var both = state.snapshot();
        assertEquals(2, both.getRegions().size());
        state.clearModules();
        assertEquals(1, state.snapshot().getRegions().size());
        assertSame(syntax, state.snapshot().getRegions().get(0));
        publish(state, source, issues);
        publish(state, source, issues);
        assertEquals(2, state.snapshot().getRegions().size());
        state.setSyntax(null);
        assertEquals(1, state.snapshot().getRegions().size());
        publish(state, source, new LuaTable());
        assertNull(state.snapshot());
        state.setSyntax(syntax);
        publish(state, source, issues);
        state.reset();
        assertNull(state.snapshot());
        assertEquals(2, both.getRegions().size());
    }

    @Test public void noStaleOrPartialIdentifierRangesAndNoOversizeReports() {
        var state = new LuaDiagnostics();
        var issues = new LuaTable();
        issues.set(1, issue(6, "loda", 1));
        for (String text : new String[]{"Tasks.load()", "Tasks.loda2()", "Tasks_loda()",
                "Tasks.lod", "Tasks.loda()" + " ".repeat(512 * 1024)}) {
            publish(state, text, issues);
            assertNull(state.snapshot());
        }
        issues.set(1, issue(-1, "loda", 1));
        issues.set(2, issue(Integer.MAX_VALUE, "loda", 1));
        issues.set(3, issue(6, "loda()", 1));
        issues.set(4, issue(6, "", 1));
        issues.set(5, issue(6, "loda", 0));
        issues.set(6, LuaValue.TRUE);
        publish(state, "Tasks.loda()", issues);
        assertNull(state.snapshot());
        String call = "Tasks.loda()\n";
        for (int i = 0; i < 65; i++) issues.set(i + 1, issue(i * call.length() + 6, "loda", i + 1));
        publish(state, call.repeat(65), issues);
        assertEquals(64, state.snapshot().getRegions().size());
    }
}
