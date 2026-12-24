package com.nekolaska.layout;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.Map;
import java.util.Objects;
import java.util.EnumMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import com.nekolaska.layout.LayoutSpec.Kind;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Same main-thread renderer for the editor and packaged pages. No Lua dependencies. */
public final class LayoutRenderer {
    private static final BiFunction<LayoutSpec.Node, Context, View> PREVIEW = LayoutRenderer::preview;
    private final Context context;
    private final Map<String, View> views;
    private final LayoutImages images;
    private final float density;

    private LayoutRenderer(Context context, Map<String, View> views, LayoutImages images) {
        this.context = context;
        this.views = views;
        this.images = images;
        density = context.getResources().getDisplayMetrics().density;
    }

    public static View render(Context context, LayoutSpec.Node root, Map<String, View> views) {
        return render(context, root, views, new LayoutImages());
    }

    public static View render(Context context, LayoutSpec.Node root, Map<String, View> views, LayoutImages images) {
        return render(context, root, views, images, new LayoutTheme(LayoutTheme.systemNight(context)));
    }

    public static View render(Context context, LayoutSpec.Node root, Map<String, View> views, LayoutImages images,
                              LayoutTheme theme) {
        return render(context, root, views, images, theme, PREVIEW);
    }

    /** The trusted page supplies a creator for Class nodes only. String nodes retain their original widgets. */
    public static View render(Context context, LayoutSpec.Node root, Map<String, View> views, LayoutImages images,
                              LayoutTheme theme, BiFunction<LayoutSpec.Node, Context, View> factory) {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
        if (!views.isEmpty()) throw new IllegalArgumentException("Expected fresh bindings");
        var renderer = new LayoutRenderer(context, views, images);
        View body = renderer.create(root, theme, null, factory);
        if (root.widget != null) {
            if (root.get("width") != null || root.get("height") != null)
                body.setLayoutParams(new FrameLayout.LayoutParams(renderer.size(root.get("width"), "match"),
                        renderer.size(root.get("height"), "match")));
            return body;
        }
        if (root.kind != Kind.Column) return body;
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT);
        return scroll;
    }

    // Preview uses the IDE's own loader only, never a project loader or a user-supplied setter.
    private static View preview(LayoutSpec.Node node, Context context) {
        String name = node.widget.name;
        LayoutClass known = LayoutClass.resolve(name);
        if (known == null || !known.equals(node.widget))
            throw new IllegalArgumentException("Unsupported preview widget: " + name);
        try {
            return Class.forName(known.name, false, LayoutRenderer.class.getClassLoader())
                    .asSubclass(View.class).getConstructor(Context.class).newInstance(context);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalArgumentException("Cannot preview widget: " + name, e);
        }
    }

    private static void previewAttributes(View view, LayoutSpec.Node node) {
        try {
            // The protocol selects the exact method signature. Never reflect on
            // a source-supplied setter name, listener or project class.
            for (var entry : node.extras.entrySet()) {
                var attribute = node.widget.attribute(entry.getKey());
                if (attribute == null) continue;
                Object argument = entry.getValue();
                if (attribute.parameter == float.class) argument = ((Number) argument).floatValue();
                view.getClass().getMethod(attribute.setter, attribute.parameter).invoke(view, argument);
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalArgumentException("Cannot preview attributes: " + node.widget.name, e);
        }
    }

    private int dp(int n) { return Math.round(n * density); }

    private int size(Object value, Object fallback) {
        if (value == null) value = fallback;
        if (value instanceof Integer px) return dp(px);
        return "match".equals(value) ? MATCH_PARENT : WRAP_CONTENT;
    }

    private interface Binding<T extends View> {
        void apply(LayoutRenderer renderer, T view, LayoutSpec.Node node);
    }

    private interface Widget {
        View create(LayoutRenderer renderer, LayoutSpec.Node node);
    }

    private static final EnumMap<Kind,Widget> widgets = new EnumMap<>(Kind.class);
    static {
        verifyType(ScrollView.class, Kind.Column.rootClassName());
        register(Kind.Column, LinearLayout.class, LinearLayout::new, LayoutRenderer::container);
        register(Kind.Row, LinearLayout.class, LinearLayout::new, LayoutRenderer::container);
        register(Kind.Box, FrameLayout.class, FrameLayout::new, LayoutRenderer::container);
        register(Kind.Button, Button.class, Button::new, LayoutRenderer::label);
        register(Kind.Text, TextView.class, TextView::new, LayoutRenderer::label);
        register(Kind.Input, EditText.class, EditText::new, LayoutRenderer::label);
        register(Kind.CheckBox, CheckBox.class, CheckBox::new, LayoutRenderer::label);
        register(Kind.Switch, Switch.class, Switch::new, LayoutRenderer::label);
        register(Kind.Image, ImageView.class, ImageView::new, LayoutRenderer::image);
        register(Kind.PhotoView, PhotoView.class, PhotoView::new, LayoutRenderer::image);
        register(Kind.List, LayoutTheme.ThemedList.class, LayoutTheme.ThemedList::new, (renderer, list, node) -> {});
        for (Kind kind : Kind.values()) if (!widgets.containsKey(kind))
            throw new IllegalStateException("Missing renderer for " + kind);
    }

    private static <T extends View> void register(Kind kind, Class<T> type, Function<Context,T> factory, Binding<T> binding) {
        verifyType(type, kind.viewClassName());
        if (widgets.put(kind, (renderer, node) -> {
            T view = factory.apply(renderer.context);
            renderer.common(view, node);
            binding.apply(renderer, view, node);
            return view;
        }) != null) throw new IllegalStateException("Duplicate renderer for " + kind);
    }

    private static void verifyType(Class<?> type, String expected) {
        while (type != null && !type.getName().equals(expected)) type = type.getSuperclass();
        if (type == null) throw new IllegalStateException("Expected Android widget " + expected);
    }

    private View bindClass(LayoutSpec.Node node, View view) {
        Class<? extends View> base = switch (node.kind) {
            case Column, Row -> LinearLayout.class;
            case Box -> node.widget.textField() ? LinearLayout.class : node.widget.progress() ? ProgressBar.class
                    : node.widget.ownsChildren() ? ViewGroup.class : FrameLayout.class;
            case Button -> Button.class;
            case Text -> TextView.class;
            case Input -> EditText.class;
            case CheckBox, Switch -> CompoundButton.class;
            case Image, PhotoView -> ImageView.class;
            case List -> node.widget.recycler() ? ViewGroup.class : ListView.class;
        };
        if (!base.isInstance(view) || view.getParent() != null || !view.getClass().getName().equals(node.widget.name))
            throw new IllegalArgumentException("Expected unattached " + base.getName() + " for " + node.widget.name);
        common(view, node);
        if (node.widget.textField() && node.get("hint") instanceof String hint) fieldHint(view, hint);
        if (node.kind.label()) label((TextView) view, node);
        if (node.kind.image()) image((ImageView) view, node);
        if (node.kind.linear()) container((ViewGroup) view, node);
        return view;
    }

    // Keep Lite free of Material linkage. Material intentionally reparents the
    // editor into a private FrameLayout. Its position is not a stable contract.
    public static EditText fieldInput(ViewGroup field) {
        try {
            Object child = field.getClass().getMethod("getEditText").invoke(field);
            if (child instanceof EditText input) return input;
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(LayoutClass.FIELD_CHILD, e);
        }
        throw new IllegalArgumentException(LayoutClass.FIELD_CHILD);
    }

    private static void fieldHint(View field, String hint) {
        try {
            field.getClass().getMethod("setHint", CharSequence.class).invoke(field, hint);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("TextInputLayout 无法设置 hint", e);
        }
    }

    private View create(LayoutSpec.Node node, LayoutTheme theme, LayoutPalette parent,
                        BiFunction<LayoutSpec.Node, Context, View> factory) {
        View view = node.widget == null ? widgets.get(node.kind).create(this, node)
                : bindClass(node, factory.apply(node, context));
        LayoutPalette palette = theme.mount(view, node, parent);
        if (LayoutClass.canContain(node.kind, node.widget)) {
            ViewGroup group = (ViewGroup) view;
            boolean field = node.widget != null && node.widget.textField();
            if (!field && !node.children.isEmpty() && group.getChildCount() != 0)
                throw new IllegalArgumentException("Cannot append to a widget with internal children");
            if ((group instanceof ScrollView || group instanceof HorizontalScrollView) && node.children.size() > 1)
                throw new IllegalArgumentException("Scroll container accepts a single child");
            int gap = dp(node.number("gap", 0));
            for (int i = 0; i < node.children.size(); i++) {
                LayoutSpec.Node child = node.children.get(i);
                View childView = create(child, theme, palette, factory);
                group.addView(childView, params(node, child, i, gap));
                if (field && fieldInput(group) != childView) throw new IllegalArgumentException(LayoutClass.FIELD_CHILD);
                theme.child(view, childView);
            }
        }
        // Text field counters and placeholders need the actual editor attached.
        if (factory == PREVIEW && !node.extras.isEmpty()) previewAttributes(view, node);
        return view;
    }

    private void common(View view, LayoutSpec.Node node) {
        if (node.id != null) {
            view.setId(View.generateViewId());
            views.put(node.id, view);
        }
        if (node.get("padding") != null) {
            int pad = dp(node.number("padding", 0));
            view.setPadding(pad, pad, pad, pad);
        }
        if (node.get("enabled") instanceof Boolean enabled) enabled(view, enabled);
    }

    private static void enabled(View view, boolean value) {
        view.setEnabled(value);
        view.setAlpha(value ? 1f : 0.55f);
    }

    private static void bold(TextView text, boolean value) {
        // Passing an already bold face with NORMAL does not undo its weight.
        text.setTypeface(Typeface.create(text.getTypeface(), value ? Typeface.BOLD : Typeface.NORMAL));
    }

    private void label(TextView text, LayoutSpec.Node node) {
        if (text instanceof EditText input) {
            if (node.widget == null || node.get("hint") != null) input.setHint((String) node.get("hint"));
            if (node.widget == null || node.get("singleLine") != null)
                input.setSingleLine(!Boolean.FALSE.equals(node.get("singleLine")));
        }
        if (text instanceof CompoundButton toggle && (node.widget == null || node.get("checked") != null))
            toggle.setChecked(Boolean.TRUE.equals(node.get("checked")));
        if (node.get("text") instanceof String value) text.setText(value);
        else if (node.widget == null && text.length() != 0) text.setText("");
        if (node.get("textSize") != null) text.setTextSize(node.number("textSize", 14));
        if (node.get("bold") instanceof Boolean bold)
            bold(text, bold);
        if (node.get("textColor") instanceof String color) text.setTextColor(Color.parseColor(color));
    }

    private void image(ImageView image, LayoutSpec.Node node) {
        if (node.widget == null || node.get("description") != null)
            image.setContentDescription((String) node.get("description"));
        if (node.widget == null) image.setAdjustViewBounds(true);
        if (node.widget == null || node.get("scale") != null) scale(image, node);
        if (node.get("src") instanceof String path) images.bind(image, path);
    }

    private static void scale(ImageView image, LayoutSpec.Node node) {
        image.setScaleType(switch (String.valueOf(node.get("scale"))) {
            case "crop" -> ImageView.ScaleType.CENTER_CROP;
            case "center" -> ImageView.ScaleType.CENTER;
            default -> ImageView.ScaleType.FIT_CENTER;
        });
    }

    /** Form writes must use the host's suppression policy. No callbacks retained after the update. */
    public interface FormWriter {
        void text(TextView view, String text);
        void checked(CompoundButton view, boolean checked);
    }

    private static boolean changed(LayoutSpec.Node old, LayoutSpec.Node node, String name) {
        return node.get(name) != null && (old == null || !Objects.equals(old.get(name), node.get(name)));
    }

    public static void update(View target, LayoutSpec.Node patch, FormWriter writer) {
        new LayoutRenderer(target.getContext(), null, null).refresh(target, null, patch, writer, null);
    }

    public static void theme(View content, LayoutSpec.Node old, LayoutSpec.Node node,
                             LayoutImages images, FormWriter writer) {
        View body = node.widget == null && node.kind == Kind.Column ? ((ScrollView) content).getChildAt(0) : content;
        var changes = new java.util.LinkedHashMap<ImageView,String>();
        new LayoutRenderer(content.getContext(), null, images).refresh(body, old, node, writer, changes);
        if (!changes.isEmpty()) images.bindTheme(changes);
    }

    private void refresh(View view, LayoutSpec.Node old, LayoutSpec.Node node, FormWriter writer,
                         Map<ImageView,String> changes) {
        if (changed(old, node, "padding")) {
            int p = dp(node.number("padding", 0));
            view.setPadding(p, p, p, p);
        }
        if (changed(old, node, "background")) view.setBackgroundColor(Color.parseColor((String) node.get("background")));
        if (changed(old, node, "enabled")) enabled(view, (Boolean) node.get("enabled"));
        if (node.widget != null && node.widget.textField() && changed(old, node, "hint"))
            fieldHint(view, (String) node.get("hint"));
        if (view instanceof TextView text) {
            if (changed(old, node, "text") && (old == null || !(text instanceof EditText)))
                writer.text(text, (String) node.get("text"));
            if (changed(old, node, "hint")) text.setHint((String) node.get("hint"));
            if (changed(old, node, "checked")) writer.checked((CompoundButton) text, (Boolean) node.get("checked"));
            if (changed(old, node, "textSize")) text.setTextSize(node.number("textSize", 14));
            if (changed(old, node, "textColor")) text.setTextColor(Color.parseColor((String) node.get("textColor")));
            if (changed(old, node, "bold"))
                bold(text, Boolean.TRUE.equals(node.get("bold")));
        } else if (view instanceof ImageView image) {
            if (changed(old, node, "description")) image.setContentDescription((String) node.get("description"));
            if (changed(old, node, "scale")) scale(image, node);
            if (changes != null && changed(old, node, "src")) changes.put(image, (String) node.get("src"));
        } else if (old != null && view instanceof ViewGroup parent) {
            boolean gapChanged = changed(old, node, "gap");
            int gap = dp(node.number("gap", 0));
            for (int i = 0; i < node.children.size(); i++) {
                boolean field = node.widget != null && node.widget.textField();
                View child = field ? fieldInput(parent) : parent.getChildAt(i);
                var before = old.children.get(i);
                var after = node.children.get(i);
                if (gapChanged || changed(before, after, "width") ||
                        changed(before, after, "height") || changed(before, after, "weight"))
                    refreshParams(child, node, after, i, gap);
                refresh(child, before, after, writer, changes);
                if (field && node.get("hint") == null && changed(before, after, "hint"))
                    fieldHint(parent, (String) after.get("hint"));
            }
        }
    }

    private void refreshParams(View child, LayoutSpec.Node parent, LayoutSpec.Node node, int position, int gap) {
        var target = params(parent, node, position, gap);
        // Parent-specific subclasses (notably AppBarLayout.LayoutParams) carry
        // additional state. Keep the converted instance installed by addView().
        if (parent.widget != null && parent.widget.textField()) {
            // TextInputLayout uses the supplied size on both its input frame
            // and the inner editor. Preserve each object's margins and gravity.
            if (child.getParent() instanceof View frame && frame.getLayoutParams() != null) {
                var outer = frame.getLayoutParams();
                outer.width = target.width;
                outer.height = target.height;
                frame.setLayoutParams(outer);
            }
            var inner = child.getLayoutParams();
            inner.width = target.width;
            inner.height = target.height;
            target = inner;
        } else if (child.getLayoutParams() instanceof LinearLayout.LayoutParams existing &&
                target instanceof LinearLayout.LayoutParams next) {
            existing.width = next.width;
            existing.height = next.height;
            existing.weight = next.weight;
            existing.topMargin = next.topMargin;
            existing.setMarginStart(next.getMarginStart());
            target = existing;
        }
        child.setLayoutParams(target);
    }

    private void container(ViewGroup parent, LayoutSpec.Node node) {
        boolean vertical = node.kind == LayoutSpec.Kind.Column;
        if (parent instanceof LinearLayout group)
            group.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    }

    private ViewGroup.LayoutParams params(LayoutSpec.Node parent, LayoutSpec.Node child, int position, int gap) {
        int weight = child.number("weight", 0);
        boolean field = parent.widget != null && parent.widget.textField();
        int w = size(child.get("width"), field ? "match" : parent.kind.defaultSize(true, weight));
        int h = size(child.get("height"), parent.kind.defaultSize(false, weight));
        if (field) return new LinearLayout.LayoutParams(w, h);
        if (!parent.kind.linear()) return new FrameLayout.LayoutParams(w, h);
        var params = new LinearLayout.LayoutParams(w, h, weight);
        if (position > 0) {
            if (parent.kind == Kind.Column) params.topMargin = gap;
            else params.setMarginStart(gap);
        }
        return params;
    }
}
