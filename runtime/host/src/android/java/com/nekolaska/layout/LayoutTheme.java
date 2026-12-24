package com.nekolaska.layout;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.IdentityHashMap;
import java.util.ArrayList;

/** Main-thread state for one mounted tree. Keep overrides separate from Android's widget defaults. */
public final class LayoutTheme {
    private final IdentityHashMap<View, Integer> backgrounds = new IdentityHashMap<>();
    private final IdentityHashMap<View, LayoutPalette> surfaces = new IdentityHashMap<>();
    private final IdentityHashMap<View, Boolean> explicitText = new IdentityHashMap<>();
    private final IdentityHashMap<View, ArrayList<View>> children = new IdentityHashMap<>();
    private final IdentityHashMap<View, View> parents = new IdentityHashMap<>();
    private final IdentityHashMap<View, Boolean> classWidgets = new IdentityHashMap<>();
    private View root;
    private LayoutPalette buttonPalette;
    private boolean night;

    public LayoutTheme(boolean night) { this.night = night; }

    public static boolean systemNight(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Called during construction, before children are added. */
    LayoutPalette mount(View view, LayoutSpec.Node node, LayoutPalette parent) {
        if (parent == null) {
            root = view;
            parent = LayoutPalette.of(night);
        }
        if (!node.children.isEmpty()) children.put(view, new ArrayList<>(node.children.size()));
        if (node.widget != null) classWidgets.put(view, true);
        return style(view, node, parent, true);
    }

    /** Logical layout edges exclude private children added by native controls. */
    void child(View parent, View child) {
        children.get(parent).add(child);
        parents.put(child, parent);
    }

    public void switchMode(boolean night, LayoutSpec.Node node) {
        this.night = night;
        apply(root, node, LayoutPalette.of(night));
    }

    public void explicitText(View view) { explicitText.put(view, true); }

    public LayoutPalette surface(View view) {
        LayoutPalette palette = surfaces.get(view);
        return palette == null ? LayoutPalette.of(night) : palette;
    }

    public void background(View view, int color) {
        backgrounds.put(view, color);
        apply(view, null, view == root ? LayoutPalette.of(night) :
                surfaces.get(parents.containsKey(view) ? parents.get(view) : view.getParent()));
    }

    public void update(View view, LayoutSpec.Node patch) {
        if (patch.get("textColor") != null) explicitText(view);
        if (patch.get("background") instanceof String color) background(view, Color.parseColor(color));
    }

    private void apply(View view, LayoutSpec.Node node, LayoutPalette parent) {
        LayoutPalette palette = style(view, node, parent, false);
        // Appended native widgets own their styling and may have private children.
        var mounted = children.get(view);
        if (mounted != null) {
            for (int i = 0; i < mounted.size(); i++)
                apply(mounted.get(i), node == null ? null : node.children.get(i), palette);
        }
    }

    private LayoutPalette style(View view, LayoutSpec.Node node, LayoutPalette parent, boolean mounting) {
        if (node != null) {
            if (node.get("background") instanceof String color) {
                int parsed = Color.parseColor(color);
                backgrounds.put(view, parsed);
                if (mounting) view.setBackgroundColor(parsed);
            }
            if (node.get("textColor") != null) explicitText(view);
        }
        Integer background = backgrounds.get(view);
        int surface = background == null ? parent.surface() : LayoutPalette.over(background, parent.surface());
        LayoutPalette colors = surface == parent.surface() ? parent : LayoutPalette.on(surface);
        // Class constructors and explicit setters own native theme defaults, including
        // Material shapes, stateful tints and ripples. Still propagate the child palette.
        if (classWidgets.containsKey(view)) {
            if (view instanceof ViewGroup group) surfaces.put(group, colors);
            return colors;
        }
        boolean button = view instanceof Button && !(view instanceof CompoundButton);
        if (view == root && background == null && !button) view.setBackgroundColor(surface);
        if (view instanceof TextView text) {
            if (button) {
                // Tint native buttons without replacing their pressed-state drawable.
                text.setBackgroundTintList(background == null ? ColorStateList.valueOf(colors.highlight()) : null);
                if (background == null) {
                    if (buttonPalette == null || buttonPalette.surface() != colors.highlight())
                        buttonPalette = LayoutPalette.on(colors.highlight());
                    colors = buttonPalette;
                }
            }
            if (!explicitText.containsKey(text)) text.setTextColor(colors.text());
            if (view instanceof EditText input) input.setHintTextColor(colors.detail());
        } else if (view instanceof ThemedList list) {
            list.palette(colors);
        } else if (view instanceof ViewGroup group) {
            surfaces.put(group, colors);
        }
        return colors;
    }

    public static final class ThemedList extends ListView {
        private LayoutPalette palette, highlighted;

        public ThemedList(Context context) { super(context); }
        public LayoutPalette palette(boolean selected) { return selected ? highlighted : palette; }
        public void palette(LayoutPalette colors) {
            if (colors.equals(palette)) return;
            palette = colors;
            highlighted = LayoutPalette.on(colors.highlight());
            setDivider(new ColorDrawable(colors.divider()));
            setDividerHeight(Math.max(1, Math.round(getResources().getDisplayMetrics().density)));
            if (getAdapter() instanceof BaseAdapter adapter) adapter.notifyDataSetChanged();
        }
    }
}
