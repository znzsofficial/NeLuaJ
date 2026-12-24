package com.nekolaska.ideprobe;

import org.junit.Test;
import static org.junit.Assert.*;

public class WorkbenchCheckTest {
    private WorkbenchCheck check(String ext, String text) {
        return WorkbenchCheck.run(ext, text, "Line %d · %s", () -> false);
    }

    @Test public void layoutWarningsFollowTheFileAndAdvicePreference() {
        String code = "--!nelua\nreturn {'Text',textColour='#112233'}";
        assertTrue(check("lua", code).findings.isEmpty());
        var result = WorkbenchCheck.run("lua", code, "%d %s", () -> false, null,
                WorkbenchCheck.Advice.ALL, "/p/res/layout/main.lua");
        assertNull(result.error);
        assertEquals("textColor", result.findings.get(0).getReplacement());
        assertTrue(WorkbenchCheck.run("lua", code, "%d %s", () -> false, null,
                WorkbenchCheck.Advice.ERRORS_ONLY, "/p/res/layout/main.lua").findings.isEmpty());
    }

    @Test public void suggestionsUseOriginalOffsetsAndNeverBlockRun() {
        for (String header : new String[]{"", "--!nelua\n"}) {
            String source = header + "local username='😀'\nprint(usernmae)";
            var checked = check("lua", source);
            assertNull(checked.error);
            assertEquals(1, checked.findings.size());
            var fix = checked.findings.get(0);
            assertEquals(source.indexOf("usernmae"), fix.getStart());
            assertEquals("username", fix.getReplacement());
            assertTrue(check("lua", source.replace("usernmae", "username")).findings.isEmpty());
        }
    }

    @Test public void adviceLevelsKeepCompilerErrorsAndNeverMutateResults() {
        String code = "--!nelua\nlocal unused=1 return {a=1,a=2}";
        assertEquals(2, check("lua", code).findings.size());
        for (int level = 0; level <= 2; level++) {
            var advice = WorkbenchCheck.Advice.fromSetting(level);
            var result = WorkbenchCheck.run("lua", code, "%d %s", () -> false, null, advice, "");
            assertNull(result.error);
            assertEquals(level, result.findings.size());
            if (level == 1) assertEquals("a", result.findings.get(0).getText());
            assertNotNull(WorkbenchCheck.run("lua", "--!nelua\nlocal a: Int='x'", "%d %s",
                    () -> false, null, advice, "").error);
        }
    }

    @Test public void modernOptInReportsOriginalPositionsAndMultipleIssues() {
        String code = "--!nelua\r\n-- 😀\r\nlocal v: number = 'bad'\r\nlocal t: string = false";
        var result = check("lua", code);
        assertEquals(2, result.modern.size());
        var list = new LuaDiagnostics();
        result.modern.forEach(list::addLocal);
        var rows = list.problems(index -> "@" + index);
        assertTrue(rows.get(0).getLabel().contains("number"));
        assertTrue(rows.get(1).getLabel().contains("boolean"));
        assertEquals("Line 3 · NeLua", result.region.detail.getBriefMessage());
        assertEquals(code.indexOf("'bad'"), result.region.startIndex);
        assertEquals(code.indexOf("false"), result.modern.get(1).startIndex);
        assertTrue(check("lua", code.substring(10)).modern.isEmpty());
        assertNull(check("lua", "--!nelua\nlocal t: table? = nil\nreturn t?.x ?? false").error);
        assertNotNull(check("lua", "--!nelua\nlocal t:").error);
    }

    @Test public void configUsesDecodedKeysButHighlightsOriginalBuffer() {
        String source = "{\"appName\":\"演示😀\",\"packageName\":\"org.test\",\r\n"
                + "\"other\":{\"api.url\":0},\"endpoints\":{\r\n\"api\\u002eurl\":\"http://example.org\"}}";
        assertNull(check("json", source).error);
        var result = WorkbenchCheck.run("json", source, "%d %s", () -> false, null,
                WorkbenchCheck.Advice.ALL, "/p/nelua.json");
        assertTrue(result.error.startsWith("3: "));
        assertEquals("\"api\\u002eurl\"", source.substring(result.region.startIndex, result.region.endIndex));
        assertNull(WorkbenchCheck.run("json", source.replace("http:", "https:"), "%d %s", () -> false,
                null, WorkbenchCheck.Advice.ALL, "/p/nelua.json").error);
        assertNull(WorkbenchCheck.run("json", source, "%d %s", () -> false, null,
                WorkbenchCheck.Advice.ALL, "/p/othernelua.json").error);
    }

    @Test public void jsonUsesItsOwnDetailAndErrorOffset() {
        String text = "{ \"😀\":1,\r\n \"b\": ] }";
        var result = check("json", text);
        assertTrue(result.available);
        assertTrue(result.error.startsWith("2: "));
        assertEquals("Line 2 · JSON", result.region.detail.getBriefMessage());
        assertEquals("]", text.substring(result.region.startIndex, result.region.endIndex));
        var corrected = check("json", text.replace("]", "true"));
        assertTrue(corrected.available);
        assertNull(corrected.error);
        assertNull(corrected.region);
        assertNotNull(check("json", "").error);
        assertNull(check("json", "").region);
    }

    @Test public void completedReportRequiresTheSameBufferAndVersion() {
        var state = new LuaDiagnostics();
        var document = new Object();
        var report = check("json", "{}");
        state.complete(document, 7, report);
        assertSame(report, state.completed(document, 7));
        assertNull(state.completed(document, 8));
        assertNull(state.completed(new Object(), 7));
        state.reset();
        assertNull(state.completed(document, 7));
        state.complete(document, 8, WorkbenchCheck.UNAVAILABLE);
        assertFalse(state.completed(document, 8).available);
    }

    @Test public void menuKeepsErrorsWithoutARangeAndShowsJsonDetails() {
        var state = new LuaDiagnostics();
        var empty = check("json", "");
        state.complete(new Object(), 1, empty);
        var problems = state.problems(i -> "@" + i);
        assertEquals(1, problems.size());
        assertEquals(0, problems.get(0).getOffset());
        assertEquals(empty.error, problems.get(0).getLabel());
        state.reset();
        assertTrue(state.problems(i -> "").isEmpty());
        var invalid = check("json", "[}");
        state.setSyntax(invalid.region);
        state.complete(new Object(), 1, invalid);
        var rows = state.problems(i -> "@" + i);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).getLabel().endsWith(invalid.region.detail.getDetailedMessage().toString()));
    }

    @Test public void unavailableNeverMeansCleanAndLuaStaysSeparate() {
        for (String ext : new String[]{"xml", "jsonc", "aly", "txt", ""})
            assertFalse(check(ext, "{}").available);
        assertFalse(check("json", " ".repeat(131073)).available);
        assertTrue(check("lua", "return 1").available);
        assertNotNull(check("json", "return 1").error);
        assertNotNull(check("lua", "local x = )").error);
    }
}
