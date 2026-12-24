package com.nekolaska.embedded;

import com.nekolaska.host.PageOutput;
import com.nekolaska.host.VmDebugger;
import com.nekolaska.language.RunDiagnostic;
import org.luajvm.core.*;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.lib.BaseLib;
import org.luajvm.vm.LuaPlatform;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * One text-only snapshot in the IDE's isolated debugger process. No page, class loader,
 * project files or callbacks into the app are installed in its environment. The VM heap
 * accounting limit is process-global and does not cover all Java allocations.
 */
public final class ScriptDebugSession implements AutoCloseable {
    public static final class Snapshot {
        public final boolean framesTruncated;
        public final String path;
        public final int line;
        public final List<Frame> frames;
        private Snapshot(VmDebugger.Snapshot value) {
            framesTruncated = value.framesTruncated();
            path = value.path();
            line = value.line();
            List<Frame> copy = new ArrayList<>();
            for (var frame : value.frames()) copy.add(new Frame(frame));
            frames = Collections.unmodifiableList(copy);
        }
    }

    public static final class Frame {
        public final long invocation;
        public final List<Integer> declarations;
        public final boolean localsTruncated;
        public final String path;
        public final int line;
        public final List<Local> locals;
        private Frame(VmDebugger.Frame value) {
            invocation = value.invocation();
            declarations = value.declarations();
            localsTruncated = value.localsTruncated();
            path = value.path();
            line = value.line();
            List<Local> copy = new ArrayList<>();
            for (var local : value.locals()) copy.add(new Local(local));
            locals = Collections.unmodifiableList(copy);
        }
    }

    public static final class Local {
        public final String name, value, type;
        public final List<Local> children;
        private Local(VmDebugger.Local item) {
            name = item.name();
            type = item.type();
            value = item.value();
            List<Local> fields = new ArrayList<>();
            for (var field : item.children()) fields.add(new Local(field));
            children = Collections.unmodifiableList(fields);
        }
    }

    private static final AtomicBoolean ACTIVE = new AtomicBoolean();
    private static final int MAX_TEXT = 128 * 1024;
    private static final long ACTIVE_NS = 5_000_000_000L;
    private final String path;
    private final Map<String, String> sources;
    private final boolean project;
    private final VmDebugger debugger;
    private final Thread worker = new Thread(this::runAndRelease, "NeLua-script-debug");
    private Runnable afterRelease;
    private boolean released;
    private Consumer<Snapshot> paused;
    private Consumer<String> ended;
    private boolean started, waiting, closed, expired;
    private long deadline, pausedAt;
    private volatile String errorPath;
    private int errorLine;

    /** Set before the completion callback. Never infer a jump from printed script text. */
    public String errorPath() { return errorPath; }
    public int errorLine() { return errorLine; }

    private void locate(String file, int line) {
        if (line <= 0 || !sources.containsKey(file)) return;
        errorLine = line;
        errorPath = file;
    }

    private void locate(LuaError error) {
        if (error.level <= 0) return;
        error.ensureSnapshot();
        if (error.savedStack == null) return;
        for (int i = 0; i < Math.min(32, error.savedStack.size()); i++) {
            var frame = error.savedStack.get(i);
            if (!(frame.func instanceof LuaClosure fn) || fn.p == null || fn.p.source == null ||
                    frame.pc < 0 || frame.pc >= fn.p.sizecode) continue;
            String name = fn.p.source.toJavaString();
            if (!name.startsWith("@")) continue;
            locate(name.substring(1), LuaDebug.getFuncLinePub(fn.p, frame.pc));
            if (errorPath != null) return;
        }
    }

    public ScriptDebugSession(String path, String text, int breakpoint,
                              Consumer<Snapshot> paused, Consumer<String> ended) {
        this(path, Collections.singletonMap(path, text), breakpoint == 0 ? Collections.emptyMap() :
                Collections.singletonMap(path, Collections.singleton(breakpoint)), false, paused, ended);
    }

