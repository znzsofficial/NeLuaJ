package com.nekolaska.ideprobe;

import com.nekolaska.editor.EditorDiagnostics;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class ProblemCountTest {
    @Test public void countsTrackLocalAndModuleUpdatesWithoutExportingCallbacks() {
        var state = new LuaDiagnostics();
        var doc = new Object();
        assertEquals(-1, state.problemCount());
        state.complete(doc, 0, WorkbenchCheck.UNAVAILABLE);
        assertEquals(-1, state.problemCount());
        state.complete(doc, 0, WorkbenchCheck.run("lua", "--!nelua\nreturn 1", "%d %s", () -> false));
        assertEquals(0, state.problemCount());
        var fix = new EditorDiagnostics.Fix(0, "m", "n", "替换");
        state.addLocal(new DiagnosticRegion(0, 1, DiagnosticRegion.SEVERITY_WARNING, 1L,
                new DiagnosticDetail("提示", "unused", null, null)), fix);
        state.setModules("m.unknown()", List.of(new EditorDiagnostics.MissingMember(2, 1, "unknown", "m.lua")),
                "%d %s", "%s %s");
        var items = state.problems(i -> "#" + i);
        assertEquals(2, state.problemCount());
        assertFalse(items.get(0).getError());
        assertSame(fix, items.get(0).getFix());
        assertSame(fix, state.problems(i -> "").get(0).getFix());
        assertNull(items.get(1).getFix());
        assertTrue(state.owns(fix, doc, 0));
        assertFalse(state.owns(fix, new Object(), 0));
        assertFalse(state.owns(fix, doc, 1));
        assertFalse(state.owns(new EditorDiagnostics.Fix(0, "m", "n", "替换"), doc, 0));
        assertTrue(items.get(1).getError());
        state.clearModules();
        assertEquals(1, state.problemCount());
        state.reset();
        assertFalse(state.owns(fix, doc, 0));
        assertEquals(-1, state.problemCount());
        state.complete(doc, 1, WorkbenchCheck.run("json", "", "%d %s", () -> false));
        assertEquals(1, state.problemCount());
        assertTrue(state.problems(i -> "").get(0).getError());
    }
}
