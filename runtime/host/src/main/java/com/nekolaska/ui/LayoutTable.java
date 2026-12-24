package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec;
import org.luajvm.bind.JavaClass;
import org.luajvm.core.*;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Snapshot on the owning Lua lane. Only validated plain data reaches the UI thread. */
public final class LayoutTable {
    private final IdentityHashMap<LuaTable, Boolean> ancestors = new IdentityHashMap<>();
    private final CharsetDecoder decoder = UTF_8.newDecoder();
    // Parent keys and values are copied into locals before descending into a child.
    private final LuaValue[] pair = new LuaValue[2];
    // Allow the shared text budget in three-byte UTF-8 plus keys and style strings.
    private int nodes = 256, entries = 4096, bytes = 512 * 1024;

    private final NativeLayout<?, ?> nativeLayout;
    private LayoutTable(NativeLayout<?, ?> nativeLayout) { this.nativeLayout = nativeLayout; }

    public static LayoutSpec.Node parse(LuaTable root) {
        return parse(root, null);
    }

    public static LayoutSpec.Node parse(LuaTable root, LayoutSpec.Resources resources) {
        return LayoutSpec.parse(snapshot(root), resources);
    }

    static Map<Object,Object> snapshot(LuaTable table) { return snapshot(table, null); }

    static Map<Object,Object> snapshot(LuaTable table, NativeLayout<?, ?> nativeLayout) {
        return new LayoutTable(nativeLayout).copy(table, 1);
    }

    private Map<Object, Object> copy(LuaTable table, int depth) {
        if (depth > 24 || --nodes < 0) throw new IllegalArgumentException("Layout tree limit exceeded");
        if (table.getmetatable() != null) throw new IllegalArgumentException("Layout metatables are unsupported");
        if (ancestors.put(table, true) != null) throw new IllegalArgumentException("Cyclic layout");
        Map<Object, Object> node = new LinkedHashMap<>();
        boolean widget = nativeLayout != null && table.rawget(LuaInteger.valueOf(1)) instanceof JavaClass;
        LuaValue key = LuaValue.NIL;
        while (table.nextEntryOnStack(key, pair, 0) != 0) {
            key = pair[0];
            if (--entries < 0) throw new IllegalArgumentException("Layout field limit exceeded");
            Object name;
            if (key instanceof LuaInteger number && number.tolong() > 0 && number.tolong() <= 256) {
                name = (int) number.tolong();
            } else if (key instanceof LuaString text) name = decode(text);
            else throw new IllegalArgumentException("Expected a layout attribute or child index");

            LuaValue item = pair[1];
            Object value;
            if (widget && Integer.valueOf(1).equals(name) && item instanceof JavaClass type)
                value = nativeLayout.describe((Class<?>) type.touserdata());
            else if (widget && name instanceof String && item instanceof LuaFunction handler)
                value = nativeLayout.event(handler);
            else if (widget && name instanceof String && item instanceof LuaFloat number && Double.isFinite(number.todouble()))
                value = number.todouble();
            else if (item instanceof LuaString text) value = decode(text);
            else if (item instanceof LuaBoolean flag) value = flag.toboolean();
            else if (item instanceof LuaInteger number && (int) number.tolong() == number.tolong())
                value = (int) number.tolong();
            else if (item instanceof LuaTable child) value = copy(child, depth + 1);
            else throw new IllegalArgumentException("Unsupported layout value at " + name);
            node.put(name, value);
        }
        ancestors.remove(table);
        return node;
    }

    private String decode(LuaString text) {
        int length = text.rawlen();
        if ((bytes -= length) < 0) throw new IllegalArgumentException("Layout text limit exceeded");
        try {
            return decoder.decode(ByteBuffer.wrap(text.contents, 0, length)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid UTF-8 layout string", e);
        }
    }
}
