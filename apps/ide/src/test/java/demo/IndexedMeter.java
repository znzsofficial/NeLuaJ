package demo;

import android.content.Context;
import android.widget.TextView;

/** Layout metadata must be read from the project archive, not the test classpath. */
public final class IndexedMeter extends MeterBase {
    static { fail(); }
    private static void fail() { throw new AssertionError("Unexpected widget initialization"); }
    public IndexedMeter(Context context) { super(context); }
    public void setOnLimitListener(OnLimitListener listener) {}
    public void setOnPairListener(OnPairListener listener) {}
    public void setRange(int low, int high) {}
    public interface OnLimitListener { boolean onLimit(int value); }
    public interface OnPairListener { void before(); void after(); }
    public static final class NoContext extends TextView {
        public NoContext(Context context, int unused) { super(context); }
    }
}

class MeterBase extends TextView {
    MeterBase(Context context) { super(context); }
    public void setThreshold(int value) {}
}
