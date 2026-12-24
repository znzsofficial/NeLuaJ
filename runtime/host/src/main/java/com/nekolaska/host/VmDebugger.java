package com.nekolaska.host;

import org.luajvm.core.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * One isolated debug execution. Install before invoking the chunk on the host's dedicated
 * worker. That worker alone reads Lua state and waits at a line hook. The controller
 * only receives bounded Java values. Dispose of the entire isolated state after execution.
 */
public final class VmDebugger implements AutoCloseable {
    public record Local(String name, String value, String type, List<Local> children) {
        public Local(String name, String value, String type) { this(name, value, type, Collections.emptyList()); }
    }
    public record Frame(String path, int line, List<Local> locals, long invocation,
                        List<Integer> declarations, boolean localsTruncated) {}
    public record Snapshot(String path, int line, List<Frame> frames, boolean framesTruncated) {}
    private final Map<CallInfo, Long> invocations = new IdentityHashMap<>();
    private long serial;

    /** Host control transfer, outside Lua error handling (including protected calls). */
    public static final class Stopped extends Error {
        private final boolean limit;
        private Stopped(boolean limit) {
            super(limit ? "调试执行超过 200 万条 VM 指令" : "调试已停止", null, false, false);
            this.limit = limit;
        }
        public boolean limitExceeded() { return limit; }
    }

    private static final int POLL = 1000;
    private final Map<String, Set<Integer>> points = new HashMap<>();
    private final Consumer<Snapshot> onPause;
    private boolean installed, waiting;
    private volatile boolean stopped;
    public enum Motion { CONTINUE, INTO, OVER, OUT }
    private Motion motion;
    private int remaining = 2_000_000;

    /** Project-relative file names, one-based lines. An empty set stops at the first source line. */
    public VmDebugger(Map<String, Set<Integer>> breakpoints, Consumer<Snapshot> paused) {
        onPause = Objects.requireNonNull(paused);
        int count = 0;
        for (var entry : breakpoints.entrySet()) {
            String path = entry.getKey();
            var lines = entry.getValue();
            if (path.isEmpty() || path.length() > 240 || lines.size() > 256 - count)
                throw new IllegalArgumentException("断点路径或数量超出限制");
            count += lines.size();
            if (lines.stream().anyMatch(n -> n == null || n < 1)) throw new IllegalArgumentException("无效断点行号");
            if (!lines.isEmpty()) points.put(path, new HashSet<>(lines));
        }
        motion = points.isEmpty() ? Motion.INTO : Motion.CONTINUE;
    }

    /** Native hook as supported by Globals.resolveHook. No Lua debug library or expression evaluator. */
    public synchronized void install(Globals state) {
        if (stopped) throw new Stopped(false);
        LuaThread thread = Objects.requireNonNull(state.running);
        if (installed || thread.hookmask != 0 || thread.ci != thread.base_ci)
            throw new IllegalStateException("调试需要独立且未开始执行的 VM");
        installed = true;
        LuaFunction hook = new LuaFunction() {
            private LuaString source;
            private String activePath;
            private Set<Integer> activeLines = Collections.emptySet();
            // Only the VM worker touches frame references. Do not use the truncated UI stack.
            private final Set<CallInfo> targets = Collections.newSetFromMap(new IdentityHashMap<>());

            @Override public Varargs call(Varargs args) {
                if (stopped || Thread.currentThread().isInterrupted()) abort(false);
                if (args.arg(2).isnil()) { // count event or stripped line metadata
                    String event = args.arg(1).toJavaString();
                    if ("count".equals(event) && (remaining -= POLL) <= 0) abort(true);
                    // Stack nodes are recycled, including in-place tail calls to the same closure.
                    if ("call".equals(event) || "tail call".equals(event)) {
                        CallInfo entered = state.running.ci.previous;
                        targets.remove(entered);
                        invocations.remove(entered);
                    }
                } else {
                    int line = args.optint(2, -1);
                    LuaThread active = state.running;
                    CallInfo ci = active.ci.previous;
                    if (line <= 0 || ci == null || !ci.isLua()) return LuaValue.NONE;
                    // Keep this one-entry cache on the VM-owned hook. A loop in a module
                    // with no matching breakpoint need not decode its path on each pass.
                    LuaString name = CallInfo.ciFunc(active, ci).p.source;
                    if (name != source) {
                        source = name;
                        activePath = path(active, ci);
                        activeLines = points.getOrDefault(activePath, Collections.emptySet());
                    }
                    if (activePath != null && (activeLines.contains(line) || motion == Motion.INTO || targets.contains(ci))) {
                        targets.clear();
                        visit(active, activePath, line);
                        if (motion == Motion.OVER || motion == Motion.OUT) {
                            CallInfo start = motion == Motion.OVER ? ci : ci.previous;
                            for (CallInfo frame = start; frame != null && frame != active.base_ci; frame = frame.previous)
                                if (frame.isLua()) targets.add(frame);
                        }
                    }
                }
                return LuaValue.NONE;
            }
        };
        hook.bindGlobals(state);
        thread.hook = hook;
        thread.basehookcount = thread.hookcount = POLL;
        thread.hookmask = LuaThread.LUA_MASKLINE | LuaThread.LUA_MASKCOUNT | LuaThread.LUA_MASKCALL;
    }

