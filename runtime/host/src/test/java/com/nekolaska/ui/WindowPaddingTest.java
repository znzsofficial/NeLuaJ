package com.nekolaska.ui;

import org.junit.Test;
import org.luajvm.vm.LuaPlatform;
import static com.nekolaska.ui.WindowPadding.Options;
import static org.junit.Assert.*;

public class WindowPaddingTest {
    private final WindowPadding bars = new WindowPadding(8, 46, 10, 24);

    @Test public void embeddedPreviewHonorsTheExportTargetEvenWhenScriptDisablesEdge() {
        var preview = new WindowPadding.EdgePolicy(false, 35);
        assertTrue(preview.enabled(36, false));
        assertFalse(preview.enabled(34, false));
        assertTrue(preview.enabled(34, true));
        assertFalse(new WindowPadding.EdgePolicy(true, 34).enabled(36, false));
        assertFalse(new WindowPadding.EdgePolicy(false, 0).enabled(36, false));
    }

    @Test public void edgeEnforcementDependsOnBothDeviceAndInstalledHostTarget() {
        assertFalse(WindowPadding.enforced(34, 36));
        assertFalse(WindowPadding.enforced(35, 34));
        assertFalse(WindowPadding.enforced(36, 34));
        assertTrue(WindowPadding.enforced(35, 35));
        assertTrue(WindowPadding.enforced(35, 36));
        assertTrue(WindowPadding.enforced(36, 35));
        assertTrue(WindowPadding.enforced(36, 36));
    }

    @Test public void appCompatOffsetsAndResizedImeCountExactlyOnceAcrossNavigationModes() {
        for (int bottom : new int[]{16, 144}) {
            var system = new WindowPadding(0, 84, 0, bottom);
            var fits = WindowPadding.consumed(1080, 2400, 0, 84, 1080, 2400 - 84 - bottom);
            assertEquals(WindowPadding.NONE, system.remaining(Options.ALL, 0, fits));
            assertEquals(new WindowPadding(0, 0, 0, 750 - bottom), system.remaining(Options.ALL, 750, fits));
            var resize = WindowPadding.consumed(1080, 2400, 0, 84, 1080, 2400 - 84 - 750);
            assertEquals(WindowPadding.NONE, system.remaining(Options.ALL, 750, resize));
            var full = WindowPadding.consumed(1080, 2400, 0, 0, 1080, 2400);
            assertEquals(system, system.remaining(Options.ALL, 0, full));
            assertEquals(new WindowPadding(0, 84, 0, 750), system.remaining(Options.ALL, 750, full));
        }
    }

    @Test public void landscapeThreeButtonSideAndCutoutStayPhysicalOnRtlChanges() {
        var system = new WindowPadding(92, 48, 144, 0);
        var cutoutHandled = WindowPadding.consumed(2400, 1080, 92, 0, 2308, 1080);
        var physical = system.remaining(Options.ALL, 0, cutoutHandled);
        assertEquals(new WindowPadding(0, 48, 144, 0), physical.logical(false));
        assertEquals(new WindowPadding(144, 48, 0, 0), physical.logical(true));
        assertEquals(WindowPadding.NONE, WindowPadding.consumed(2400, 1080, -1, -1, 2402, 1082));
    }

    @Test public void keyboardAndNavigationNeverStackAndDecorCanAlreadyHaveResized() {
        assertEquals(new WindowPadding(8, 46, 10, 320), bars.remaining(Options.ALL, 320, WindowPadding.NONE));
        assertEquals(new WindowPadding(8, 46, 10, 24), bars.remaining(Options.ALL, 8, WindowPadding.NONE));
        assertEquals(WindowPadding.NONE, bars.remaining(Options.ALL, 320, new WindowPadding(8, 46, 10, 320)));
        assertEquals(new WindowPadding(0, 0, 0, 296), bars.remaining(Options.ALL, 320, bars));
    }

    @Test public void ancestorPoliciesAreOrderIndependentAndRespectDisabledEdges() {
        var top = bars.remaining(new Options(false, true, false, false, false), 320, WindowPadding.NONE);
        var navigation = bars.remaining(new Options(false, false, false, true, false), 320, WindowPadding.NONE);
        assertEquals(top.max(navigation), navigation.max(top));
        assertEquals(new WindowPadding(8, 0, 10, 296), bars.remaining(Options.ALL, 320, top.max(navigation)));
        var imeOnly = new Options(false, false, false, false, true);
        assertEquals(new WindowPadding(0, 0, 0, 320), bars.remaining(imeOnly, 320, WindowPadding.NONE));
    }

    @Test public void repeatedUpdatesPreserveExplicitPerEdgeChangesAndRestoreBase() {
        var original = new WindowPadding(4, 6, 8, 10);
        assertEquals(original, original.observe(original.plus(bars), bars));
        var changed = original.observe(new WindowPadding(12, 14, 18, 34), bars);
        assertEquals(new WindowPadding(4, 14, 8, 10), changed);
        assertEquals(changed, changed.plus(WindowPadding.NONE));
    }

    @Test public void optionsAreStrictPlainBooleans() {
        var g = LuaPlatform.bareGlobals();
        try {
            var options = g.execute("return {top=false, ime=false}").arg1().checktable();
            assertEquals(new Options(true, false, true, true, false), Options.read(options));
            for (String invalid : new String[]{"{ime=1}", "{false}", "{tops=false}"}) {
                var table = g.execute("return " + invalid).arg1().checktable();
                assertThrows(IllegalArgumentException.class, () -> Options.read(table));
            }
        } finally { g.close(); }
    }
}
