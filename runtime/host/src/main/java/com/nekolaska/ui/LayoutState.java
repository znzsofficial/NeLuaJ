package com.nekolaska.ui;

import com.nekolaska.layout.LayoutClass;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.LayoutSpec.Node;
import com.nekolaska.layout.LayoutSpec.Resources;
import java.util.*;

/** Lua lane only. Owns a detached, bounded tree. Only immutable nodes cross to the UI. */
final class LayoutState {
    private final Resources system;
    private Resources current;
    private Map<Object,Object> source;
    private Map<String,LayoutSpec.Binding> targets = Collections.emptyMap();
    private int chars;
    private int nodes;

    LayoutState(Resources system) { this.system = current = system; }
    Resources resources() { return current; }

    Node mount(Map<Object,Object> snapshot) {
        if (source != null) throw new IllegalStateException("Layout already mounted");
        var parsed = LayoutSpec.parseIndexed(snapshot, current);
        source = snapshot;
        install(parsed);
        return parsed.root();
    }

    private void install(LayoutSpec.Indexed parsed) {
        nodes = parsed.nodes();
        chars = parsed.chars();
        targets = parsed.bindings();
    }

    /** Dynamic children are appended on Android only, never mixed into theme replay. */
    int nativeCapacity(String parent, String id) {
        var table = targets.get(parent);
        var type = table == null ? null : table.source().get(1);
        var widget = type instanceof LayoutClass value ? value : null;
        if (type == null || !LayoutClass.canContain(LayoutSpec.Kind.named(type), widget)
                || widget != null && widget.textField())
            throw new IllegalArgumentException("Expected a mounted Column, Row or Box: " + parent);
        if (!LayoutSpec.Property.id.accepts(id) || targets.containsKey(id))
            throw new IllegalArgumentException("Invalid or duplicate widget id: " + id);
        return 256 - nodes;
    }

    Node update(String id, Map<Object,Object> fields) {
        var binding = targets.get(id);
        if (binding == null) throw new IllegalArgumentException("Unknown layout id: " + id);
        var target = binding.source();
        Map<Object,Object> patch = new LinkedHashMap<>();
        patch.put(1, target.get(1));
        for (var field : fields.entrySet()) {
            if (!(field.getKey() instanceof String name) || !switch (name) {
                case "text", "hint", "enabled", "checked", "description", "textSize",
                        "textColor", "background", "bold", "padding" -> true;
                default -> false;
            }) throw new IllegalArgumentException("Unsupported update: " + field.getKey());
            patch.put(name, field.getValue());
        }
        Node result = LayoutSpec.parsePatch(patch, current);
        Map<String,Integer> sizes = binding.lengths();
        int next = chars;
        for (Object key : fields.keySet()) {
            Object value = result.get((String) key);
            next += (value instanceof String text ? text.length() : 0) - sizes.getOrDefault(key, 0);
        }
        if (next > 131072) throw new IllegalArgumentException("Layout text limit exceeded");
        for (Object key : fields.keySet()) {
            Object value = result.get((String) key);
            sizes.put((String) key, value instanceof String text ? text.length() : 0);
        }
        target.putAll(fields);
        chars = next;
        return result;
    }

    record Change(Node before, Node after) {}

    Change theme(String mode) {
        if (system == null) throw new IllegalStateException("Theme unavailable");
        boolean night = switch (mode) {
            case "system" -> system.night;
            case "light" -> false;
            case "dark" -> true;
            default -> throw new IllegalArgumentException("Expected system, light or dark");
        };
        if (night == current.night) return null;
        Resources next = new Resources(system.catalog, system.locale, night);
        Change change = null;
        if (source != null) {
            Node before = LayoutSpec.parse(source, current);
            var after = LayoutSpec.parseIndexed(source, next);
            change = new Change(before, after.root());
            install(after);
        }
        current = next;
        return change;
    }
}
