package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.language.AotProbe;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.TreeSet;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;

/** Compile a frozen project without loading any of its classes in Builder. */
public final class MixedPack {
    private MixedPack() {}
    private static final Semaphore SLOT = new Semaphore(1);
    public static final boolean AVAILABLE = true;
    public record Result(Map<String, byte[]> assets, byte[] dex, int vmReused, boolean dexReused,
                         PhoneBundle.VmBuild lua, long javaNanos, long dexNanos, Set<String> projectDescriptors) {
        public Result(Map<String, byte[]> assets, byte[] dex, int vmReused, boolean dexReused) {
            this(assets, dex, vmReused, dexReused, null, 0, 0, Collections.emptySet());
        }
        public Result(Map<String, byte[]> assets, byte[] dex, int vmReused) { this(assets, dex, vmReused, false); }
        public Result(Map<String, byte[]> assets, byte[] dex) { this(assets, dex, 0); }
    }

    public static Result compile(Map<String, byte[]> snapshot, List<String> paths,
                                 BooleanSupplier cancelled) throws Exception {
        return compile(snapshot, paths, cancelled, null, false);
    }

    /** Non-null reporting callback enables automatic selection. Explicit requests stay strict. */
    public static Result compile(Map<String, byte[]> snapshot, List<String> paths,
                                 BooleanSupplier cancelled, BiConsumer<String,String> automatic, boolean owner) throws Exception {
        return compile(snapshot, paths, cancelled, automatic, owner, null);
    }

    @FunctionalInterface public interface ProjectCompiler {
        Map<String, byte[]> compile(BooleanSupplier cancelled) throws Exception;
    }

    public static Result compile(Map<String, byte[]> snapshot, List<String> paths,
                                 BooleanSupplier cancelled, BiConsumer<String,String> automatic, boolean owner,
                                 ProjectCompiler project) throws Exception {
        return compile(snapshot, paths, cancelled, automatic, owner, project, null);
    }

    public static Result compile(Map<String, byte[]> snapshot, List<String> paths,
                                 BooleanSupplier cancelled, BiConsumer<String,String> automatic, boolean owner,
                                 ProjectCompiler project, AotProbe probe) throws Exception {
        if (probe != null && (automatic == null || owner || project != null))
            throw new IllegalArgumentException("Comparison requires automatic Lua-only compilation off the page owner");
        if (owner && automatic == null) throw new IllegalArgumentException("Owner pages require automatic selection");
        if (automatic != null && !paths.isEmpty()) throw new IllegalArgumentException("Conflicting module selection");
        var budget = new HybridBudget(cancelled, System::nanoTime);
        budget.check();
        if (!SLOT.tryAcquire()) throw new IllegalStateException("已有混合编译任务正在运行");
        try {
            var classes = new LinkedHashMap<String, byte[]>();
            PhoneBundle.ClassEmitter emit = new PhoneBundle.ClassEmitter() {
                private Map<String, ModuleLeaf> exports;

                @Override public void link(Map<String, CompilerInput.Locals> providers) {
                    exports = ModuleLeaf.exports(providers);
                }

                @Override public String emit(String path, CompilerInput.Locals input) {
                    long start = probe == null ? 0 : System.nanoTime();
                    var result = PhoneClassCompiler.emit(path, input, exports);
                    if (probe != null) probe.elapsed(AotProbe.Phase.CLASS, start);
                    byte[] bytes = result.bytecode();
                    budget.charge(path, bytes.length);
                    String binary = result.binaryName();
                    if (classes.put("L" + binary.replace('.', '/') + ";", bytes) != null)
                        throw new IllegalArgumentException("Duplicate generated class " + binary);
                    return binary.substring(binary.lastIndexOf('.') + 1);
                }
            };
            var build = automatic == null && paths.isEmpty() && project != null
                    ? PhoneBundle.compileVm(snapshot, budget::stopRequested)
                    : automatic == null
                    ? PhoneBundle.compileMixedBuild(snapshot, paths, emit, budget::stopRequested)
                    : PhoneBundle.compileAutoBuild(snapshot, emit, budget::stopRequested,
                            owner ? AutoClassPolicy::ownerRejection : AutoClassPolicy::rejection, automatic, probe);
            long javaNanos = 0;
            var descriptors = new TreeSet<String>();
            var lambdaOwners = new TreeSet<String>();
            if (project != null) {
                long start = System.nanoTime();
                for (var entry : project.compile(budget::stopRequested).entrySet()) {
                    byte[] bytes = entry.getValue();
                    budget.charge(entry.getKey(), bytes.length);
                    // Freeze externally supplied buffers before hashing or handing them to D8.
                    byte[] frozen = bytes.clone();
                    if (classes.put(entry.getKey(), frozen) != null)
                        throw new IllegalArgumentException("Duplicate project class " + entry.getKey());
                    if (JavaBootstrap.needsLambda(entry.getKey(), frozen)) lambdaOwners.add(entry.getKey());
                    descriptors.add(entry.getKey());
                }
                javaNanos = System.nanoTime() - start;
            }
            long start = System.nanoTime();
            var image = classes.isEmpty() ? null : PhoneDex.build(classes, budget, probe != null,
                    lambdaOwners, descriptors.size());
            long dexNanos = image == null ? 0 : System.nanoTime() - start;
            if (probe != null && image != null) probe.elapsed(AotProbe.Phase.D8, start);
            budget.check();
            if (image != null) descriptors.addAll(image.synthetics());
            return new Result(build.assets(), image == null ? null : image.bytes(), build.reused(),
                    image != null && image.reused(), build, javaNanos, dexNanos, Collections.unmodifiableSet(descriptors));
        } catch (Exception failure) {
            // PhoneBundle and D8 see a boolean. Distinguish timeout from user cancellation here.
            budget.check();
            throw failure;
        } finally {
            SLOT.release();
        }
    }
}
