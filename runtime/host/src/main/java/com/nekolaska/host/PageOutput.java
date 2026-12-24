package com.nekolaska.host;

import org.luajvm.core.CallInfo;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaClosure;
import org.luajvm.core.LuaDebug;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaString;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** One optional sink per IDE launch, shared by pages. Never writes to system logs. */
public final class PageOutput implements AutoCloseable {
    static final int EVENTS = 64, TOTAL_UNITS = 24 * 1024, LINE_UNITS = 2048;
    private static final String STOP = "\n[输出已达上限，后续日志已省略]";
    private static final Pattern MODULE = Pattern.compile("@[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.lua");
    private Consumer<Event> sink;
    private Consumer<Throwable> errors;
    private int events = EVENTS, remaining = TOTAL_UNITS, errorsLeft = 8;

    /** No module and line zero indicate an unavailable location. Text is never parsed for navigation. */
    public record Event(String text, String module, int line, boolean truncated, boolean buildReport) {}

    public PageOutput(Consumer<String> sink) {
        Objects.requireNonNull(sink);
        this.sink = event -> sink.accept(event.text());
    }

    private PageOutput(Consumer<Event> sink, Consumer<Throwable> errors) {
        this.sink = Objects.requireNonNull(sink);
        this.errors = errors;
    }

    public static PageOutput structured(Consumer<Event> sink) { return new PageOutput(sink, null); }

    public static PageOutput structured(Consumer<Event> sink, Consumer<Throwable> onError) {
        return new PageOutput(sink, Objects.requireNonNull(onError));
    }

    /** Never queue a Throwable or retain it past the synchronous callback. */
    public synchronized void report(Throwable problem) {
        if (errors == null || errorsLeft == 0) return;
        errorsLeft--;
        try { errors.accept(problem); }
        catch (RuntimeException disconnected) { errors = null; }
        if (errorsLeft == 0) errors = null;
    }

    private synchronized boolean active() { return sink != null; }
    public void buildReport(String text) {
        send(new StringBuilder().append(text, 0, Math.min(text.length(), LINE_UNITS + 1)), null, null);
    }
    @Override public synchronized void close() { sink = null; errors = null; }

    private synchronized void send(StringBuilder line, Globals state, LuaFunction printer) {
        if (sink == null) return;
        int limit = Math.min(LINE_UNITS, remaining);
        boolean last = events == 1 || remaining - Math.min(line.length(), limit) < STOP.length();
        if (last) limit -= STOP.length();
        boolean clipped = line.length() > limit;
        if (clipped) {
            int end = Math.max(0, limit - 1);
            if (end > 0 && Character.isHighSurrogate(line.charAt(end - 1))) end--;
            line.setLength(end);
            if (limit > 0) line.append('…');
        }
        if (last) line.append(STOP);
        remaining -= line.length();
        events--;
        Consumer<Event> recipient = sink;
        if (last) sink = null;
        try { recipient.accept(event(line.toString(), state, printer, last || clipped)); }
        catch (RuntimeException disconnected) { sink = null; }
    }

    private static Event event(String text, Globals state, LuaFunction printer, boolean truncated) {
        if (state == null) return new Event(text, null, 0, truncated, true);
        // Only the immediate Lua caller of this print is trustworthy. Never attribute
        // a Java callback to a more distant Lua frame, or use the shortened chunk id.
        var thread = state.running;
        CallInfo frame = thread == null ? null : thread.ci;
        if (frame != null && frame.func >= 0 && frame.func < thread.stack.length
                && thread.stack[frame.func] == printer && frame.previous != null && frame.previous.isLua()) {
            var caller = frame.previous;
            LuaClosure closure = CallInfo.ciFunc(thread, caller);
            if (closure != null && closure.p != null && closure.p.source != null && closure.p.source.rawlen() <= 241) {
                String source = closure.p.source.toJavaString();
                int pc = CallInfo.currentpc(caller);
                if (MODULE.matcher(source).matches() && pc >= 0 && closure.p.lineinfo != null && pc < closure.p.lineinfo.length) {
                    int line = LuaDebug.getFuncLinePub(closure.p, pc);
                    if (line > 0) return new Event(text, source.substring(1), line, truncated, false);
                }
            }
        }
        return new Event(text, null, 0, truncated, false);
    }

    public static void install(Globals globals, PageOutput output) {
        globals.set("print", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaValue stringify = globals.get("tostring");
                StringBuilder line = output != null && output.active() ? new StringBuilder() : null;
                for (int i = 1; i <= args.narg(); i++) {
                    // __tostring may have effects even when output is disabled or exhausted.
                    LuaString value = LuaCall.callOnStack1to1(stringify, args.arg(i)).strValue();
                    if (line == null || line.length() > LINE_UNITS) continue;
                    if (i > 1) line.append('\t');
                    // Do not decode a whole multi-megabyte string for a short console line.
                    int bytes = Math.min(value.rawlen(), 4 * (LINE_UNITS + 1 - line.length()));
                    line.append(new String(value.contents, 0, bytes, StandardCharsets.UTF_8));
                }
                if (line != null) output.send(line, globals, this);
                return LuaValue.NONE;
            }
        });
    }
}