    public ScriptDebugSession(String entry, Map<String, String> sources, Map<String, Set<Integer>> points,
                              boolean project, Consumer<Snapshot> paused, Consumer<String> ended) {
        if (sources.size() > 64 || !sources.containsKey(entry) || (!project && sources.size() != 1))
            throw new IllegalArgumentException("调试文件清单无效");
        int remaining = MAX_TEXT;
        var files = new LinkedHashMap<String,String>();
        for (var file : sources.entrySet()) {
            validatePath(file.getKey());
            String code = file.getValue();
            if ((remaining -= code.length()) < 0 || code.indexOf(0) >= 0 || code.startsWith("\u001b"))
                throw new IllegalArgumentException("调试仅支持源码，快照合计最多 128 Ki 个 UTF-16 单元");
            files.put(file.getKey(), code);
        }
        if (files.get(entry).isEmpty()) throw new IllegalArgumentException("调试入口为空");
        points.forEach((file, lines) -> {
            if (!files.containsKey(file) || lines.stream().anyMatch(line -> line > MAX_TEXT + 1))
                throw new IllegalArgumentException("无效断点位置");
        });
        this.path = entry;
        this.sources = Collections.unmodifiableMap(files);
        this.project = project;
        this.paused = Objects.requireNonNull(paused);
        this.ended = Objects.requireNonNull(ended);
        debugger = new VmDebugger(points, this::pause);
    }

    private static void validatePath(String path) {
        if (path.length() > 240 || !path.endsWith(".lua") || path.indexOf('\\') >= 0)
            throw new IllegalArgumentException("请选择工程内的 Lua 文件");
        for (String part : path.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf(':') >= 0)
                throw new IllegalArgumentException("脚本路径无效");
        for (int i = 0; i < path.length(); i++)
            if (Character.isISOControl(path.charAt(i))) throw new IllegalArgumentException("脚本路径无效");
    }

    public synchronized void start() {
        if (closed || started) throw new IllegalStateException("调试会话只能启动一次");
        started = true;
        worker.start();
    }

    private void pause(VmDebugger.Snapshot snapshot) {
        Consumer<Snapshot> listener;
        synchronized (this) {
            if (closed || expired) return;
            pausedAt = System.nanoTime();
            waiting = true;
            listener = paused;
        }
        listener.accept(new Snapshot(snapshot));
    }

    public boolean resume() { return advance(VmDebugger.Motion.CONTINUE); }
    public boolean step() { return advance(VmDebugger.Motion.INTO); }
    public boolean stepOver() { return advance(VmDebugger.Motion.OVER); }
    public boolean stepOut() { return advance(VmDebugger.Motion.OUT); }
    private synchronized boolean advance(VmDebugger.Motion motion) {
        if (!waiting || closed || expired || !debugger.advance(motion)) return false;
        deadline += System.nanoTime() - pausedAt;
        waiting = false;
        return true;
    }

    @Override public synchronized void close() {
        closed = true;
        paused = null;
        ended = null;
        debugger.stop();
        worker.interrupt();
    }

    /** Notify only after the VM has relinquished the global heap budget. Never join on main. */
    public void stopWhenReleased(Runnable done) {
        synchronized (this) {
            close();
            if (started && !released) {
                afterRelease = done;
                return;
            }
        }
        done.run();
    }

    private void runAndRelease() {
        try { run(); }
        finally {
            Runnable done;
            synchronized (this) {
                released = true;
                done = afterRelease;
                afterRelease = null;
            }
            if (done != null) done.run();
        }
    }

    private synchronized void poll() {
        if (closed || expired || waiting || System.nanoTime() - deadline < 0) return;
        expired = true;
        debugger.stop();
        worker.interrupt();
    }

