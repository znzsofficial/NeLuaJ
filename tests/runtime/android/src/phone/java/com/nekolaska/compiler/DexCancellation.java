package com.nekolaska.compiler;

import android.util.Log;
import java.util.Collections;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** The callback passed to PhoneDex is polled exclusively by the running D8 command. */
public final class DexCancellation {
    private DexCancellation() {}

    public static void verify() throws Exception {
        var sample = PhoneClassCompiler.compile("cancel.lua", "local n=0 return function(x) n=n+x return n end");
        var classes = Collections.singletonMap("L" + sample.binaryName().replace('.', '/') + ";", sample.bytecode());
        var polls = new AtomicInteger();
        try {
            PhoneDex.compile(classes, () -> {
                polls.incrementAndGet();
                return true;
            });
            throw new AssertionError("D8 ignored cancellation");
        } catch (CancellationException expected) {
            if (polls.get() == 0) throw new AssertionError("No D8 poll");
            Log.i("NeLuaProbe", "D8_CANCEL_OK polls=" + polls.get());
        }
    }
}
