package com.nekolaska.ui;

import android.content.Context;
import android.content.res.TypedArray;
import com.nekolaska.layout.LayoutPalette;
import com.nekolaska.layout.LayoutTheme;
import com.nekolaska.layout.RuntimeProfile;

/** Resolve the current Activity theme. Do not retain a Context or cache colors across themes. */
final class PageColors {
    private PageColors() {}

    static int resolve(Context context, String role, boolean night, RuntimeProfile profile) {
        LayoutPalette palette = LayoutPalette.of(night);
        int fallback = switch (role) {
            case "primary" -> palette.accent();
            case "onPrimary" -> LayoutPalette.on(palette.accent()).text();
            case "primaryContainer" -> palette.highlight();
            case "onPrimaryContainer" -> LayoutPalette.on(palette.highlight()).text();
            case "surface", "background", "surfaceContainerLow" -> palette.surface();
            case "surfaceContainer", "surfaceContainerHigh", "outlineVariant" -> palette.divider();
            case "error" -> night ? 0xFFFFB4AB : 0xFFBA1A1A;
            case "onError" -> night ? 0xFF690005 : 0xFFFFFFFF;
            case "onSurface" -> palette.text();
            case "surfaceVariant" -> palette.divider();
            case "onSurfaceVariant" -> palette.detail();
            case "outline" -> palette.detail();
            default -> throw new IllegalArgumentException("未知主题色角色 " + role);
        };
        if (night != LayoutTheme.systemNight(context)) return fallback;
        String attr = "color" + Character.toUpperCase(role.charAt(0)) + role.substring(1);
        // Material attributes are optional and have different IDs in each packaged application.
        int id = profile == RuntimeProfile.LITE ? 0 :
                context.getResources().getIdentifier(attr, "attr", context.getPackageName());
        if (id == 0) id = switch (role) {
            case "primary" -> android.R.attr.colorAccent;
            case "surface", "background" -> android.R.attr.colorBackground;
            case "onSurface" -> android.R.attr.textColorPrimary;
            case "onSurfaceVariant", "outline" -> android.R.attr.textColorSecondary;
            default -> 0;
        };
        if (id == 0) return fallback;
        TypedArray values = context.obtainStyledAttributes(new int[]{id});
        try {
            var colors = values.getColorStateList(0);
            return colors == null ? fallback : colors.getDefaultColor();
        } finally {
            values.recycle();
        }
    }
}
