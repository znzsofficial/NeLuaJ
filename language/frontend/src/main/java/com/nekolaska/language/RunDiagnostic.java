package com.nekolaska.language;

import java.io.IOException;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Portable error reply. Only strings cross IPC, never a throwable, an absolute
 * path as a navigation target, or a caller-supplied file revision. */
public final class RunDiagnostic {
    private static final String MESSAGE = "error", FORMAT = "nelua.diagnostic";
    private static final String MODULE = "nelua.module", LINE = "nelua.line", COLUMN = "nelua.column";
    private static final String VERSION = "1";
    private static final Pattern PREFIX = Pattern.compile("^@?([^:\\r\\n]{1,240}):([1-9][0-9]{0,5}):(?:([1-9][0-9]{0,5}):)?");
    private final String message, module;
    private final int line, column;
    private static final String FRAMES = "nelua.javaFrames";
    private final String frames;

    private RunDiagnostic(String message, String module, int line) {
        this(message, module, line, 0);
    }

    private RunDiagnostic(String message, String module, int line, int column) {
        this(message, module, line, column, "");
    }

    private RunDiagnostic(String message, String module, int line, int column, String frames) {
        this.frames = frames;
        this.message = message;
        this.module = module;
        this.line = line;
        this.column = column;
    }

    public String message() { return message; }
    public String module() { return module; }
    public int line() { return line; }
    /** One-based UTF-16 column, or zero when only a line was supplied. */
    public int column() { return column; }

    private static String bounded(String message) {
        if (message == null || message.isEmpty()) return "NeLua error";
        if (message.length() <= 2048) return message;
        return message.substring(0, Character.isHighSurrogate(message.charAt(2047)) ? 2047 : 2048);
    }

    public static RunDiagnostic at(String message, String module, int line) {
        return at(message, module, line, 0);
    }

    private static RunDiagnostic at(String message, String module, int line, int column) {
        String text = bounded(message);
        boolean java = module != null && RunSnapshot.javaSource(module);
        if (line < 1 || line > LuaLexer.MAX_BYTES + 1 || column < 0 || column > RunSnapshot.JAVA_FILE_BYTES + 1 ||
                (!java && (column != 0 || ApplicationModules.name(module) == null)))
            return new RunDiagnostic(text, null, 0);
        return new RunDiagnostic(text, module, line, column);
    }

    /** Only a leading source position is meaningful in a legacy VM message. */
    public static RunDiagnostic from(String message) {
        String text = bounded(message);
        var match = PREFIX.matcher(text);
        if (!match.find()) return new RunDiagnostic(text, null, 0);
        int column = match.group(3) != null && RunSnapshot.javaSource(match.group(1))
                ? Integer.parseInt(match.group(3)) : 0;
        return at(text, match.group(1), Integer.parseInt(match.group(2)), column);
    }

    private static final class Failure extends IOException {
        final RunDiagnostic diagnostic;
        Failure(String module, int line, int column, String detail, Throwable cause) {
            super(module + ":" + line + (column == 0 ? "" : ":" + column) + ": " + detail, cause);
            diagnostic = at(getMessage(), module, line, column);
        }
    }

    public static IOException failure(String module, int line, String detail) {
        return failure(module, line, detail, null);
    }

    public static IOException failure(String module, int line, String detail, Throwable cause) {
        return new Failure(module, line, 0, detail, cause);
    }

    public static IOException failure(String module, int line, int column, String detail) {
        return new Failure(module, line, column, detail, null);
    }

    public static RunDiagnostic from(Throwable problem) {
        Throwable cause = problem;
        RunDiagnostic located = null;
        for (int i = 0; i < 8 && cause != null; i++, cause = cause.getCause()) {
            if (cause instanceof Failure failure) return failure.diagnostic;
            // Keep structured errors authoritative even under a located outer wrapper.
            // For plain VM errors only inspect the start of each cause, never scan its text.
            if (located == null && cause.getMessage() != null) {
                var candidate = from(cause.getMessage());
                if (candidate.module != null) located = candidate;
            }
        }
        String text = problem.getMessage();
        if (located == null) located = from(text == null ? problem.getClass().getSimpleName() : text);
        var sites = new java.util.LinkedHashSet<String>();
        cause = problem;
        for (int i = 0; i < 8 && cause != null && sites.size() < 8; i++, cause = cause.getCause()) {
            var stack = cause.getStackTrace();
            for (int j = 0; j < Math.min(stack.length, 32) && sites.size() < 8; j++) {
                var frame = stack[j];
                String name = frame.getClassName();
                int nested = name.indexOf('$');
                if (nested >= 0) name = name.substring(0, nested);
                if (frame.getLineNumber() <= 0 || frame.getLineNumber() > RunSnapshot.JAVA_FILE_BYTES + 1 ||
                        !(name.substring(name.lastIndexOf('.') + 1) + ".java").equals(frame.getFileName())) continue;
                String path = "java/" + name.replace('.', '/') + ".java";
                if (RunSnapshot.javaSource(path)) sites.add(path + ":" + frame.getLineNumber());
            }
        }
        return new RunDiagnostic(located.message, located.module, located.line, located.column, String.join("\n", sites));
    }

    /** Resolve against the exact launch inventory, never against the current filesystem. */
    public RunDiagnostic forSources(java.util.Map<String, Integer> lines) {
        if (!frames.isEmpty()) for (String site : frames.split("\n", 9)) {
            int colon = site.lastIndexOf(':');
            if (colon < 1) continue;
            String path = site.substring(0, colon), number = site.substring(colon + 1);
            if (!RunSnapshot.javaSource(path) || !number.matches("[1-9][0-9]{0,5}")) continue;
            int row = Integer.parseInt(number);
            if (row <= lines.getOrDefault(path, 0) && row <= RunSnapshot.JAVA_FILE_BYTES + 1)
                return at(message, path, row);
        }
        return this;
    }

    public void write(BiConsumer<String, String> put) {
        put.accept(MESSAGE, message);
        put.accept(FORMAT, VERSION);
        if (!frames.isEmpty()) put.accept(FRAMES, frames);
        if (module != null) {
            put.accept(MODULE, module);
            put.accept(LINE, Integer.toString(line));
            if (column > 0) put.accept(COLUMN, Integer.toString(column));
        }
    }

    /** The reader returns null only for an absent key. Never infer a position
     * from human-readable text when a structured reply is incomplete or newer. */
    public static RunDiagnostic read(Function<String, String> get) {
        String message = bounded(get.apply(MESSAGE));
        String version = get.apply(FORMAT), module = get.apply(MODULE), line = get.apply(LINE);
        String column = get.apply(COLUMN);
        String frames = get.apply(FRAMES);
        if (version == null && module == null && line == null && column == null && frames == null) return from(message);
        if (frames == null || frames.length() > 2048 || frames.chars().filter(c -> c == '\n').count() >= 8) frames = "";
        if (VERSION.equals(version) && module == null && line == null && column == null)
            return new RunDiagnostic(message, null, 0, 0, frames);
        if (VERSION.equals(version) && line != null && line.matches("[1-9][0-9]{0,5}") &&
                (column == null || column.matches("[1-9][0-9]{0,5}"))) {
            var result = at(message, module, Integer.parseInt(line), column == null ? 0 : Integer.parseInt(column));
            if (result.module != null && !RunSnapshot.javaSource(result.module))
                return new RunDiagnostic(message, module, result.line, 0, frames);
            return result;
        }
        return new RunDiagnostic(message, null, 0);
    }
}
