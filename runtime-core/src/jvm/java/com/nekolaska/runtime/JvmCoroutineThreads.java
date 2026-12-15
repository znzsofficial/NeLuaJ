package com.nekolaska.runtime;

import org.luajvm.spi.CoroutineThreads;

/** JDK-only carrier. Excluded from the Android compilation source roots. */
public final class JvmCoroutineThreads implements CoroutineThreads {
    @Override public Thread start(Runnable body, String name, long stackBytes) {
        return Thread.ofVirtual().name(name).start(body);
    }
}