    private void run() {
        synchronized (this) {
            if (closed) return;
            deadline = System.nanoTime() + ACTIVE_NS;
        }
        String result;
        if (!ACTIVE.compareAndSet(false, true)) result = "上一次调试尚未结束，请稍后重试";
        else {
            Timer timer = new Timer("NeLua-debug-limit", true);
            try {
                timer.schedule(new TimerTask() {
                    @Override public void run() { poll(); }
                }, 100, 100);
                result = execute();
            } catch (StackOverflowError overflow) {
                result = "脚本嵌套过深";
            } catch (OutOfMemoryError exhausted) {
                result = "调试内存不足";
            } catch (RuntimeException failure) {
                if (failure instanceof DebugProgram.CompilationFailure problem) locate(problem.path, problem.line);
                result = "调试失败：" + clip(String.valueOf(failure.getMessage()), 1024);
            } finally {
                timer.cancel();
                debugger.close();
                ACTIVE.set(false);
            }
        }
        Consumer<String> listener;
        synchronized (this) {
            if (closed) return;
            if (expired) result = "调试已超时（执行时间上限 5 秒）";
            closed = true;
            listener = ended;
            paused = null;
            ended = null;
        }
        listener.accept(result);
    }

    private String execute() {
        var program = project ? DebugProgram.compile(path, sources) : null;
        StringBuilder log = new StringBuilder();
        Globals g = LuaPlatform.bareGlobals();
        long prior = LuaGC.memoryLimit(g);
        String status;
        try (PageOutput output = new PageOutput(line -> {
            if (log.length() < 3000) log.append(line).append('\n');
        })) {
            LuaGC.setMemoryLimit(g, Math.min(prior, 8 * 1024 * 1024L));
            status = g.withExecutionLock(() -> {
                ApplicationLibraries.install(g);
                // No pattern matching, dynamic formats, string methods, table.move or unpack.
                g.setTypeMetatable(LuaValue.TSTRING, null);
                for (String name : new String[]{"string", "table", "utf8"}) g.set(name, LuaValue.NIL);
                BaseLib.installError(g);
                PageOutput.install(g, output);
                LuaFunction chunk = program != null ? program.install(g) : compileScript(g);
                debugger.install(g);
                return returned(g.invoke(chunk, LuaValue.NONE));
            });
        } catch (VmDebugger.Stopped stop) {
            status = stop.getMessage();
        } catch (LuaError error) {
            locate(error);
            error.locateUncaught();
            status = "脚本错误：" + error.getMessage();
        } finally {
            LuaGC.setMemoryLimit(g, prior);
            g.close();
        }
        return clip(log.toString(), 3000) + clip(status, 1096);
    }

    private LuaFunction compileScript(Globals g) {
        try {
            return g.loadBytes(sources.get(path).getBytes(StandardCharsets.UTF_8), "@" + path, "t", g).checkfunction(1);
        } catch (LuaError syntax) {
            // Before execution there is no stack. Accept only the compiler's own
            // leading location for the exact input file, never a substring match.
            var diagnostic = RunDiagnostic.from(syntax.getMessage());
            if (path.equals(diagnostic.module())) locate(path, diagnostic.line());
            throw syntax;
        }
    }

    private static String returned(Varargs result) {
        if (result.narg() == 0) return "执行完成";
        StringBuilder line = new StringBuilder("返回值：");
        for (int i = 1; i <= Math.min(8, result.narg()); i++) {
            if (i > 1) line.append(", ");
            LuaValue value = result.arg(i);
            if (value instanceof LuaString s && s.rawlen() > 512) line.append("<string ").append(s.rawlen()).append(" B>");
            else if (value instanceof LuaTable || value instanceof LuaFunction) line.append('<').append(value.typeName()).append('>');
            else line.append(value.toJavaString());
        }
        if (result.narg() > 8) line.append("…");
        return line.toString();
    }

    private static String clip(String text, int max) {
        if (text.length() <= max) return text;
        int end = max - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }
}
