package com.nekolaska.layout;

import java.util.*;
import java.util.regex.Pattern;

/** Shared by the static editor preview and the VM. No View, callback or Lua value survives parsing. */
public final class LayoutSpec {
    public enum Kind {
        Column, Row, Box, Text, Button, Input, CheckBox, Switch, Image, PhotoView, List;

        /** Public Android type of a named binding, including the base type for host subclasses. */
        public String viewClassName() {
            return "android.widget." + switch (this) {
                case Column, Row -> "LinearLayout";
                case Box -> "FrameLayout";
                case Text -> "TextView";
                case Button -> "Button";
                case Input -> "EditText";
                case CheckBox -> "CheckBox";
                case Switch -> "Switch";
                case Image, PhotoView -> "ImageView";
                case List -> "ListView";
            };
        }

        public String rootClassName() {
            return this == Column ? "android.widget.ScrollView" : viewClassName();
        }

        public boolean linear() { return this == Column || this == Row; }
        public boolean container() { return linear() || this == Box; }
        public boolean toggle() { return this == CheckBox || this == Switch; }
        public boolean image() { return this == Image || this == PhotoView; }
        public boolean label() { return this == Text || this == Button || this == Input || toggle(); }
        public Object defaultSize(boolean width, int weight) {
            if (weight > 0 && (width ? this == Row : this == Column)) return 0;
            return width && this == Column ? "match" : "wrap";
        }
        private static final Map<String,Kind> BY_NAME = new HashMap<>();
        static { for (Kind kind : values()) BY_NAME.put(kind.name(), kind); }
        public static Kind named(Object value) {
            if (value instanceof LayoutClass widget) return widget.kind;
            return value instanceof String name ? BY_NAME.get(name) : null;
        }
    }

    /** One schema for static editor assistance, preview and live VM layout validation. */
    public enum Property {
        id("标识符（1–64 个字符）"), style("@style/名称"), padding(0, 512, "dp"), gap(0, 512, "dp"),
        width(0, 4096, "dp 或 match / wrap"), height(0, 4096, "dp 或 match / wrap"),
        weight(1, 100, ""), text("String"), textSize(1, 128, "sp"), bold("Boolean"),
        textColor("#RRGGBB / #AARRGGBB"), background("#RRGGBB / #AARRGGBB"),
        hint("String"), singleLine("Boolean"), checked("Boolean"), enabled("Boolean"),
        src("assets/…（PNG / JPEG / WebP）"), description("String"), scale("fit / crop / center");

        public final String detail;
        private final int min, max;
        Property(String detail) {
            this.detail = detail;
            min = max = 0;
        }
        Property(int min, int max, String unit) {
            this.min = min;
            this.max = max;
            detail = min + "–" + max + (unit.isEmpty() ? "" : " " + unit);
        }

        public boolean allowed(Kind kind, Kind parent) {
            return allowed(kind, parent, null);
        }

        public boolean allowed(Kind kind, Kind parent, LayoutClass widget) {
            if (parent != null && !parent.container()) return false;
            return switch (this) {
                case id, padding, style -> true;
                case gap -> kind.linear();
                case width, height -> parent != null || widget != null;
                case weight -> parent != null && parent.linear();
                case text, textSize, bold, textColor -> kind.label();
                case background -> kind.container() || kind == Kind.Text || kind.image();
                case hint -> kind == Kind.Input || widget != null && widget.textField();
                case singleLine -> kind == Kind.Input;
                case checked -> kind.toggle();
                case enabled -> !LayoutClass.canContain(kind, widget) || widget != null && widget.textField();
                case src, scale, description -> kind.image();
            };
        }

        public String resourceType() {
            return switch (this) {
                case style -> "style";
                case text, hint, description -> "string";
                case textColor, background -> "color";
                case width, height, padding, gap, textSize -> "dimen";
                case src -> "drawable";
                default -> null;
            };
        }

        public String resourceUnit() {
            return "dimen".equals(resourceType()) ? (this == textSize ? "sp" : "dp") : null;
        }

        public static String referenceType(String literal) {
            boolean theme = literal.startsWith("?");
            if (!theme && !literal.startsWith("@")) return null;
            int slash = literal.indexOf('/');
            if (slash < 2 || slash > 9) return null;
            String type = literal.substring(1, slash);
            return switch (type) {
                case "color", "dimen" -> type;
                case "string", "drawable", "style" -> theme ? null : type;
                default -> null;
            };
        }

