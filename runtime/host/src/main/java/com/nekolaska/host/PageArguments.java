package com.nekolaska.host;

import com.nekolaska.http.HttpOptions;
import org.luajvm.core.*;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Snapshot only the structured page APIs. Never pass a Lua table to an I/O thread. */
final class PageArguments {
    private PageArguments() {}
    record InvalidFileArgument(String reason) {}

    static Object[] freeze(String path, Varargs args, int skip) {
        int count = args.narg() - skip;
        if (path.equals("http.request")) {
            try {
                if (count != 1) throw new IllegalArgumentException();
                var fields = table(args.arg(skip + 1), 5);
                String endpoint = text(fields.remove("endpoint"), 256);
                String method = fields.containsKey("method") ? text(fields.remove("method"), 8) : "GET";
                var query = strings(fields.remove("query"), 32, 4096);
                var headers = strings(fields.remove("headers"), 8, 1024);
                String body = fields.containsKey("body") ? text(fields.remove("body"), 256 * 1024) : null;
                if (!fields.isEmpty()) throw new IllegalArgumentException();
                return new Object[]{new HttpOptions(endpoint, method, query, headers, body)};
            } catch (IllegalArgumentException bad) {
                return new Object[]{HttpOptions.invalid()};
            }
        }
        if (!path.startsWith("appfile.")) return null;
        try {
            boolean binary = path.equals("appfile.writeBytes");
            if (count != (binary || path.equals("appfile.write") ? 2 : 1)) return new Object[0];
            if (!(args.arg(skip + 1) instanceof LuaString pathValue)) return new Object[0];
            if (pathValue.rawlen() > 960) return new Object[]{new InvalidFileArgument("path")};
            String name = text(pathValue, 960);
            if (count == 1) return new Object[]{name};
            var data = args.arg(skip + 2);
            if (!(data instanceof LuaString s)) return new Object[0];
            if (s.rawlen() > 1024 * 1024) return new Object[]{new InvalidFileArgument("limit")};
            return new Object[]{name, binary ? Arrays.copyOf(s.contents, s.rawlen()) : text(s, 1024 * 1024)};
        } catch (IllegalArgumentException bad) {
            return new Object[]{new InvalidFileArgument("encoding")};
        }
    }

    private static Map<String,LuaValue> table(LuaValue value, int limit) {
        if (!(value instanceof LuaTable t) || t.getmetatable() != null) throw new IllegalArgumentException();
        var fields = new LinkedHashMap<String,LuaValue>();
        LuaValue key = LuaValue.NIL;
        while (true) {
            Varargs entry = t.next(key);
            key = entry.arg1();
            if (key.isnil()) return fields;
            if (fields.size() == limit) throw new IllegalArgumentException();
            fields.put(text(key, 4096), entry.arg(2));
        }
    }

    private static Map<String,String> strings(LuaValue value, int limit, int bytes) {
        var result = new LinkedHashMap<String,String>();
        if (value != null) table(value, limit).forEach((k, v) -> result.put(k, text(v, bytes)));
        return result;
    }

    private static String text(LuaValue value, int limit) {
        if (!(value instanceof LuaString s) || s.rawlen() > limit) throw new IllegalArgumentException();
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(s.contents, 0, s.rawlen())).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException(invalid);
        }
    }

    static LuaValue reply(Globals g, Object value) {
        if (value instanceof ExternalRequest.Result result) return result.decode(g);
        if (value instanceof byte[] data) return LuaValue.valueOf(data);
        if (value instanceof String[] names) {
            var list = new LuaTable(g);
            for (int i = 0; i < names.length; i++) list.rawset(i + 1, LuaValue.valueOf(names[i]));
            return list;
        }
        if (value instanceof PageRows rows) return rows.toTable();
        return LuaTaskHost.toLua(value);
    }
}
