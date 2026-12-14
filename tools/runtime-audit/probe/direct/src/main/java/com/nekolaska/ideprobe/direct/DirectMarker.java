package com.nekolaska.ideprobe.direct;

import android.content.Context;
import com.nekolaska.ideprobe.leaf.LeafMarker;

public final class DirectMarker {
    private DirectMarker() {}

    public static String describe(Context context) {
        return context.getString(R.string.neluaj_probe_direct) + " / " + LeafMarker.describe(context);
    }
}