        public boolean accepts(Object value) {
            return switch (this) {
                case id -> value instanceof String name && ID.matcher(name).matches();
                case style -> value instanceof String name && name.startsWith("@style/") &&
                        ID.matcher(name.substring(7)).matches();
                case text, hint, description -> value instanceof String;
                case bold, singleLine, checked, enabled -> value instanceof Boolean;
                case src -> value instanceof String path && ImageAsset.valid(path);
                case scale -> "fit".equals(value) || "crop".equals(value) || "center".equals(value);
                case textColor, background -> value instanceof String color && COLOR.matcher(color).matches();
                case width, height -> "match".equals(value) || "wrap".equals(value) || range(value, min, max);
                case gap, padding, weight, textSize -> range(value, min, max);
            };
        }

        public static Property named(String name) { return BY_NAME.get(name); }
        private static final Map<String,Property> BY_NAME = new HashMap<>();
        static { for (Property property : values()) BY_NAME.put(property.name(), property); }
    }
    private static final Pattern ID = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,63}");
    private static final Pattern COLOR = Pattern.compile("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})");
    private final Map<String,Binding> ids = new HashMap<>();
    private final Set<String> images = new HashSet<>();
    private int count;
    private int chars;

    public static final class Resources {
        public final ResourceCatalog catalog;
        public final String locale;
        public final boolean night;

        public Resources(ResourceCatalog catalog, String locale, boolean night) {
            this.catalog = Objects.requireNonNull(catalog);
            this.locale = locale;
            this.night = night;
        }
    }

    private final Resources resources;
    private final boolean indexed;
    private LayoutSpec(Resources resources, boolean indexed) {
        this.resources = resources;
        this.indexed = indexed;
    }

    public static final class Node {
        public final Kind kind;
        public final LayoutClass widget;
        public final Map<String,Object> extras;
        public final String id;
        public final List<Node> children;
        private final Map<String,Object> attrs;

        private Node(Kind kind, Map<String,Object> attrs, List<Node> children,
                     LayoutClass widget, Map<String,Object> extras) {
            this.kind = kind;
            this.widget = widget;
            this.extras = extras.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(extras);
            this.id = (String) attrs.get("id");
            this.attrs = attrs;
            this.children = Collections.unmodifiableList(children);
        }

        public Object get(String name) { return attrs.get(name); }
        public int number(String name, int fallback) {
            return (int) attrs.getOrDefault(name, fallback);
        }
    }

    public static Node parse(Map<Object,Object> table) {
        return parse(table, null);
    }

    public static Node parse(Map<Object,Object> table, Resources resources) {
        return new LayoutSpec(resources, false).read(table, null, 1, "root", false);
    }

    /** A patch never replaces or validates the children of an already mounted view. */
    public static Node parsePatch(Map<Object,Object> fields, Resources resources) {
        return new LayoutSpec(resources, false).read(fields, null, 1, "patch", true);
    }

    /** Mutable owner-side bookkeeping for an exclusively owned detached snapshot.
     * Only the immutable root may be handed to a renderer. */
    public record Binding(Map<Object,Object> source, Map<String,Integer> lengths) {}
    public record Indexed(Node root, int nodes, int chars, Map<String,Binding> bindings) {}

    public static Indexed parseIndexed(Map<Object,Object> snapshot, Resources resources) {
        var parser = new LayoutSpec(resources, true);
        Node root = parser.read(snapshot, null, 1, "root", false);
        return new Indexed(root, parser.count, parser.chars, parser.ids);
    }

    @SuppressWarnings("unchecked") // Snapshot maps use Object keys for both child slots and attributes.
    private Node read(Map<?,?> table, Kind parent, int depth, String path, boolean patch) {
        if (depth > 24 || ++count > 256 || table.size() > 272)
            throw new IllegalArgumentException(path + " exceeds layout limit");
        LayoutClass widget = table.get(1) instanceof LayoutClass value ? value : null;
        Kind kind = Kind.named(table.get(1));
        if (kind == null)
            throw new IllegalArgumentException(path + "[1] expected " + Arrays.toString(Kind.values()));
        Map<?,?> source = table;
        if (widget != null) {
            // Normalize before merging the style so an explicit layout_width
            // wins over style.width. Keep the unmerged source for theme replay.
            Map<Object,Object> normalized = new LinkedHashMap<>();
            for (var entry : table.entrySet()) {
                Object key = entry.getKey();
                if ("orientation".equals(key)) {
                    kind = widget.oriented(entry.getValue(), path);
                    continue;
                }
                if (key instanceof String name) key = LayoutClass.canonical(name);
                if (normalized.containsKey(key))
                    throw new IllegalArgumentException(path + " duplicate layout attribute " + key);
                normalized.put(key, entry.getValue());
            }
            table = normalized;
        }
        if (table.containsKey("style")) {
            Object ref = table.get("style");
            if (!Property.style.accepts(ref) || resources == null)
                throw new IllegalArgumentException(path + ".style 需要可用的 @style/名称");
            Map<Object,Object> merged = new LinkedHashMap<>(
                    resources.catalog.style((String) ref, resources.locale, resources.night));
            merged.putAll(table);
            merged.remove("style");
            table = merged;
        }
        Map<String,Object> attrs = new HashMap<>();
        Map<String,Object> extras = widget == null ? Collections.emptyMap() : new LinkedHashMap<>();
        Map<String,Integer> lengths = indexed && table.containsKey("id") ? new HashMap<>() : null;
        int last = 1;
        for (var entry : table.entrySet()) {
            if (entry.getKey() instanceof Integer index && index > 0 && index <= 256) {
                last = Math.max(last, index);
                continue;
            }
            if (!(entry.getKey() instanceof String name))
                throw new IllegalArgumentException(path + " invalid layout key");
            Object v = entry.getValue();
            Property prop = Property.named(name);
            if (widget != null && prop == null) {
                String error = widget.listPropertyError(name);
                if (error != null) throw new IllegalArgumentException(path + " " + error);
                var attribute = widget.attribute(name);
                if (attribute != null && !attribute.accepts(v))
                    throw new IllegalArgumentException(path + "." + name + " 需要" + attribute.hint);
                if (!LayoutClass.extra(name, v) || v instanceof String s && (chars += s.length()) > 131072)
                    throw new IllegalArgumentException(path + "." + name + " invalid Java property");
                extras.put(name, v);
                continue;
            }
            if (widget != null) v = LayoutClass.normalize(prop, v);
            if (prop != null && v instanceof String literal) {
                String type = Property.referenceType(literal);
                if (type != null) {
                    if (!type.equals(prop.resourceType()))
                        throw new IllegalArgumentException(path + "." + name + " 不支持 " + literal);
                    if (resources == null) throw new IllegalArgumentException("未找到资源 " + literal);
                    v = resources.catalog.resolve(literal, resources.locale, resources.night, prop.resourceUnit());
                } else if (literal.startsWith("@@") && Property.referenceType(literal.substring(1)) != null) {
                    v = literal.substring(1);
                }
            }
            if (prop == null || !prop.allowed(kind, parent, widget) || !prop.accepts(v) ||
                    v instanceof String s && (chars += s.length()) > 131072)
                throw new IllegalArgumentException(path + "." + name + " invalid for " + kind);
            if (prop == Property.src && images.add((String) v) && images.size() > ImageAsset.MAX_IMAGES)
                throw new IllegalArgumentException(path + " exceeds image limit");
            if (lengths != null && v instanceof String text) lengths.put(name, text.length());
            if (prop == Property.id) {
                if (ids.containsKey(v)) throw new IllegalArgumentException(path + " duplicate id " + v);
                ids.put((String) v, indexed ? new Binding((Map<Object,Object>) source, lengths) : null);
            }
            attrs.put(name, v);
        }
        if (widget != null && widget.progress() && extras.get("progress") instanceof Integer progress) {
            if (Boolean.TRUE.equals(extras.get("indeterminate")))
                throw new IllegalArgumentException(path + " 不确定进度模式不能设置 progress");
            if (extras.get("max") instanceof Integer limit && progress > limit)
                throw new IllegalArgumentException(path + ".progress 不能大于 max");
            // Lua table iteration is unordered. Apply the range and mode first,
            // otherwise Android may clamp a valid initial value to the old maximum.
            extras.remove("progress");
            extras.put("progress", progress);
        }
        if (last != 1 && (patch || !LayoutClass.canContain(kind, widget)))
            throw new IllegalArgumentException(path + " " + (widget == null ? kind : widget.name) + " cannot contain children");
        List<Node> children = last == 1 ? Collections.emptyList() : new ArrayList<>(last - 1);
        for (int i = 2; i <= last; i++) {
            String childPath = path + "[" + i + "]";
            if (!(table.get(i) instanceof Map<?,?> child))
                throw new IllegalArgumentException(childPath + " expected child layout");
            children.add(read(child, kind, depth + 1, childPath, false));
        }
        if (!patch && widget != null && widget.textField() &&
                (children.size() != 1 || children.get(0).kind != Kind.Input))
            throw new IllegalArgumentException(path + " " + LayoutClass.FIELD_CHILD);
        return new Node(kind, attrs, children, widget, extras);
    }

    private static boolean range(Object value, int min, int max) {
        return value instanceof Integer i && i >= min && i <= max;
    }
}
