package com.nekolaska.layout;

import org.junit.Test;
import static org.junit.Assert.*;

public class LayoutPaletteTest {
    @Test public void rowAndHighlightContrastFollowsActualBackground() {
        for (boolean night : new boolean[] {false, true}) {
            var palette = LayoutPalette.of(night);
            assertSame(palette, LayoutPalette.on(palette.surface()));
            check(palette);
            check(LayoutPalette.on(palette.highlight()));
            check(LayoutPalette.on(LayoutPalette.over(0x80000000, palette.surface())));
            assertEquals(palette.surface(), LayoutPalette.over(0, palette.surface()));
        }
        assertEquals(0xff7f7f7f, LayoutPalette.over(0x80000000, 0xffffffff));
        for (int i = 0; i < 256; i++) check(LayoutPalette.on(0xff000000 | i * 0x010101));
    }

    private static void check(LayoutPalette palette) {
        double bg = LayoutPalette.luminance(palette.surface()) + .05;
        for (int color : new int[] {palette.text(), palette.detail(), palette.accent()}) {
            double fg = LayoutPalette.luminance(color) + .05;
            assertTrue(Math.max(fg, bg) / Math.min(fg, bg) >= 4.5);
        }
    }
}
