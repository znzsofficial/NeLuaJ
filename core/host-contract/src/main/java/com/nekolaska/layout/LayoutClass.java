package com.nekolaska.layout;

import java.util.Objects;
import java.util.regex.Pattern;

import com.nekolaska.layout.LayoutSpec.Kind;

/**
 * Detached description of a verified View class. This is not permission to load
 * a class: the runtime must still check the project profile and actual hierarchy.
 */
public final class LayoutClass {
    public final String name;
    public final Kind kind;
    // Kind is the attribute vocabulary. A navigation bar also accepts Box
    // sizing and background, but owns its children and is never a FrameLayout contract.
    private enum Role { STANDARD, TOOLBAR, APP_BAR, NAVIGATION, PROGRESS, CARD, MATERIAL_BUTTON, TEXT_FIELD, RECYCLER }
    private final Role role;

    public LayoutClass(String name, Kind kind) {
        this(name, kind, Role.STANDARD);
    }

    private LayoutClass(String name, Kind kind, Role role) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("Missing widget class");
        this.name = name;
        this.kind = Objects.requireNonNull(kind);
        this.role = role;
    }

    public LayoutClass subclass(String binaryName) { return new LayoutClass(binaryName, kind, role); }
    public boolean toolbar() { return role == Role.TOOLBAR; }
    public boolean appBar() { return role == Role.APP_BAR; }
    public boolean progress() { return role == Role.PROGRESS; }
    /** One logical EditText, hosted inside a private Material child hierarchy. */
    public boolean textField() { return role == Role.TEXT_FIELD; }
    public boolean recycler() { return role == Role.RECYCLER; }
    public String listPropertyError(String key) {
        if (kind != Kind.List) return null;
        if (!recycler()) return "onClick".equals(key) ? "ListView 请使用 onItemClick" : null;
        return switch (key) {
            case "onItemClick", "onItemLongClick" -> "RecyclerView 行点击请使用 ui.onItem(id, handler)";
            case "dividerHeight", "itemsCanFocus" -> key + " 仅适用于 ListView";
            default -> null;
        };
    }
    public static final String FIELD_CHILD = "TextInputLayout 需要且只能包含一个输入框，如 TextInputEditText";
    public boolean ownsChildren() { return toolbar() || role == Role.NAVIGATION; }
    public static boolean canContain(Kind kind, LayoutClass widget) {
        return kind.container() && (widget == null || !widget.ownsChildren() && !widget.progress());
    }

    /** Explicit scalar setters safe to preview on an exact built-in type.
     * Values follow the Java API, including physical pixels, not layout dp. */
    public enum Attribute {
        title(CharSequence.class, "标题文字", "\"\""),
        subtitle(CharSequence.class, "副标题文字", "\"\""),
        helperText(CharSequence.class, "辅助说明文字", "\"\""),
        error(CharSequence.class, "错误提示文字", "\"\""),
        placeholderText(CharSequence.class, "占位文字", "\"\""),
        prefixText(CharSequence.class, "输入前缀", "\"\""),
        suffixText(CharSequence.class, "输入后缀", "\"\""),
        counterEnabled(boolean.class, "显示字符计数", "true"),
        counterMaxLength(int.class, "字符计数上限，正整数", "40"),
        boxBackgroundMode(int.class, "输入框样式，0 无背景、1 填充、2 描边", "2"),
        dividerHeight(int.class, "列表分隔线高度，非负整数，单位 px", "1"),
        itemsCanFocus(boolean.class, "允许列表项内的控件获取焦点", "true"),
        max(int.class, "最大进度，正整数", "100"),
        progress(int.class, "当前进度，非负整数", "0"),
        indeterminate(boolean.class, "不确定进度模式", "false"),
        radius(float.class, "圆角半径，非负数，单位 px", "12.0"),
        cardElevation(float.class, "卡片阴影高度，非负数，单位 px", "4.0"),
        strokeWidth(int.class, "描边宽度，非负整数，单位 px", "1"),
        cornerRadius(int.class, "圆角半径，非负整数，单位 px", "12");

        public final Class<?> parameter;
        public final String hint, example, setter;
        Attribute(Class<?> parameter, String hint, String example) {
            this.parameter = parameter;
            this.hint = hint;
            this.example = example;
            this.setter = "set" + Character.toUpperCase(name().charAt(0)) + name().substring(1);
        }

        public boolean accepts(Object value) {
            if (parameter == CharSequence.class) return value instanceof String;
            if (parameter == boolean.class) return value instanceof Boolean;
            if (parameter == float.class)
                return value instanceof Number number && number.doubleValue() >= 0 && Float.isFinite(number.floatValue());
            return value instanceof Integer n && n >= (this == max || this == counterMaxLength ? 1 : 0)
                    && (this != boxBackgroundMode || n <= 2);
        }
    }

    public Attribute attribute(String name) {
        return switch (name) {
            case "title" -> toolbar() ? Attribute.title : null;
            case "subtitle" -> toolbar() ? Attribute.subtitle : null;
            case "helperText", "error", "placeholderText", "prefixText", "suffixText",
                 "counterEnabled", "counterMaxLength", "boxBackgroundMode" ->
                    textField() ? Attribute.valueOf(name) : null;
            case "dividerHeight", "itemsCanFocus" -> kind == Kind.List && !recycler() ? Attribute.valueOf(name) : null;
            case "max" -> progress() ? Attribute.max : null;
            case "progress" -> progress() ? Attribute.progress : null;
            case "indeterminate" -> progress() ? Attribute.indeterminate : null;
            case "radius" -> role == Role.CARD ? Attribute.radius : null;
            case "cardElevation" -> role == Role.CARD ? Attribute.cardElevation : null;
            case "strokeWidth" -> role == Role.CARD || role == Role.MATERIAL_BUTTON ? Attribute.strokeWidth : null;
            case "cornerRadius" -> role == Role.MATERIAL_BUTTON ? Attribute.cornerRadius : null;
            default -> null;
        };
    }

    @Override public boolean equals(Object value) {
        return value instanceof LayoutClass other && name.equals(other.name) && kind == other.kind && role == other.role;
    }

    @Override public int hashCode() { return name.hashCode() * 31 + kind.hashCode(); }

    @Override public String toString() { return name; }

    /** Index into the owning page's event list, never a Lua function or Java proxy. */
    public record Event(int index) {
        public Event {
            if (index < 0) throw new IllegalArgumentException("Invalid event index");
        }
    }

    /** Exact binary names only. No class loading or simple-name guessing in the editor. */
    public static LayoutClass resolve(String name) {
        if (name == null) return null;
        switch (name) {
            case "androidx.recyclerview.widget.RecyclerView" -> {
                return new LayoutClass(name, Kind.List, Role.RECYCLER);
            }
            case "com.google.android.material.textfield.TextInputLayout" -> {
                return new LayoutClass(name, Kind.Box, Role.TEXT_FIELD);
            }
            case "android.widget.Toolbar", "androidx.appcompat.widget.Toolbar",
                 "com.google.android.material.appbar.MaterialToolbar" -> {
                return new LayoutClass(name, Kind.Box, Role.TOOLBAR);
            }
            case "com.google.android.material.appbar.AppBarLayout" -> {
                return new LayoutClass(name, Kind.Column, Role.APP_BAR);
            }
            case "com.google.android.material.bottomnavigation.BottomNavigationView" -> {
                return new LayoutClass(name, Kind.Box, Role.NAVIGATION);
            }
            case "com.google.android.material.progressindicator.LinearProgressIndicator",
                 "com.google.android.material.progressindicator.CircularProgressIndicator" -> {
                return new LayoutClass(name, Kind.Box, Role.PROGRESS);
            }
            case "com.google.android.material.card.MaterialCardView" -> {
                return new LayoutClass(name, Kind.Box, Role.CARD);
            }
            case "com.google.android.material.button.MaterialButton" -> {
                return new LayoutClass(name, Kind.Button, Role.MATERIAL_BUTTON);
            }
        }
        Kind kind = switch (name) {
            case "android.widget.LinearLayout" -> Kind.Row;
            case "android.widget.FrameLayout" -> Kind.Box;
            case "android.widget.TextView", "androidx.appcompat.widget.AppCompatTextView",
                 "com.google.android.material.textview.MaterialTextView" -> Kind.Text;
            case "android.widget.Button", "androidx.appcompat.widget.AppCompatButton" -> Kind.Button;
            case "android.widget.EditText", "androidx.appcompat.widget.AppCompatEditText",
                 "com.google.android.material.textfield.TextInputEditText",
                 "com.google.android.material.textfield.MaterialAutoCompleteTextView" -> Kind.Input;
            case "android.widget.CheckBox", "android.widget.RadioButton",
                 "androidx.appcompat.widget.AppCompatCheckBox",
                 "com.google.android.material.checkbox.MaterialCheckBox",
                 "com.google.android.material.radiobutton.MaterialRadioButton" -> Kind.CheckBox;
            case "android.widget.Switch", "androidx.appcompat.widget.SwitchCompat",
                 "com.google.android.material.materialswitch.MaterialSwitch" -> Kind.Switch;
            case "android.widget.ImageView", "androidx.appcompat.widget.AppCompatImageView" -> Kind.Image;
            case "android.widget.ListView" -> Kind.List;
            default -> null;
        };
        return kind == null ? null : new LayoutClass(name, kind);
    }

    public Kind oriented(Object orientation, String path) {
        if (kind.linear()) {
            if ("vertical".equals(orientation) || Integer.valueOf(1).equals(orientation)) return Kind.Column;
            if (appBar()) throw new IllegalArgumentException(path + ".orientation AppBarLayout 只支持垂直排列");
            if ("horizontal".equals(orientation) || Integer.valueOf(0).equals(orientation)) return Kind.Row;
        }
        throw new IllegalArgumentException(path + ".orientation expected vertical or horizontal on LinearLayout");
    }

    public static String canonical(String key) {
        return switch (key) {
            case "layout_width" -> "width";
            case "layout_height" -> "height";
            case "layout_weight" -> "weight";
            default -> key;
        };
    }

    // Keep plain strings and resource references intact. Bounds are checked by Property.accepts.
    public static Object normalize(LayoutSpec.Property property, Object value) {
        if (property == LayoutSpec.Property.width || property == LayoutSpec.Property.height) {
            if ("match_parent".equals(value) || "fill_parent".equals(value)) return "match";
            if ("wrap_content".equals(value)) return "wrap";
        }
        String unit = property.resourceUnit();
        if (unit == null || !(value instanceof String s) || !s.endsWith(unit)) return value;
        int digits = s.length() - unit.length();
        if (digits < 1 || digits > 4) return value;
        for (int i = 0; i < digits; i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return value;
        return Integer.parseInt(s.substring(0, digits));
    }

    private static final Pattern ATTRIBUTE = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]{0,63}");
    public static boolean extra(String key, Object value) {
        if (!ATTRIBUTE.matcher(key).matches()) return false;
        if (value instanceof Event)
            return key.length() > 2 && key.startsWith("on") && Character.isUpperCase(key.charAt(2));
        return value instanceof String || value instanceof Boolean || value instanceof Integer ||
                value instanceof Double d && Double.isFinite(d);
    }
}
