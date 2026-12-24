package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** A requested backend is never silently substituted in either process. */
public final class MixedPack {
    private MixedPack() {}
    public static final boolean AVAILABLE = false;
    public record Result(Map<String, byte[]> assets, byte[] dex, int vmReused, boolean dexReused,
                         PhoneBundle.VmBuild lua, long javaNanos, long dexNanos, java.util.Set<String> projectDescriptors) {
        public Result(Map<String, byte[]> assets, byte[] dex, int vmReused, boolean dexReused) {
            this(assets, dex, vmReused, dexReused, null, 0, 0, java.util.Collections.emptySet());
        }
        public Result(Map<String, byte[]> assets, byte[] dex, int vmReused) { this(assets, dex, vmReused, false); }
        public Result(Map<String, byte[]> assets, byte[] dex) { this(assets, dex, 0); }
    }

    @FunctionalInterface public interface ProjectCompiler {
        Map<String, byte[]> compile(BooleanSupplier cancelled) throws Exception;
    }

    public static Result compile(Map<String, byte[]> snapshot, List<String> paths, BooleanSupplier cancelled,
                                 java.util.function.BiConsumer<String,String> automatic, boolean owner, ProjectCompiler project,
                                 com.nekolaska.language.AotProbe probe) {
        throw new IllegalArgumentException("此 IDE 未启用 JVM 混合编译，请使用包含 D8 的版本");
    }
}
