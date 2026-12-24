package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec.Kind;
import com.nekolaska.layout.LayoutSpec.Node;
import com.nekolaska.layout.ViewMethod;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.*;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Page-local Lua functions, never a raw View or a synchronous trip to the UI thread. */
final class WidgetHandles implements AutoCloseable {
    interface Commands {
        void text(String id, String value);
        void error(String id, String message);
        void focus(String id);
        void enabled(String id, boolean value);
        void click(String id, Runnable action);
    }

    // An earlier queued write or an IME callback preceding the last write must
    // not roll back a value that the Lua lane already published.
    private static final class Text {
        volatile String value;
        long revision, applied;
        Text(String initial) { value = initial; }
        synchronized long publish(String next) {
            value = next;
            return ++revision;
        }
        synchronized void applied(long version) { applied = version; }
        synchronized void input(String next) {
            if (revision == applied) value = next;
        }
    }

    private volatile Commands commands;
    private final Map<String,Text> labels = new HashMap<>();
    private final Map<String,Runnable> clicks = new HashMap<>();

    WidgetHandles(Commands commands) { this.commands = commands; }

    LuaTable create(Node root) {
        LuaTable result = new LuaTable();
        index(root, result);
        return result;
    }

    private void index(Node node, LuaTable result) {
        String id = node.id;
        if (id != null) {
            LuaTable entry = new LuaTable();
            result.set(id, entry);
            if (node.kind.label()) labels.put(id, new Text(Objects.toString(node.get("text"), "")));
            for (ViewMethod method : ViewMethod.values()) if (method.allowed(node.kind)) {
                entry.set(method.name(), new LuaFunction() {
                    @Override public Varargs call(Varargs args) {
                        if (args.narg() != method.arity())
                            throw new LuaError(method + " expects " + method.arity() + " arguments");
                        return invokeMethod(id, method, args.arg1());
                    }
                });
            }
        }
        for (Node child : node.children) index(child, result);
    }

    private Varargs invokeMethod(String id, ViewMethod method, LuaValue value) {
        var target = commands;
        if (target == null) throw new LuaError("Page closed");
        switch (method) {
            case getText -> { return LuaValue.valueOf(labels.get(id).value); }
            case setText -> target.text(id, string(value));
            case setError -> {
                String message = value.isnil() ? "" : string(value);
                target.error(id, message.isEmpty() ? null : message);
            }
            case requestFocus -> target.focus(id);
            case setEnabled -> {
                if (!value.isboolean()) throw new LuaError("Expected boolean");
                target.enabled(id, value.toboolean());
            }
            case setOnClickListener -> {
                var page = PageJavaContext.current();
                Runnable action = value.isnil() ? null :
                        (Runnable) page.createProxy(new Class<?>[]{Runnable.class}, value);
                Runnable old = action == null ? clicks.remove(id) : clicks.put(id, action);
                if (old != null) page.releaseProxy(old);
                target.click(id, action);
            }
        }
        return LuaValue.NONE;
    }

    private static String string(LuaValue value) {
        if (!(value instanceof LuaString text) || text.rawlen() > 524288)
            throw new LuaError("Expected bounded text");
        String result = text.toJavaString();
        if (result.length() > 131072) throw new LuaError("Text too long");
        return result;
    }

    void input(String id, String next) { labels.get(id).input(next); }

    Runnable publish(String id, String value) {
        Text label = labels.get(id);
        if (label == null) return () -> {};
        long version = label.publish(Objects.toString(value, ""));
        return () -> label.applied(version);
    }

    void theme(Node before, Node after) {
        if (after.id != null && after.kind != Kind.Input && after.get("text") instanceof String text &&
                !text.equals(before.get("text"))) labels.get(after.id).value = text;
        for (int i = 0; i < after.children.size(); i++)
            theme(before.children.get(i), after.children.get(i));
    }

    @Override public void close() { commands = null; }
}
