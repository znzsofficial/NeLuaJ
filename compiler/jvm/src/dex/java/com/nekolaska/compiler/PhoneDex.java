package com.nekolaska.compiler;

import com.android.tools.r8.*;
import com.android.tools.r8.origin.Origin;
import com.nekolaska.config.ProjectClasses;
import java.util.Collections;
import java.util.TreeSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Only verified lambda call sites in this build's classes may add helpers to the single DEX. */
final class PhoneDex {
    private static final int MIN_API = 26;
    private static final DexImageCache CACHE = new DexImageCache();

    static DexImageCache.Image build(Map<String, byte[]> inputs, HybridBudget budget, boolean probe,
                                     Set<String> owners, int projectCount)
            throws CompilationFailedException {
        checkInventory(projectCount, 0);
        if (probe) return emit(new java.util.TreeMap<>(inputs), budget::stopRequested, owners, projectCount);
        var image = CACHE.compile(inputs, MIN_API, owners.isEmpty(), budget,
                sorted -> emit(sorted, budget::stopRequested, owners, projectCount));
        // Check cached helper metadata against this build's actual call sites too.
        if (image.reused()) {
            checkInventory(projectCount, image.synthetics().size());
            checkOwners(image.synthetics(), owners);
        }
        return image;
    }

    // Lua classes share the DEX byte budget but never enter nelua.classes.
    private static void checkInventory(int projectCount, int helpers) {
        if (helpers > ProjectClasses.MAX_CLASSES - projectCount)
            throw new IllegalStateException("Java 工程类与依赖（含 R）" + projectCount + " 个，Lambda 合成类 "
                    + helpers + " 个，合计超过加载清单上限 " + ProjectClasses.MAX_CLASSES + " 个");
    }

    static byte[] compile(Map<String, byte[]> inputs, BooleanSupplier stopRequested) throws CompilationFailedException {
        return emit(inputs, stopRequested, Collections.emptySet(), 0).bytes();
    }

    private static DexImageCache.Image emit(Map<String, byte[]> inputs, BooleanSupplier stopRequested,
                                            Set<String> owners, int projectCount) throws CompilationFailedException {
        var output = new SingleDex(inputs.keySet(), owners);
        var builder = D8Command.builder();
        // This pinned D8 reports synthetic contexts only for intermediate output.
        // The full program is emitted in one run; no additional DEX or global output is accepted.
        if (!owners.isEmpty()) builder.setIntermediate(true).setEnableVerboseSyntheticNames(true)
                .setSyntheticInfoConsumer(output);
        for (byte[] input : inputs.values()) builder.addClassProgramData(input, Origin.unknown());
        var command = builder
                .setMinApiLevel(MIN_API)
                .setDisableDesugaring(owners.isEmpty())
                .setCancelCompilationChecker(stopRequested::getAsBoolean)
                .setProgramConsumer(output)
                .build();
        var workers = Executors.newSingleThreadExecutor();
        try {
            D8.run(command, workers);
            var image = output.result();
            // Validate the complete inventory before DexImageCache can retain or evict anything.
            checkInventory(projectCount, image.synthetics().size());
            return image;
        } catch (CompilationFailedException failure) {
            if (failure.wasCancelled()) throw new CancellationException("D8 已取消");
            // D8 wraps consumer exceptions in a generic "Compilation failed to complete".
            output.checkFailure();
            throw failure;
        } finally {
            workers.shutdownNow();
        }
    }

    private static String ownerOf(String descriptor) {
        String binary = descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
        String owner = ProjectClasses.lambdaOwner(binary);
        if (owner == null) throw new IllegalStateException("不支持的 D8 合成类 " + descriptor);
        return "L" + owner.replace('.', '/') + ";";
    }

    private static void checkOwners(Set<String> helpers, Set<String> owners) {
        if (owners.isEmpty() && helpers.isEmpty()) return;
        var actual = new TreeSet<String>();
        for (String helper : helpers) actual.add(ownerOf(helper));
        if (!owners.equals(actual)) throw new IllegalStateException("Lambda 合成类与输入类归属不一致");
    }

    private static final class SingleDex implements DexIndexedConsumer, SyntheticInfoConsumer {
        private final Set<String> expected;
        private final Set<String> owners;
        private final Set<String> helpers = new TreeSet<>();
        private Set<String> actual;
        private byte[] bytes;
        private boolean finished, helpersFinished;
        private IllegalStateException validationFailure;

        SingleDex(Set<String> expected, Set<String> owners) {
            this.expected = expected;
            this.owners = owners;
            helpersFinished = owners.isEmpty();
        }

        @Override public synchronized void acceptSyntheticInfo(SyntheticInfoConsumerData info) {
            String helper = info.getSyntheticClass().getDescriptor();
            String owner = info.getSynthesizingContextClass().getDescriptor();
            try {
                if (helpersFinished || !owners.contains(owner) || !owner.equals(ownerOf(helper))
                        || expected.contains(helper) || !helpers.add(helper))
                    throw new IllegalStateException("D8 合成类冲突或来源不符 " + helper);
                if (helpers.size() > ProjectClasses.MAX_CLASSES) throw new IllegalStateException("Lambda 合成类数量超限");
            } catch (IllegalStateException invalid) {
                validationFailure = invalid;
                throw invalid;
            }
        }

        synchronized void checkFailure() {
            if (validationFailure != null) throw validationFailure;
        }

        @Override public synchronized void finished() { helpersFinished = true; }

        @Override public synchronized void accept(int index, ByteDataView data, Set<String> descriptors,
                                                  DiagnosticsHandler diagnostics) {
            checkFailure();
            try {
                HybridBudget.checkDexSize(data.getLength());
                if (finished || index != 0 || bytes != null || !descriptors.containsAll(expected))
                    throw new IllegalStateException("D8 输出异常：要求单个 DEX 且包含全部输入类");
            } catch (IllegalStateException invalid) {
                validationFailure = invalid;
                throw invalid;
            }
            actual = new TreeSet<>(descriptors);
            actual.removeAll(expected);
            bytes = data.copyByteData();
        }

        @Override public synchronized void finished(DiagnosticsHandler diagnostics) { finished = true; }

        synchronized DexImageCache.Image result() {
            checkFailure();
            if (!finished || !helpersFinished || bytes == null || !actual.equals(helpers))
                throw new IllegalStateException("Incomplete DEX or unexpected synthetic classes");
            checkOwners(helpers, owners);
            return new DexImageCache.Image(bytes, helpers);
        }
    }
}
