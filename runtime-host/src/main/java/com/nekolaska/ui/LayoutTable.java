package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec;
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
    // Allow the shared text budget in three-byte UTF-8 plus keys and style strings.
    private int nodes = 256, entries = 4096, bytes = 512 * 1024;

    private LayoutTable() {}

    public static LayoutSpec.Node parse(LuaTable root) {
        return LayoutSpec.parse(new LayoutTable().copy(root, 1));
    }

    private Map<Object, Object> copy(LuaTable table, int depth) {
        if (depth > 24 || --nodes < 0) throw new IllegalArgumentException("Layout tree limit exceeded");
        if (table.getmetatable() != null) throw new IllegalArgumentException("Layout metatables are unsupported");
        if (ancestors.put(table, true) != null) throw new IllegalArgumentException("Cyclic layout");
        Map<Object, Object> node = new LinkedHashMap<>();
        LuaValue key = LuaValue.NIL;
        while (true) {
            Varargs pair = table.nextEntry(key);
            key = pair.arg1();
            if (key.isnil()) break;
            if (--entries < 0) throw new IllegalArgumentException("Layout field limit exceeded");
            Object name;
            if (key instanceof LuaInteger number && number.tolong() > 0 && number.tolong() <= 256) {
                name = (int) number.tolong();
            } else if (key instanceof LuaString text) name = decode(text);
            else throw new IllegalArgumentException("Expected a layout attribute or child index");

            LuaValue item = pair.arg(2);
            Object value;
            if (item instanceof LuaString text) value = decode(text);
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
