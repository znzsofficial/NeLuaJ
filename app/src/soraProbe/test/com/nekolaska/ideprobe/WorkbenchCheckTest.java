package com.nekolaska.ideprobe;

import org.junit.Test;
import static org.junit.Assert.*;

public class WorkbenchCheckTest {
    private WorkbenchCheck check(String ext, String text) {
        return WorkbenchCheck.run(ext, text, "Line %d · %s", () -> false);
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
