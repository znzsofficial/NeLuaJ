package com.nekolaska.layout;

/** Shared defaults. An explicit surface can be light on a dark page or vice versa. */
public record LayoutPalette(int surface, int text, int detail, int accent, int highlight, int divider) {
    private static final LayoutPalette LIGHT = new LayoutPalette(
            0xFFFFFFFF, 0xFF18332F, 0xFF405B53, 0xFF176452, 0xFFDBEFE6, 0xFFE5EDE9);
    private static final LayoutPalette DARK = new LayoutPalette(
            0xFF101916, 0xFFE5F4EF, 0xFFB7CFC6, 0xFF83E1C2, 0xFF21493E, 0xFF354942);

    public static LayoutPalette of(boolean night) { return night ? DARK : LIGHT; }

    static int over(int background, int surface) {
        int alpha = background >>> 24;
        if (alpha == 255) return background;
        int result = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int fg = background >>> shift & 255, bg = surface >>> shift & 255;
            result |= ((fg * alpha + bg * (255 - alpha) + 127) / 255) << shift;
        }
        return result;
    }

    private static double linear(int component) {
        double c = (component & 255) / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }

    static double luminance(int color) {
        return .2126 * linear(color >>> 16) + .7152 * linear(color >>> 8) + .0722 * linear(color);
    }

    public static LayoutPalette on(int surface) {
        if (surface == LIGHT.surface) return LIGHT;
        if (surface == DARK.surface) return DARK;
        double y = luminance(surface);
        LayoutPalette base = of(y < .179);
        int ink = base == DARK ? 0xffffffff : 0xff000000;
        return new LayoutPalette(surface, readable(base.text, y, ink), readable(base.detail, y, ink),
                readable(base.accent, y, ink), base.highlight, base.divider);
    }

    private static int readable(int color, double y, int fallback) {
        double other = luminance(color);
        return (Math.max(y, other) + .05) / (Math.min(y, other) + .05) >= 4.5 ? color : fallback;
    }
}
