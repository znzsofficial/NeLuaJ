package com.nekolaska.ideprobe;

import android.content.Context;
import com.nekolaska.ideprobe.direct.DirectMarker;

/** Reach the leaf only through the direct library's implementation dependency. */
public final class ProbeEntry {
    private ProbeEntry() {}

    public static String describe(Context context) {
        return context.getPackageName() + "\n" + DirectMarker.describe(context);
    }
}
