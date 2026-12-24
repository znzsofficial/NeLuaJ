package com.nekolaska.host;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import org.luajvm.core.*;
import org.luajvm.vm.LuaChunk;

/** Freeze on the page, thaw once in a fresh worker. No page VM objects cross threads. */
final class BackgroundClosure {
    private static final Object ENV = new Object();
    private record Code(byte[] bytes, Cell[] cells) {}
    private static final class Cell { Object value; }
    private static final class Data { final ArrayList<Object> pairs = new ArrayList<>(); }
    private final Code root;

    /** Return only data, never code or the worker environment. Keep aliases across multiple returns. */
    private record Results(Object[] items) {}

    static Object[] pack(Varargs output) {
        if (output.narg() > 128) throw new LuaError("后台任务返回值过多");
        Freeze data = new Freeze(null);
        Object[] values = new Object[output.narg()];
        for (int i = 0; i < values.length; i++) values[i] = data.copy(output.arg(i + 1), 0);
        return new Object[]{new Results(values)};
    }

    static Varargs unpack(Globals page, Object[] values, boolean protectedReply) {
        int offset = protectedReply ? 1 : 0;
        boolean snapshot = values.length == 1 && values[0] instanceof Results;
        Object[] items = snapshot ? ((Results) values[0]).items : values;
        LuaValue[] args = new LuaValue[items.length + offset];
        if (protectedReply) args[0] = LuaValue.TRUE;
        Thaw thaw = snapshot ? new Thaw(page) : null;
        try {
            for (int i = 0; i < items.length; i++) {
                Object item = items[i];
                args[i + offset] = snapshot ? thaw.read(item)
                        : PageArguments.reply(page, item);
            }
            return Varargs.of(args);
        } finally {
            if (thaw != null) for (LuaValue value : thaw.values.values())
                page.registry.rawset(value, LuaValue.NIL);
        }
    }

    BackgroundClosure(Globals page, LuaValue function) {
        if (!(function instanceof LuaClosure))
            throw new LuaError("Task.background 需要普通 Lua 函数");
        root = (Code) new Freeze(page).copy(function, 0);
    }

    private static final class Freeze {
        final Globals page;
        final IdentityHashMap<Object,Object> seen = new IdentityHashMap<>();
        // Bound synchronous traversal, including repeated references and captured helpers.
        int remaining = 16384, bytes = 512 * 1024, functions = 32;
        Freeze(Globals page) { this.page = page; }

        Object copy(LuaValue value, int depth) {
            if (--remaining < 0 || depth > 32)
                throw new LuaError("后台任务捕获过多，请使用独立 Worker");
            if (value == page) return ENV;
            Object prior = seen.get(value);
            if (prior != null) return prior;
            if (value instanceof LuaString text) {
                charge(text.rawlen());
                return text.bytes().clone();
            }
            if (page != null && value instanceof LuaClosure fn) {
                if (--functions < 0) throw new LuaError("后台任务捕获函数过多");
                byte[] body = LuaChunk.dump(fn.p, false);
                charge(body.length);
                Code code = new Code(body, new Cell[fn.upvals.length]);
                seen.put(fn, code);
                for (int i = 0; i < fn.upvals.length; i++) {
                    UpVal slot = fn.upvals[i];
                    Cell cell = (Cell) seen.get(slot);
                    if (cell == null) {
                        cell = new Cell();
                        seen.put(slot, cell);
                        cell.value = copy(slot.get(), depth + 1);
                    }
                    code.cells[i] = cell;
                }
                return code;
            }
            if (value.getClass() == LuaTable.class && value.getmetatable() == null) {
                Data data = new Data();
                seen.put(value, data);
                LuaValue key = LuaValue.NIL;
                while (true) {
                    Varargs pair = ((LuaTable) value).nextEntry(key);
                    if (pair.narg() == 0) break;
                    key = pair.arg1();
                    data.pairs.add(copy(key, depth + 1));
                    data.pairs.add(copy(pair.arg(2), depth + 1));
                }
                return data;
            }
            if (value.isnil() || value.isboolean() || value instanceof LuaInteger || value instanceof LuaFloat)
                return LuaTaskHost.toHost(value);
            throw new LuaError("后台任务不能" + (page == null ? "返回 " : "捕获 ") +
                    value.typeName() + "，请只传普通数据，在页面回调中访问控件");
        }

        void charge(int size) {
            if ((bytes -= size) < 0) throw new LuaError("后台任务快照过大，请使用独立 Worker");
        }
    }

    LuaFunction restore(Globals worker) {
        return new Thaw(worker).read(root).checkfunction();
    }

    private static final class Thaw {
        final Globals worker;
        final IdentityHashMap<Object,LuaValue> values = new IdentityHashMap<>();
        final IdentityHashMap<Cell,UpVal> cells = new IdentityHashMap<>();
        Thaw(Globals worker) { this.worker = worker; }

        // The VM collector does not scan Java locals. Keep partially restored
        // objects rooted until this single-use worker state is closed.
        void pin(Object source, LuaValue value) {
            values.put(source, value);
            worker.registry.rawset(value, LuaValue.TRUE);
        }

        LuaValue read(Object source) {
            if (source == ENV) return worker;
            LuaValue prior = values.get(source);
            if (prior != null) return prior;
            if (source instanceof byte[] bytes) return LuaString.newLstr(bytes, 0, bytes.length);
            if (source instanceof Data data) {
                LuaTable table = new LuaTable(worker);
                pin(source, table);
                for (int i = 0; i < data.pairs.size(); i += 2)
                    table.rawset(read(data.pairs.get(i)), read(data.pairs.get(i + 1)));
                return table;
            }
            if (source instanceof Code code) {
                LuaClosure fn = (LuaClosure) worker.loadBytes(code.bytes, "@background", "b", worker).arg1();
                pin(source, fn);
                for (int i = 0; i < code.cells.length; i++) {
                    Cell cell = code.cells[i];
                    UpVal slot = cells.get(cell);
                    if (slot == null) {
                        slot = UpVal.closedOf(LuaValue.NIL);
                        cells.put(cell, slot);
                        slot.set(read(cell.value));
                    }
                    fn.upvals[i] = slot;
                }
                return fn;
            }
            return LuaTaskHost.toLua(source);
        }
    }
}
