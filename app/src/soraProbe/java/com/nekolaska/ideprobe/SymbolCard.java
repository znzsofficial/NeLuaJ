package com.nekolaska.ideprobe;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.luaj.LuaValue;

/** A non-selectable inspection surface. Only the explicit action opens a preview. */
final class SymbolCard extends LinearLayout {
    private final float unit;

    SymbolCard(SoraPane pane, LuaValue item, int foreground, int muted, int accent, Runnable rename) {
        super(pane.getContext());
        unit = pane.getDpUnit();
        setOrientation(VERTICAL);
        setMinimumWidth(dp(204));
        setPadding(dp(10), dp(8), dp(10), 0);

        var header = line();
        var name = label(item.rawget("label").tojstring(), foreground, 16);
        name.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        header.addView(name, flexible());
        String type = item.rawget("valueType").optjstring("");
        if (!type.isEmpty()) {
            var tag = label(type, accent, 12);
            tag.setMaxWidth(dp(146));
            tag.setTypeface(Typeface.MONOSPACE);
            tag.setPadding(dp(8), dp(3), dp(8), dp(3));
            var fill = new GradientDrawable();
            fill.setCornerRadius(dp(6));
            fill.setColor((accent & 0xffffff) | 0x1c000000);
            tag.setBackground(fill);
            header.addView(tag);
        }
        String source = item.rawget("source").optjstring("");
        if (!source.isEmpty()) {
            var origin = line();
            origin.setPadding(0, dp(6), 0, 0);
            origin.addView(label(item.rawget("origin").tojstring(), muted, 12));
            var value = label(source, foreground, 13);
            value.setPadding(dp(8), 0, 0, 0);
            value.setTypeface(Typeface.MONOSPACE);
            origin.addView(value, flexible());
        }
        var footer = line();
        footer.setMinimumHeight(dp(36));
        footer.addView(label(item.rawget("detail").tojstring(), muted, 12), flexible());
        String action = item.rawget("action").optjstring("");
        if (!action.isEmpty()) {
            var button = label(action, accent, 13);
            button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(dp(44));
            button.setMinWidth(dp(48));
            button.setOnClickListener(v -> rename.run());
            footer.addView(button);
        }
    }

    private int dp(int n) { return Math.round(unit * n); }

    private LayoutParams flexible() {
        var params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1);
        params.setMarginEnd(dp(12));
        return params;
    }

    private LinearLayout line() {
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        return row;
    }

    private TextView label(String text, int color, int size) {
        var view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }
}
