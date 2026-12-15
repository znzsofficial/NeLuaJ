package com.nekolaska.host;

import org.luajvm.core.LuaTable;
import java.util.*;
import java.util.function.IntFunction;

/** Bounded detached page. Only the owning Lua thread materializes VM objects. */
public final class PageRows {
    private final String[] fields;
    private final Object[][] rows;

    public PageRows(int total, long offset, long limit, String[] fields, IntFunction<Object[]> read) {
        if (total < 0 || offset < 0 || offset > total || limit < 1 || limit > 128
                || fields.length == 0 || fields.length > 32) throw new IllegalArgumentException("Invalid page");
        this.fields = fields.clone();
        Set<String> names = new HashSet<>();
        for (String field : this.fields)
            if (field == null || field.isEmpty() || !names.add(field)) throw new IllegalArgumentException("Invalid column");
        rows = new Object[(int)Math.min(total - offset, limit)][];
        int budget = 128 * 1024;
        for (int i = 0; i < rows.length; i++) {
            Object[] row = read.apply((int)offset + i).clone();
            if (row.length != fields.length) throw new IllegalArgumentException("Invalid width");
            for (Object value : row) {
                if (value instanceof String text) {
                    if ((budget -= text.length()) < 0) throw new IllegalArgumentException("Page too large");
                } else if (value != null && !(value instanceof Boolean || value instanceof Long
                        || value instanceof Integer || value instanceof Double))
                    throw new IllegalArgumentException("Expected a scalar");
            }
            rows[i] = row;
        }
    }

    LuaTable toTable() {
        LuaTable list = new LuaTable();
        for (int i = 0; i < rows.length; i++) {
            LuaTable row = new LuaTable();
            for (int j = 0; j < fields.length; j++) row.set(fields[j], LuaTaskHost.toLua(rows[i][j]));
            list.set(i + 1, row);
        }
        return list;
    }
}
