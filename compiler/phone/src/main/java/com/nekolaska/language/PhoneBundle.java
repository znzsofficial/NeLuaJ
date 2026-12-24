package com.nekolaska.language;

import com.nekolaska.compiler.CompilerInput;
import com.nekolaska.compiler.FunctionPartition;
import com.nekolaska.compiler.ShadowPlanner;
import com.nekolaska.compiler.PhoneDirect;
import org.luajvm.core.LuaClosure;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaChunk;
import org.luajvm.vm.LuaPlatform;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Compile a validated IDE snapshot on the phone. No libraries, module execution or filesystem search. */
public final class PhoneBundle {
    private PhoneBundle() {}

    private static final BooleanSupplier NEVER_CANCELLED = () -> false;
    private static final int CLASS_SOURCE_BYTES = 512 * 1024;
    private static final int CLASS_MODULES = 16;
    public static final String FUNCTION_DEX = "函数 DEX × ";

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException("Compilation cancelled");
    }

    private interface Compiler {
        byte[] emit(String path, byte[] bytes, ApplicationGraph graph) throws IOException;
        default byte[] emitBound(String path, CompilerInput.Locals input) throws IOException {
            return PhoneDirect.emit(path, input);
        }
    }

    /** The host stages the class bytes separately and returns only their short ABI name. */
    public interface ClassEmitter {
        String emit(String path, CompilerInput.Locals input) throws IOException;

        /** Called once before emission. Only whole Class providers, never VM companions.
         * Retain summaries only; the backing IR is released as each module is emitted. */
        default void link(Map<String, CompilerInput.Locals> byPath) {}
    }

    /** Compatibility entry for snapshots whose syntax was already lowered in the IDE. */
    public static Map<String, byte[]> compile(Map<String, byte[]> snapshot) throws IOException {
        var globals = LuaPlatform.bareGlobals();
        try {
            return pack(snapshot, NEVER_CANCELLED, Collections.emptySet(), null, (path, bytes, modules) -> {
                LuaClosure fn = (LuaClosure) globals.loadBytes(bytes, "@" + path, "t", globals).arg1();
                return LuaChunk.dump(fn.p, false);
            }, null);
        } finally { globals.close(); }
    }

    /** Original APPLICATION source only. A direct compilation failure never retries as text. */
    public static Map<String, byte[]> compileDirect(Map<String, byte[]> snapshot) throws IOException {
        return compileDirect(snapshot, NEVER_CANCELLED);
    }

    public static Map<String, byte[]> compileDirect(Map<String, byte[]> snapshot,
                                                     BooleanSupplier cancelled) throws IOException {
        return compileVm(snapshot, cancelled).assets();
    }

    /** Counts and phase costs concern cacheable whole VM modules. In automatic mode
     * planning includes binding, so only totalNanos includes automatic binding time. */
    public record VmBuild(Map<String, byte[]> assets, int reused, int compiled,
                          long lookupNanos, long bindNanos, long emitNanos, long totalNanos,
                          int partialModules, int extractedFunctions) {
        public VmBuild(Map<String, byte[]> assets, int reused, int compiled,
                       long lookupNanos, long bindNanos, long emitNanos, long totalNanos) {
            this(assets, reused, compiled, lookupNanos, bindNanos, emitNanos, totalNanos, 0, 0);
        }
    }

    /** Only whole-VM APPLICATION builds. Never reuse companion-rewritten or legacy chunks. */
    public static VmBuild compileVm(Map<String, byte[]> snapshot, BooleanSupplier cancelled) throws IOException {
        return compileVm(snapshot, cancelled, VmChunkCache.process());
    }

    static VmBuild compileVm(Map<String, byte[]> snapshot, BooleanSupplier cancelled,
                             VmChunkCache cache) throws IOException {
        return cached(snapshot, cancelled, cache, Collections.emptySet(), null, null);
    }

    private static VmBuild cached(Map<String, byte[]> snapshot, BooleanSupplier cancelled,
                                  VmChunkCache cache, Set<String> selected, ClassEmitter target,
                                  Auto auto) throws IOException {
        long start = System.nanoTime();
        var batch = new VmBatch(cache, cancelled);
        var assets = pack(snapshot, cancelled, selected, target, batch, auto);
        // A failed build never publishes partial entries. Defer insertion so a cold
        // prefix cannot evict the warm suffix of a project larger than the LRU.
        checkCancelled(cancelled);
        for (var item : batch.pending) cache.put(item.key(), item.chunk(), item.imports());
        return new VmBuild(assets, batch.reused, batch.pending.size(), batch.lookup, batch.bind,
                batch.emit, System.nanoTime() - start, auto == null ? 0 : auto.companions.size(),
                auto == null ? 0 : auto.extractedFunctions);
    }

    private record Pending(VmChunkCache.Key key, byte[] chunk, Set<String> imports) {}

    private static final class VmBatch implements Compiler {
        final VmChunkCache cache;
        final BooleanSupplier cancelled;
        final List<Pending> pending = new ArrayList<>();
        int reused;
        long lookup, bind, emit;

        VmBatch(VmChunkCache cache, BooleanSupplier cancelled) {
            this.cache = cache;
            this.cancelled = cancelled;
        }

        @Override public byte[] emit(String path, byte[] bytes, ApplicationGraph graph) throws IOException {
            long start = System.nanoTime();
            // Hash and compile the same bytes even if a caller reuses its source buffer.
            byte[] source = bytes.clone();
            var key = VmChunkCache.key(path, source);
            var hit = cache.get(key);
            if (hit != null) {
                PhoneDirect.validateImports(path, hit.imports(), graph);
                byte[] chunk = hit.chunk();
                reused++;
                lookup += System.nanoTime() - start;
                return chunk;
            }
            lookup += System.nanoTime() - start;
            checkCancelled(cancelled);
            start = System.nanoTime();
            var input = PhoneDirect.prepare(path, decode(source), graph);
            bind += System.nanoTime() - start;
            return generate(path, input, key);
        }

        /** Automatic selection always binds and checks imports first. Only whole, unmodified
         * VM modules can reach this lookup. Probe builds bypass it to keep timings comparable. */
        @Override public byte[] emitBound(String path, CompilerInput.Locals input) throws IOException {
            long start = System.nanoTime();
            // Strict UTF-8 round-trips. Hash the exact bound text, not mutable snapshot bytes
            // that may have been changed by a callback while resolving transitive imports.
            var key = VmChunkCache.key(path, input.getSource().getBytes(StandardCharsets.UTF_8));
            var hit = cache.get(key);
            if (hit != null) {
                byte[] chunk = hit.chunk();
                reused++;
                lookup += System.nanoTime() - start;
                return chunk;
            }
            lookup += System.nanoTime() - start;
            return generate(path, input, key);
        }

        private byte[] generate(String path, CompilerInput.Locals input, VmChunkCache.Key key) throws IOException {
            checkCancelled(cancelled);
            long start = System.nanoTime();
            byte[] chunk = PhoneDirect.emit(path, input);
            emit += System.nanoTime() - start;
            pending.add(new Pending(key, chunk, input.getMetadata().getImports()));
            return chunk;
        }
    }

    private static String decode(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    /** Validate the entire direct snapshot before invoking the optional class backend.
     * If any selection fails the host must discard its staged classes. */
    public static Map<String, byte[]> compileMixed(Map<String, byte[]> snapshot, List<String> paths,
                                                  ClassEmitter target) throws IOException {
        return compileMixed(snapshot, paths, target, NEVER_CANCELLED);
    }

    /** Cancellation is cooperative at module boundaries, including the last staged class. */
    public static Map<String, byte[]> compileMixed(Map<String, byte[]> snapshot, List<String> paths,
                                                  ClassEmitter target, BooleanSupplier cancelled) throws IOException {
        return compileMixedBuild(snapshot, paths, target, cancelled).assets();
    }

    public static VmBuild compileMixedBuild(Map<String, byte[]> snapshot, List<String> paths,
                                            ClassEmitter target, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        if (target == null || paths == null || paths.isEmpty() || paths.size() > CLASS_MODULES)
            throw new IOException("Expected 1 to 16 class modules and a class emitter");
        Set<String> selected = new LinkedHashSet<>();
        for (String path : paths) {
            checkCancelled(cancelled);
            if (path == null || path.length() > 240 || !selected.add(path))
                throw new IOException("Invalid or duplicate class module selection");
        }
        return cached(snapshot, cancelled, VmChunkCache.process(), selected, target, null);
    }

    /** Probe bound modules in source path order. A null rejection selects Class within
     * budget. Report null for Class or the VM reason for every module before staging. */
    public static Map<String, byte[]> compileAuto(Map<String, byte[]> snapshot, ClassEmitter target,
                                                 BooleanSupplier cancelled,
                                                 Function<CompilerInput.Locals, String> rejection,
                                                 BiConsumer<String, String> report) throws IOException {
        return compileAuto(snapshot, target, cancelled, rejection, report, null);
    }

    public static Map<String, byte[]> compileAuto(Map<String, byte[]> snapshot, ClassEmitter target,
                                                 BooleanSupplier cancelled,
                                                 Function<CompilerInput.Locals, String> rejection,
                                                 BiConsumer<String, String> report, AotProbe probe) throws IOException {
        return compileAutoBuild(snapshot, target, cancelled, rejection, report, probe).assets();
    }

    public static VmBuild compileAutoBuild(Map<String, byte[]> snapshot, ClassEmitter target,
                                           BooleanSupplier cancelled,
                                           Function<CompilerInput.Locals, String> rejection,
                                           BiConsumer<String, String> report, AotProbe probe) throws IOException {
        checkCancelled(cancelled);
        if (target == null || rejection == null || report == null)
            throw new IOException("Expected class emitter, eligibility check and reporter");
        return cached(snapshot, cancelled, VmChunkCache.process(), Collections.emptySet(), target,
                new Auto(rejection, report, probe));
    }

    private static final class Auto {
        final Function<CompilerInput.Locals, String> rejection;
        final BiConsumer<String, String> report;
        final Map<String, String> decisions = new LinkedHashMap<>();
        final Set<String> companions = new HashSet<>();
        int extractedFunctions;
        int remaining = CLASS_SOURCE_BYTES;

        final AotProbe probe;

        Auto(Function<CompilerInput.Locals, String> rejection, BiConsumer<String, String> report, AotProbe probe) {
            this.rejection = rejection;
            this.report = report;
            this.probe = probe;
        }

        boolean select(String path, CompilerInput.Locals input, int bytes, boolean main, int count) {
            String reason;
            if (main) reason = "入口模块保留 VM";
            else if (count >= CLASS_MODULES) reason = "JVM 模块已达 16 个";
            else if (bytes > remaining) reason = "JVM 模块源码合计超过 512 KiB";
            else reason = rejection.apply(input);
            decisions.put(path, reason);
            if (reason == null) remaining -= bytes;
            return reason == null;
        }
    }

    // Resolve leaves first. At most CLASS_MODULES candidates are retained. Cycles and
    // imports of VM modules cannot prove a synchronous call chain across the Class boundary.
    private static Set<String> synchronousPaths(ApplicationGraph graph, Map<String, CompilerInput.Locals> pending,
                                                Set<String> companions) {
        Set<String> ready = new HashSet<>();
        int before;
        do {
            before = ready.size();
            for (var entry : pending.entrySet()) {
                // A VM module with compiled leaves is still a VM dependency.
                if (companions.contains(entry.getKey()) || ready.contains(entry.getKey())) continue;
                boolean resolved = true;
                for (String name : entry.getValue().getMetadata().getImports()) {
                    if (!ready.contains(graph.getModules().get(name))) { resolved = false; break; }
                }
                if (resolved) ready.add(entry.getKey());
            }
        } while (ready.size() > before);
        return ready;
    }

    private static String mixedIndex(ApplicationGraph graph, Map<String, CompilerInput.Locals> pending,
                                     Set<String> companions, ClassEmitter target, BooleanSupplier cancelled) throws IOException {
        Set<String> classes = new HashSet<>();
        StringBuilder index = new StringBuilder();
        checkCancelled(cancelled);
        var providers = new LinkedHashMap<>(pending);
        companions.forEach(providers::remove);
        target.link(Collections.unmodifiableMap(providers));
        providers.clear();
        for (String path : graph.getModules().values()) {
            checkCancelled(cancelled);
            index.append(path);
            if (pending.containsKey(path)) {
                String name = target.emit(path, pending.remove(path));
                checkCancelled(cancelled);
                if (name == null || !name.matches("Chunk_[0-9a-f]{32}_Dynamic") || !classes.add(name))
                    throw new IOException("Invalid or duplicate module class: " + path);
                index.append(companions.contains(path) ? "\t+" : "\t").append(name);
            }
            index.append('\n');
        }
        return index.toString();
    }

    private static Map<String, byte[]> pack(Map<String, byte[]> snapshot, BooleanSupplier cancelled,
                                            Set<String> selected, ClassEmitter target,
                                            Compiler compiler, Auto auto) throws IOException {
        if (snapshot.size() > ApplicationModules.MAX_MODULES + RunSnapshot.ASSETS)
            throw new IOException("Too many project entries");
        Map<String, byte[]> entries = new TreeMap<>();
        Set<String> paths = new HashSet<>();
        List<String> sourcePaths = new ArrayList<>();
        var sourceBudget = new ApplicationGraph.Budget();
        int assetBudget = RunSnapshot.TOTAL_ASSETS, assets = 0;
        // Resolve every name before compiling any module. A require may point to a later path.
        for (var entry : snapshot.entrySet()) {
            checkCancelled(cancelled);
            String path = entry.getKey();
            byte[] bytes = entry.getValue();
            if (path == null || bytes == null || path.length() > 240 || !paths.add(path.toLowerCase(Locale.ROOT)))
                throw new IOException("Invalid or duplicate project entry");
            entries.put(path, bytes);
            if (RunSnapshot.asset(path)) {
                int limit = path.equals("nelua.json") ? 65536 : RunSnapshot.ASSET_BYTES;
                if (++assets > RunSnapshot.ASSETS || bytes.length > limit || (assetBudget -= bytes.length) < 0)
                    throw new IOException("Asset limit: " + path);
                continue;
            }
            if ((bytes.length != 0 && bytes[0] == 27) || !sourceBudget.take(bytes.length))
                throw new IOException("Invalid or oversized source: " + path);
            sourcePaths.add(path);
        }
        checkCancelled(cancelled);
        var graph = new ApplicationGraph(sourcePaths);
        checkCancelled(cancelled);
        if (!graph.getProblems().isEmpty()) {
            var problem = graph.getProblems().get(0);
            throw new IOException(problem.getMessage() + " " + problem.getPath());
        }
        int remaining = CLASS_SOURCE_BYTES;
        for (String path : selected) {
            checkCancelled(cancelled);
            if (!graph.getModules().containsValue(path)) throw new IOException("Unknown class module: " + path);
            if ((remaining -= entries.get(path).length) < 0)
                throw new IOException(path + ": JVM 模块源码合计超过 512 KiB");
        }
        Map<String, byte[]> apk = new LinkedHashMap<>();
        for (var entry : entries.entrySet()) {
            checkCancelled(cancelled);
            String path = entry.getKey();
            if (RunSnapshot.asset(path))
                apk.put(path.equals("nelua.json") ? "assets/nelua.json" : path, entry.getValue());
        }
        var bytecodeBudget = new ApplicationGraph.Budget();
        Map<String, CompilerInput.Locals> pending = new HashMap<>();
        Collection<String> order = graph.getModules().values();
        AotProbe probe = auto == null ? null : auto.probe;
        boolean forced = probe != null && probe.mode != AotProbe.Mode.SHADOW;
        if (forced && (order.size() != 1 || !graph.getModules().containsKey("main")))
            throw new IOException("Forced AOT comparison requires a single main module");
        ShadowPlanner shadow = probe != null && !forced
                ? new ShadowPlanner(graph, CLASS_MODULES, CLASS_SOURCE_BYTES, auto.rejection) : null;
        if (auto != null) order = new TreeSet<>(order);
        for (String path : order) {
            checkCancelled(cancelled);
            if (selected.contains(path)) continue;
            byte[] chunk;
            try {
                byte[] bytes = entries.get(path);
                if (auto == null) {
                    chunk = compiler.emit(path, bytes, graph);
                } else {
                    long start = probe == null ? 0 : System.nanoTime();
                    var input = PhoneDirect.prepare(path, decode(bytes), graph);
                    if (probe != null) probe.elapsed(AotProbe.Phase.BIND, start);
                    if (shadow != null) {
                        start = System.nanoTime();
                        shadow.observe(path, input, bytes.length);
                        probe.elapsed(AotProbe.Phase.SHADOW, start);
                    }
                    checkCancelled(cancelled);
                    if (probe != null) start = System.nanoTime();
                    boolean chosen = auto.select(path, input, bytes.length,
                            path.equals(graph.getModules().get("main")), pending.size());
                    checkCancelled(cancelled);
                    if (chosen) {
                        if (probe != null) probe.elapsed(AotProbe.Phase.PLAN, start);
                        pending.put(path, input);
                        continue;
                    }
                    if (pending.size() < CLASS_MODULES && bytes.length <= auto.remaining) {
                        FunctionPartition split;
                        if (!forced) split = FunctionPartition.planAuto(path, input, auto.rejection);
                        else if (probe.mode == AotProbe.Mode.GROUP)
                            split = FunctionPartition.planGroup(path, input, auto.rejection);
                        else split = FunctionPartition.plan(path, input, auto.rejection);
                        if (split != null) {
                            input = split.getVm();
                            pending.put(path, split.getCompanionInput());
                            auto.companions.add(path);
                            auto.extractedFunctions += split.getCount();
                            auto.remaining -= bytes.length;
                            auto.decisions.put(path, FUNCTION_DEX + split.getCount() + "，" + auto.decisions.get(path));
                        }
                    }
                    if (forced && !auto.companions.contains(path))
                        throw new IOException(path + ": ineligible for " + probe.mode);
                    if (probe != null) {
                        probe.elapsed(AotProbe.Phase.PLAN, start);
                        start = System.nanoTime();
                    }
                    chunk = probe == null && !auto.companions.contains(path)
                            ? compiler.emitBound(path, input)
                            : PhoneDirect.emit(path, input);
                    if (probe != null) probe.elapsed(AotProbe.Phase.VM, start);
                }
            } catch (LuaError | StackOverflowError e) {
                throw new IOException(path + ": " + e.getMessage(), e);
            }
            checkCancelled(cancelled);
            if (!bytecodeBudget.take(chunk.length))
                throw new IOException("Bytecode limit: " + path);
            apk.put("assets/" + path + "c", chunk);
        }
        // Manual selection can defer retaining any bound trees until VM work is done.
        for (String path : graph.getModules().values()) {
            if (!selected.contains(path)) continue;
            checkCancelled(cancelled);
            try {
                pending.put(path, PhoneDirect.prepare(path, decode(entries.get(path)), graph));
            } catch (LuaError | StackOverflowError e) {
                throw new IOException(path + ": " + e.getMessage(), e);
            }
        }
        Set<String> companions = auto == null ? Collections.emptySet() : auto.companions;
        var synchronous = synchronousPaths(graph, pending, companions);
        for (String path : new TreeSet<>(pending.keySet())) {
            if (synchronous.contains(path) || companions.contains(path)) continue;
            checkCancelled(cancelled);
            String reason = "require 存在循环或依赖未编入 Class 的模块";
            if (auto == null) throw new IOException(path + ": " + reason);
            auto.decisions.put(path, reason);
            long start = probe == null ? 0 : System.nanoTime();
            var input = pending.remove(path);
            byte[] chunk = probe == null ? compiler.emitBound(path, input) : PhoneDirect.emit(path, input);
            if (probe != null) probe.elapsed(AotProbe.Phase.VM, start);
            if (!bytecodeBudget.take(chunk.length)) throw new IOException("Bytecode limit: " + path);
            apk.put("assets/" + path + "c", chunk);
        }
        if (shadow != null) {
            checkCancelled(cancelled);
            long start = System.nanoTime();
            shadow.plan().forEach((path, advice) -> probe.advise(path, advice.getSummary()));
            probe.elapsed(AotProbe.Phase.SHADOW, start);
        }
        if (auto != null) {
            for (var decision : auto.decisions.entrySet()) {
                checkCancelled(cancelled);
                auto.report.accept(decision.getKey(), decision.getValue());
            }
            checkCancelled(cancelled);
        }
        String index = pending.isEmpty() ? graph.index() : mixedIndex(graph, pending, companions, target, cancelled);
        apk.put("assets/modules.list", index.getBytes(StandardCharsets.US_ASCII));
        checkCancelled(cancelled);
        return Collections.unmodifiableMap(apk);
    }
}
