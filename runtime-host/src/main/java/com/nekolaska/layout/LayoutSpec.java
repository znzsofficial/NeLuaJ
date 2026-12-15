package com.nekolaska.layout;

import java.util.*;
import java.util.regex.Pattern;

/** Shared by the static editor preview and the VM. No View, callback or Lua value survives parsing. */
public final class LayoutSpec {
    public enum Kind { Column, Row, Box, Text, Button }
    private static final Pattern ID = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,63}");
    private static final Pattern COLOR = Pattern.compile("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})");
    private final Set<String> ids = new HashSet<>();
    private int count;
    private int chars;

    private LayoutSpec() {}

    public static final class Node {
        public final Kind kind;
        public final String id;
        public final List<Node> children;
        private final Map<String,Object> attrs;

        private Node(Kind kind, Map<String,Object> attrs, List<Node> children) {
            this.kind = kind;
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
        return new LayoutSpec().read(table, null, 1, "root");
    }

    private Node read(Map<?,?> table, Kind parent, int depth, String path) {
        if (depth > 24 || ++count > 256 || table.size() > 272)
            throw new IllegalArgumentException(path + " exceeds layout limit");
        Kind kind;
        try {
            kind = Kind.valueOf(table.get(1) instanceof String name ? name : "");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(path + "[1] expected Column, Row, Box, Text or Button");
        }
        boolean text = kind == Kind.Text || kind == Kind.Button;
        boolean linear = kind == Kind.Column || kind == Kind.Row;
        Map<String,Object> attrs = new HashMap<>();
        int last = 1;
        for (var entry : table.entrySet()) {
            if (entry.getKey() instanceof Integer index && index > 0 && index <= 256) {
                last = Math.max(last, index);
                continue;
            }
            if (!(entry.getKey() instanceof String name))
                throw new IllegalArgumentException(path + " invalid layout key");
            Object v = entry.getValue();
            boolean valid = switch (name) {
                case "id" -> v instanceof String id && ID.matcher(id).matches();
                case "gap" -> linear && range(v, 0, 512);
                case "padding" -> range(v, 0, 512);
                case "width", "height" -> parent != null &&
                        ("match".equals(v) || "wrap".equals(v) || range(v, 0, 4096));
                case "weight" -> (parent == Kind.Row || parent == Kind.Column) && range(v, 1, 100);
                case "text" -> text && v instanceof String s && (chars += s.length()) <= 131072;
                case "textSize" -> text && range(v, 1, 128);
                case "bold" -> text && v instanceof Boolean;
                case "textColor" -> text && v instanceof String color && COLOR.matcher(color).matches();
                case "background" -> kind != Kind.Button && v instanceof String color && COLOR.matcher(color).matches();
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException(path + "." + name + " invalid for " + kind);
            if (name.equals("id") && !ids.add((String) v))
                throw new IllegalArgumentException(path + " duplicate id " + v);
            attrs.put(name, v);
        }
        if (text && last != 1) throw new IllegalArgumentException(path + " cannot contain children");
        List<Node> children = new ArrayList<>();
        for (int i = 2; i <= last; i++) {
            String childPath = path + "[" + i + "]";
            if (!(table.get(i) instanceof Map<?,?> child))
                throw new IllegalArgumentException(childPath + " expected child layout");
            children.add(read(child, kind, depth + 1, childPath));
        }
        return new Node(kind, attrs, children);
    }

    private static boolean range(Object value, int min, int max) {
        return value instanceof Integer i && i >= min && i <= max;
    }
}
