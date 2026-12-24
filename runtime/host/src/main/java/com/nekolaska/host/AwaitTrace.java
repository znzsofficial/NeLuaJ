package com.nekolaska.host;

import org.luajvm.core.*;
import java.util.regex.Pattern;

/** Read positions under the state lock before unwinding or resuming the VM.
 * Never retain a frame, stack or cause in a detached diagnostic. */
final class AwaitTrace {
    private AwaitTrace() {}
    private static final int MAX_FRAMES = 8, MAX_SCANNED = 32, MAX_MESSAGE = 2048;
    private static final Pattern LOCATED = Pattern.compile("^@?(?=[^:]{1,240}:)(?:[a-zA-Z_][a-zA-Z_0-9]*/)*[a-zA-Z_][a-zA-Z_0-9]*\\.lua:[1-9][0-9]{0,5}:");

    static String capture(LuaThread worker) {
        return capture(worker, false);
    }

    /** Keep only one source position per outstanding continuation, not a history of all awaits. */
    static String site(LuaThread worker) {
        return capture(worker, true);
    }

    private static String capture(LuaThread worker, boolean firstOnly) {
        StringBuilder trace = new StringBuilder();
        int scanned = 0, count = 0;
        boolean crossedAwait = false;
        for (CallInfo frame = worker.ci; frame != null && frame != worker.base_ci; frame = frame.previous) {
            if (++scanned > MAX_SCANNED || count == MAX_FRAMES) {
                if (count > 0) trace.append("\n  ...");
                break;
            }
            if (frame.func < 0 || frame.func >= worker.stack.length) continue;
            if (!frame.isLua()) {
                if (worker instanceof OwnerEvent && worker.stack[frame.func] instanceof LuaAsync.Await)
                    crossedAwait = true;
                continue;
            }
            if (!(worker.stack[frame.func] instanceof LuaClosure closure)) continue;
            Prototype proto = closure.p;
            int pc = CallInfo.currentpc(frame);
            if (proto == null || proto.source == null || pc < 0 || pc >= proto.sizecode) continue;
            int line = LuaDebug.getFuncLinePub(proto, pc);
            if (line <= 0) continue;
            String path = proto.source.toJavaString();
            if (!path.startsWith("@") || path.length() > 241) continue;
            if (count++ > 0) trace.append(crossedAwait ? "\n  awaited at " : "\n  at ");
            crossedAwait = false;
            trace.append(path, 1, path.length()).append(':').append(line);
            if (firstOnly) break;
        }
        return trace.toString();
    }

    /** Preserve a worker's source-bearing cause without retaining the exception or changing
     * the error object seen by catch. Never treat a path found mid-message as a location. */
    static String origin(Throwable failure) {
        if (failure.getMessage() != null && LOCATED.matcher(failure.getMessage()).lookingAt()) return "";
        Throwable cause = failure.getCause();
        for (int i = 0; i < 7 && cause != null && cause != failure; i++, cause = cause.getCause()) {
            String text = cause.getMessage();
            if (text != null && LOCATED.matcher(text).lookingAt()) return limit(text, MAX_MESSAGE / 2);
        }
        return "";
    }

    static String appendSite(String message, String label, String site) {
        if (message == null) message = "Lua error";
        if (site.isEmpty()) return limit(message, MAX_MESSAGE);
        String suffix = "\n  " + label + " " + site;
        return limit(message, MAX_MESSAGE - suffix.length()) + suffix;
    }

    static String describe(String message, String trace) {
        if (trace.isEmpty()) return limit(message, MAX_MESSAGE);
        int split = trace.indexOf('\n');
        if (split < 0) split = trace.length();
        String site = trace.substring(0, split);
        String prefix = "", suffix = trace.substring(split);
        if (!LOCATED.matcher(message).lookingAt()) prefix = site + ": ";
        else if (!message.startsWith(site + ":") && !message.startsWith("@" + site + ":"))
            suffix = "\n  awaited at " + trace;
        // Reserve space for the original location and complete caller lines.
        if (suffix.length() > MAX_MESSAGE / 2) {
            int end = suffix.lastIndexOf('\n', MAX_MESSAGE / 2);
            suffix = suffix.substring(0, Math.max(0, end)) + "\n  ...";
        }
        return prefix + limit(message, MAX_MESSAGE - prefix.length() - suffix.length()) + suffix;
    }

    private static String limit(String text, int units) {
        if (text.length() <= units) return text;
        int end = units - 3;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "...";
    }
}
