package com.nekolaska.host;

import org.luajvm.core.*;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.function.Function;

/** One strict UTF-8 document. No coercion, Java reflection, Lua callbacks or process-global values. */
final class LuaJson {
    private static final int BYTES = 256 * 1024, VALUES = 16384, DEPTH = 64;
    private final LuaValue jsonNull = new LuaUserdata(new Object());

    // Empty tables are ambiguous. A marker subclass keeps [] distinct without a metatable.
    private static final class Array extends LuaTable {}
    private static final class Invalid extends RuntimeException {
        Invalid(String description) { super("JSON：" + description); }
    }

    static void install(Globals globals) {
        var codec = new LuaJson();
        var api = new LuaTable();
        api.set("null", codec.jsonNull);
        api.set("array", operation(0, ignored -> new Array()));
        api.set("decode", operation(1, value -> codec.new Reader(utf8(value)).document()));
        api.set("encode", operation(1, value -> codec.new Writer().document(value)));
        globals.set("json", api);
    }

    private static LuaFunction operation(int count, Function<LuaValue,LuaValue> body) {
        return new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                try {
                    if (args.narg() != count) throw new Invalid("参数数量应为 " + count);
                    return body.apply(args.arg1());
                } catch (Invalid failure) {
                    return LuaValue.varargsOf(NIL, valueOf(failure.getMessage()));
                }
            }
        };
    }

    private static String utf8(LuaValue value) {
        if (!(value instanceof LuaString s)) throw new Invalid("需要 UTF-8 字符串");
        if (s.rawlen() > BYTES) throw new Invalid("字符串超过 256 KiB");
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(s.contents, 0, s.rawlen())).toString();
        } catch (CharacterCodingException malformed) {
            throw new Invalid("无效 UTF-8");
        }
    }

    private final class Reader {
        final String text;
        int pos, remaining = VALUES;
        Reader(String text) { this.text = text; }

        LuaValue document() {
            var result = value(0);
            space();
            if (pos != text.length()) throw error("多余内容");
            return result;
        }

        private Invalid error(String reason) { return new Invalid(reason + "，位置 " + (pos + 1)); }
        private void space() {
            while (pos < text.length() && " \t\r\n".indexOf(text.charAt(pos)) >= 0) pos++;
        }
        private boolean take(char c) {
            if (pos >= text.length() || text.charAt(pos) != c) return false;
            pos++;
            return true;
        }
        private void expect(char c) {
            if (!take(c)) throw error("需要 " + c);
        }

        private LuaValue value(int depth) {
            space();
            if (--remaining < 0) throw error("值数量超限");
            if (pos >= text.length()) throw error("缺少值");
            char first = text.charAt(pos);
            if (first == '"') return LuaValue.valueOf(string());
            if (text.startsWith("null", pos)) { pos += 4; return jsonNull; }
            if (text.startsWith("true", pos)) { pos += 4; return LuaValue.TRUE; }
            if (text.startsWith("false", pos)) { pos += 5; return LuaValue.FALSE; }
            if (first != '[' && first != '{') return number();
            if (depth >= DEPTH) throw error("嵌套超限");
            pos++;
            boolean array = first == '[';
            char close = array ? ']' : '}';
            LuaTable table = array ? new Array() : new LuaTable();
            space();
            if (take(close)) return table;
            int index = 1;
            do {
                if (array) table.rawset(index++, value(depth + 1));
                else {
                    space();
                    var key = LuaValue.valueOf(string());
                    if (!table.rawget(key).isnil()) throw error("重复对象键");
                    space();
                    expect(':');
                    table.rawset(key, value(depth + 1));
                }
                space();
            } while (take(','));
            expect(close);
            return table;
        }

        private void digits() {
            int start = pos;
            while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') pos++;
            if (start == pos) throw error("需要数字");
        }

        private LuaValue number() {
            int start = pos;
            take('-');
            if (!take('0')) digits();
            boolean decimal = take('.');
            if (decimal) digits();
            if (take('e') || take('E')) {
                decimal = true;
                if (!take('+')) take('-');
                digits();
            }
            if (pos - start > 128) throw error("数字过长");
            String token = text.substring(start, pos);
            try {
                if (!decimal) return LuaValue.valueOf(Long.parseLong(token));
                double d = Double.parseDouble(token);
                if (Double.isFinite(d)) return LuaValue.valueOf(d);
            } catch (NumberFormatException ignored) { }
            throw error("数字超出范围");
        }

        private String string() {
            expect('"');
            var result = new StringBuilder();
            boolean high = false;
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"' && !high) return result.toString();
                if (c < 32) throw error("未转义的控制字符");
                if (c == '\\') c = escape();
                if (high != Character.isLowSurrogate(c)) throw error("无效 Unicode 代理对");
                high = Character.isHighSurrogate(c);
                result.append(c);
            }
            throw error("字符串未结束");
        }

        private char escape() {
            if (pos == text.length()) throw error("缺少转义字符");
            char c = text.charAt(pos++);
            return switch (c) {
                case '"', '/', '\\' -> c;
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 'b' -> '\b';
                case 't' -> '\t';
                case 'f' -> '\f';
                case 'u' -> {
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        if (pos == text.length()) throw error("不完整 Unicode 转义");
                        char digit = text.charAt(pos++);
                        int hex = Character.digit(digit, 16);
                        if (digit > 127 || hex < 0) throw error("无效 Unicode 转义");
                        code = code * 16 + hex;
                    }
                    yield (char) code;
                }
                default -> throw error("未知转义");
            };
        }
    }

    private final class Writer {
        private final StringBuilder out = new StringBuilder();
        private final IdentityHashMap<LuaTable,Boolean> path = new IdentityHashMap<>();
        private int remaining = VALUES;

        LuaValue document(LuaValue value) {
            write(value);
            byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > BYTES) throw new Invalid("输出超过 256 KiB");
            return LuaString.valueOfOwned(bytes);
        }

        private void write(LuaValue value) {
            if (--remaining < 0) throw new Invalid("值数量超限");
            if (value == jsonNull || value.isnil()) out.append("null");
            else if (value.isboolean()) out.append(value.toboolean());
            else if (value instanceof LuaInteger) out.append(value.tolong());
            else if (value instanceof LuaFloat && Double.isFinite(value.todouble())) out.append(value.todouble());
            else if (value instanceof LuaString) quote(value);
            else if (value instanceof LuaTable t) table(t);
            else throw new Invalid("不支持的值类型或非有限数字");
            if (out.length() > BYTES) throw new Invalid("输出超过 256 KiB");
        }

        private void table(LuaTable table) {
            if (table.getmetatable() != null) throw new Invalid("不支持含元表的表");
            if (path.size() >= DEPTH) throw new Invalid("嵌套超限");
            if (path.put(table, true) != null) throw new Invalid("循环引用");
            boolean array = table instanceof Array || !table.rawget(1).isnil();
            out.append(array ? '[' : '{');
            LuaValue key = LuaValue.NIL;
            int count = 0;
            while (true) {
                var entry = table.next(key);
                key = entry.arg1();
                if (key.isnil()) break;
                if (count++ >= VALUES) throw new Invalid("值数量超限");
                if (array) {
                    if (!(key instanceof LuaInteger) || key.tolong() <= 0) throw new Invalid("数组键必须是正整数");
                } else {
                    if (!(key instanceof LuaString)) throw new Invalid("对象键必须是字符串");
                    if (count > 1) out.append(',');
                    quote(key);
                    out.append(':');
                    write(entry.arg(2));
                }
            }
            // Hash iteration order is unrelated to the sequence, including integer keys.
            if (array) for (int i = 1; i <= count; i++) {
                var value = table.rawget(i);
                if (value.isnil()) throw new Invalid("数组缺少下标 " + i);
                if (i > 1) out.append(',');
                write(value);
            }
            path.remove(table);
            out.append(array ? ']' : '}');
        }

        private void quote(LuaValue value) {
            String s = utf8(value);
            out.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\') out.append('\\').append(c);
                else if (c < 32) out.append("\\u00").append(Character.forDigit(c >>> 4, 16))
                        .append(Character.forDigit(c & 15, 16));
                else out.append(c);
                if (out.length() > BYTES) throw new Invalid("输出超过 256 KiB");
            }
            out.append('"');
        }
    }
}
