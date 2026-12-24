package com.nekolaska.ideprobe;

import com.nekolaska.editor.ModernHighlight;
import com.nekolaska.language.SemanticChecks;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkbenchSuggestionTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test public void sameLuaRevisionRechecksUnsavedJavaOverloads() throws Exception {
        var main = temp.newFile("main.lua").getCanonicalFile();
        var api = new java.io.File(temp.newFolder("java", "demo"), "Api.java").getCanonicalFile();
        String declaration = "package demo; public class Api { public static int lookup(int id) {return 1;} }";
        java.nio.file.Files.writeString(api.toPath(), declaration);
        String text = "-- 🙂\r\nimport 'demo.Api' as Api\r\nreturn Api.lookup(false)";
        var snapshot = new ModernHighlight(text);
        for (boolean fixed : new boolean[]{false, true, false}) {
            var drafts = java.util.Map.of(api, fixed ? declaration.replace("int id", "boolean id") : declaration);
            var check = WorkbenchCheck.run("lua", text, "%d %s", () -> false, snapshot,
                    WorkbenchCheck.Advice.ALL, main.getPath(),
                    new com.nekolaska.editor.EditorChecks.Project(main.getParentFile(), drafts));
            assertNull(check.error);
            assertEquals(fixed ? 0 : 1, check.findings.size());
            if (!fixed) assertEquals(text.indexOf("false"), check.findings.get(0).getStart());
        }
    }
    @Test public void typedCallErrorsRemainVisibleWithSuggestionsDisabled() {
        String text = "local function greet(name: String) end\ngreet(false)";
        var snapshot = new ModernHighlight(text);
        var check = WorkbenchCheck.run("lua", text, "%d %s", () -> false, snapshot,
                WorkbenchCheck.Advice.ERRORS_ONLY, "main.lua");
        assertTrue(check.available);
        assertTrue(check.error, check.error.contains("第 1 个参数 name"));
        assertEquals(text.indexOf("false"), snapshot.getAnalysis().getIssues().get(0).getOffset());
        assertEquals(1, check.modern.size());
    }

    @Test public void foldRangesComeFromTheHighlightedModernTree() {
        String text = "local function twice(n: Int): Int\r\n    return n * 2\r\nend\r\n";
        var snapshot = new ModernHighlight(text);
        assertFalse(snapshot.scan(() -> false).isEmpty());
        assertEquals(1, snapshot.getBlocks().size());
        var range = snapshot.getBlocks().get(0);
        assertEquals(0, range.getStart());
        assertEquals(text.lastIndexOf("end") + 3, range.getEnd());
    }

    @Test public void nativeBufferSharesAnalysisAndPreservesAdviceLevels() {
        String text = "local cached = 42\nlocal value = nil -- note\nprint(value)";
        var snapshot = new ModernHighlight(text);
        var all = WorkbenchCheck.run("lua", text, "%d %s", () -> false, snapshot, WorkbenchCheck.Advice.ALL, "main.lua");
        assertTrue(all.available);
        assertNull(all.error);
        assertEquals(2, all.findings.size());
        var rename = WorkbenchCheck.suggestion(all.findings.get(0), "unused", "remove");
        assertEquals("_cached", rename.getReplacement());
        assertEquals("unused", rename.getLabel());
        var hidden = WorkbenchCheck.run("lua", text, "%d %s", () -> false, snapshot,
                WorkbenchCheck.Advice.HIDE_UNUSED, "main.lua");
        assertEquals(1, hidden.findings.size());
        var issue = hidden.findings.get(0);
        assertEquals(SemanticChecks.Kind.REDUNDANT_NIL, issue.getKind());
        var fix = WorkbenchCheck.suggestion(issue, "unused", "remove");
        assertEquals("remove", fix.getLabel());
        assertEquals(text.indexOf('=' , text.indexOf("value")), issue.getStart());
        assertEquals(" = nil", fix.getExpected());
        assertEquals(fix.getExpected(), text.substring(fix.getStart(), issue.getEnd()));
        assertEquals("", fix.getReplacement());
        assertTrue(WorkbenchCheck.run("lua", text, "%d %s", () -> false, snapshot,
                WorkbenchCheck.Advice.ERRORS_ONLY, "main.lua").findings.isEmpty());
    }
}