    private void abort(boolean limit) {
        stop();
        throw new Stopped(limit);
    }

    private void visit(LuaThread thread, String path, int line) {
        CallInfo top = thread.ci.previous; // skip the hook's own native frame
        List<Frame> frames = new ArrayList<>();
        boolean framesTruncated = false;
        var visible = new IdentityHashMap<CallInfo, Long>();
        for (CallInfo ci = top; ci != null && ci != thread.base_ci; ci = ci.previous) {
            String file = path(thread, ci);
            if (file == null) continue;
            if (frames.size() == 16) { framesTruncated = true; break; }
            Long invocation = invocations.get(ci);
            if (invocation == null) invocation = ++serial;
            visible.put(ci, invocation);
            int at = ci == top ? line : LuaDebug.getFuncLinePub(CallInfo.ciFunc(thread, ci).p, CallInfo.currentpc(ci));
            var locals = new ArrayList<Local>();
            var declarations = new ArrayList<Integer>();
            boolean truncated = false;
            // Same active-local ordering as LuaDebug.findLocal, retaining the declaration index.
            var vars = CallInfo.ciFunc(thread, ci).p.locvars;
            int pc = Math.max(0, CallInfo.currentpc(ci)), position = ci.func;
            for (int i = 0; vars != null && i < vars.length; i++) {
                var item = vars[i];
                if (item == null || item.startpc > pc) break;
                if (pc >= item.endpc) continue;
                position++;
                if (item.varname == null) continue;
                String rawName = item.varname.toJavaString();
                if (!rawName.startsWith("(")) {
                    if (locals.size() == 16) { truncated = true; break; }
                    declarations.add(i);
                    var value = thread.stack[position];
                    String name = clip(rawName);
                    locals.add(value != null && value.getClass() == LuaTable.class
                            ? new TablePreview().table(name, (LuaTable) value, null)
                            : new Local(name, preview(value), type(value)));
                }
            }
            frames.add(new Frame(file, at, Collections.unmodifiableList(locals), invocation,
                    Collections.unmodifiableList(declarations), truncated));
        }
        invocations.clear();
        invocations.putAll(visible);
        var snapshot = new Snapshot(path, line, Collections.unmodifiableList(frames), framesTruncated);
        synchronized (this) {
            if (stopped) throw new Stopped(false);
            waiting = true;
            motion = Motion.CONTINUE;
        }
        // A command may arrive while the controller is delivering the snapshot.
        // Never invoke controller code under the monitor or lose that wakeup.
        try {
            onPause.accept(snapshot);
            synchronized (this) {
                while (waiting && !stopped) wait();
                if (stopped) throw new Stopped(false);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            abort(false);
        } finally {
            synchronized (this) { waiting = false; }
        }
    }

    private static String path(LuaThread thread, CallInfo ci) {
        if (ci == null || !ci.isLua()) return null;
        LuaClosure fn = CallInfo.ciFunc(thread, ci);
        if (fn == null || fn.p.source == null || fn.p.source.rawlen() > 1024) return null;
        String name = fn.p.source.toJavaString();
        return name.startsWith("@") && name.length() > 1 ? name.substring(1) : null;
    }

    private static String clip(String text) {
        if (text.length() <= 96) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(95)) ? 95 : 96) + "…";
    }

    // Read only plain Lua tables. No __index, __pairs, __tostring, host object
    // methods or live references cross the VM thread boundary.
    private static String type(LuaValue value) {
        return value == null ? "nil" : value instanceof LuaInteger ? "integer" :
                value instanceof LuaFloat ? "float" : value.typeName();
    }

    private static final class TablePreview {
        // Shared by one local's entire preview, including sparse and nested tables.
        private int slots = 128, fields = 8;

        private Local table(String name, LuaTable source, LuaTable parent) {
            var text = new StringBuilder("{");
            var children = new ArrayList<Local>();
            int length = source.array_tags == null ? 0 : source.array_tags.length;
            for (int i = 0; i < length; i++) {
                if (slots-- <= 0) return more(name, text, children);
                if (source.array_tags[i] == 0) continue;
                LuaValue value = source.fastGeti(i + 1);
                if (value == null || value instanceof LuaNil) continue;
                if (!append(text, children, source, parent, "[" + (i + 1) + "]", value)) return more(name, text, children);
            }
            for (var node : source.node) {
                if (slots-- <= 0) return more(name, text, children);
                if (node == null || node.key == null || node.keyisdead()) continue;
                LuaValue value = node.nodeGetVal();
                if (value == null || value instanceof LuaNil) continue;
                if (!append(text, children, source, parent, "[" + preview(node.key) + "]", value)) return more(name, text, children);
            }
            return new Local(name, text.append('}').toString(), "table", Collections.unmodifiableList(children));
        }

        private boolean append(StringBuilder text, List<Local> children, LuaTable source, LuaTable parent, String key, LuaValue value) {
            if (fields-- <= 0) return false;
            Local child;
            if (value == source || value == parent) child = new Local(key, "<cycle>", "table");
            else if (parent == null && value.getClass() == LuaTable.class) child = table(key, (LuaTable) value, source);
            else child = new Local(key, preview(value), type(value));
            if (text.length() + key.length() + child.value().length() > 216) return false;
            children.add(child);
            if (text.length() > 1) text.append(", ");
            text.append(key).append(" = ").append(child.value());
            return true;
        }

        private static Local more(String name, StringBuilder text, List<Local> children) {
            children.add(new Local("…", "", "truncated"));
            return new Local(name, text.append(text.length() > 1 ? ", …}" : "…}").toString(),
                    "table", Collections.unmodifiableList(children));
        }
    }

    private static String preview(LuaValue value) {
        if (value == null || value instanceof LuaNil) return "nil";
        if (value instanceof LuaBoolean || value instanceof LuaInteger || value instanceof LuaFloat)
            return value.toJavaString();
        if (value instanceof LuaString s) {
            if (s.rawlen() > 192) return "<string " + s.rawlen() + " B>";
            return "\"" + clip(s.toJavaString()).replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
        }
        if (value instanceof LuaTable) return "<table>";
        if (value instanceof LuaFunction) return "<function>";
        if (value instanceof LuaThread) return "<thread>";
        return "<userdata>";
    }

    public boolean resume() { return advance(Motion.CONTINUE); }
    public boolean step() { return advance(Motion.INTO); }
    public synchronized boolean advance(Motion command) {
        if (!waiting || stopped) return false;
        motion = Objects.requireNonNull(command);
        waiting = false;
        notifyAll();
        return true;
    }
    public boolean stopped() { return stopped; }
    public synchronized void stop() {
        stopped = true;
        notifyAll();
    }
    @Override public void close() { stop(); }
}
