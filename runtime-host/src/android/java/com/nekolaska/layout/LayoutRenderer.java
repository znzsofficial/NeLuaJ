package com.nekolaska.layout;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.Map;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Same main-thread renderer for the editor and packaged pages. No Lua dependencies. */
public final class LayoutRenderer {
    private final Context context;
    private final Map<String, View> views;
    private final float density;

    private LayoutRenderer(Context context, Map<String, View> views) {
        this.context = context;
        this.views = views;
        density = context.getResources().getDisplayMetrics().density;
    }

    public static View render(Context context, LayoutSpec.Node root, Map<String, View> views) {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
        if (!views.isEmpty()) throw new IllegalArgumentException("Expected fresh bindings");
        View body = new LayoutRenderer(context, views).create(root);
        if (root.kind != LayoutSpec.Kind.Column) return body;
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT);
        return scroll;
    }

    private int dp(int n) { return Math.round(n * density); }

    private int size(Object value, int fallback) {
        if (value == null) return fallback;
        if (value instanceof Integer px) return dp(px);
        return "match".equals(value) ? MATCH_PARENT : WRAP_CONTENT;
    }

    private View create(LayoutSpec.Node node) {
        View view = switch (node.kind) {
            case Column, Row -> {
                LinearLayout group = new LinearLayout(context);
                group.setOrientation(node.kind == LayoutSpec.Kind.Column ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
                yield group;
            }
            case Box -> new FrameLayout(context);
            case Button -> new Button(context);
            case Text -> new TextView(context);
        };
        if (node.id != null) {
            view.setId(View.generateViewId());
            views.put(node.id, view);
        }
        if (node.get("padding") != null) {
            int pad = dp(node.number("padding", 0));
            view.setPadding(pad, pad, pad, pad);
        }
        if (node.get("background") instanceof String color) view.setBackgroundColor(Color.parseColor(color));
        if (view instanceof TextView text) {
            text.setText((String) node.get("text"));
            if (node.get("textSize") != null) text.setTextSize(node.number("textSize", 14));
            if (node.get("bold") instanceof Boolean bold)
                text.setTypeface(text.getTypeface(), bold ? Typeface.BOLD : Typeface.NORMAL);
            if (node.get("textColor") instanceof String color) text.setTextColor(Color.parseColor(color));
        } else if (view instanceof ViewGroup parent) {
            boolean vertical = node.kind == LayoutSpec.Kind.Column;
            int gap = dp(node.number("gap", 0));
            for (var child : node.children) {
                int weight = child.number("weight", 0);
                int w = size(child.get("width"), vertical ? MATCH_PARENT : weight > 0 ? 0 : WRAP_CONTENT);
                int h = size(child.get("height"), vertical && weight > 0 ? 0 : WRAP_CONTENT);
                View item = create(child);
                if (parent instanceof LinearLayout) {
                    var params = new LinearLayout.LayoutParams(w, h, weight);
                    if (parent.getChildCount() > 0) {
                        if (vertical) params.topMargin = gap;
                        else params.setMarginStart(gap);
                    }
                    parent.addView(item, params);
                } else parent.addView(item, new FrameLayout.LayoutParams(w, h));
            }
        }
        return view;
    }
}
