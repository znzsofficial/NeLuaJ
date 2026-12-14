package com.nekolaska.ideprobe.leaf;

import android.content.Context;

public final class LeafMarker {
    private LeafMarker() {}

    public static String describe(Context context) {
        return context.getString(R.string.neluaj_probe_leaf);
    }
}
