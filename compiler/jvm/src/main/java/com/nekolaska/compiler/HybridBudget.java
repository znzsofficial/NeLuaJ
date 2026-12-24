package com.nekolaska.compiler;

import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Per-build deadline and output limits. PhoneBundle bounds retained source before lowering. */
final class HybridBudget {
    static final int CLASS_BYTES = 256 * 1024;
    static final int TOTAL_CLASS_BYTES = 1 << 20;
    static final int DEX_BYTES = 1 << 20;
    static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final BooleanSupplier cancelled;
    private final LongSupplier clock;
    private final long started;
    private int remaining = TOTAL_CLASS_BYTES;

    HybridBudget(BooleanSupplier cancelled, LongSupplier clock) {
        this.cancelled = cancelled;
        this.clock = clock;
        started = clock.getAsLong();
    }

    // D8 may poll from its worker. Only the compiler owner reports failures.
    boolean stopRequested() {
        return cancelled.getAsBoolean() || expired();
    }

    private boolean expired() {
        return clock.getAsLong() - started >= TIMEOUT_NANOS;
    }

    void check() {
        if (cancelled.getAsBoolean()) throw new CancellationException("混合编译已取消");
        if (expired()) throw new IllegalStateException("混合编译超时（30 秒），请减少 JVM 模块");
    }

    void charge(String path, int bytes) {
        check();
        if (bytes <= 0) throw new IllegalArgumentException(path + ": Class 为空");
        if (bytes > CLASS_BYTES)
            throw new IllegalArgumentException(path + ": 单个 Class " + bytes + " B，超过上限 " + CLASS_BYTES + " B");
        if (bytes > remaining) throw new IllegalArgumentException(path + ": D8 输入 Class 总大小 "
                + (TOTAL_CLASS_BYTES - remaining + bytes) + " B，超过上限 " + TOTAL_CLASS_BYTES + " B");
        remaining -= bytes;
    }

    static void checkDexSize(int bytes) {
        if (bytes <= 0) throw new IllegalStateException("生成的 DEX 为空");
        if (bytes > DEX_BYTES)
            throw new IllegalStateException("生成的 DEX " + bytes + " B，超过上限 " + DEX_BYTES + " B");
    }
}
