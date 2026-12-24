package com.nekolaska.ideprobe;

import android.graphics.drawable.GradientDrawable;
import android.view.View;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

/** Shared surface and typography colors for anchored editor popups. */
final class PopupStyle {
    final int primary, foreground, muted, surface;
    private final float unit;

    PopupStyle(SourcePane pane, EditorColorScheme scheme) {
        unit = pane.getDpUnit();
        primary = scheme.getColor(EditorColorScheme.LINE_NUMBER_CURRENT);
        foreground = scheme.getColor(EditorColorScheme.TEXT_NORMAL);
        muted = scheme.getColor(EditorColorScheme.LINE_NUMBER);
        surface = scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND);
    }

    int dp(int n) { return Math.round(unit * n); }

    void apply(View view) {
        var background = new GradientDrawable();
        background.setCornerRadius(dp(10));
        background.setColor(surface);
        background.setStroke(dp(1), (foreground & 0xffffff) | 0x2a000000);
        view.setBackground(background);
        view.setPadding(dp(4), dp(4), dp(4), dp(4));
    }
}
