package com.nekolaska.ideprobe;

import org.junit.Test;
import static org.junit.Assert.*;

public class WorkbenchCheckTest {
    private WorkbenchCheck check(String ext, String text) {
        return WorkbenchCheck.run(ext, text, "Line %d · %s", () -> false);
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

    @Test public void modernOptInReportsOriginalPositionsAndMultipleIssues() {
        String code = "--!nelua\r\n-- 😀\r\nlocal v: number = 'bad'\r\nlocal t: string = false";
        var result = check("lua", code);
        assertEquals(2, result.modern.size());
        var list = new LuaDiagnostics();
        result.modern.forEach(list::addModern);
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

    @Test public void unavailableNeverMeansCleanAndLuaStaysSeparate() {
        for (String ext : new String[]{"xml", "jsonc", "aly", "txt", ""})
            assertFalse(check(ext, "{}").available);
        assertFalse(check("json", " ".repeat(131073)).available);
        assertTrue(check("lua", "return 1").available);
        assertNotNull(check("json", "return 1").error);
        assertNotNull(check("lua", "local x = )").error);
    }
}
