package com.nekolaska.runner;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import com.nekolaska.compiler.PhoneBuild;

/** One debug run. The IO thread owns the resource counters. */
final class RunBench {
    private static final String TAG = "NeLuaBench";
    private final long start = now();
    int resources;
    long previewNs = -1;

    static long now() { return SystemClock.elapsedRealtimeNanos(); }

    static RunBench start(Activity activity) {
        if ((activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0
                || !Log.isLoggable(TAG, Log.DEBUG)) return null;
        var bench = new RunBench();
        bench.event("run_create", "");
        return bench;
    }

    void event(String name, String fields) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, name + " t=" + now()
                + " pid=" + android.os.Process.myPid() + " run=" + start + fields);
    }

    void watchContent(Activity activity) {
        if (Build.VERSION.SDK_INT < 29) return;
        View decor = activity.getWindow().getDecorView();
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                ViewGroup content = activity.findViewById(android.R.id.content);
                if (content == null || content.getChildCount() == 0 || !hasContent(content)) return true;
                var observer = decor.getViewTreeObserver();
                observer.removeOnPreDrawListener(this);
                if (decor.isHardwareAccelerated()) {
                    long draw = now();
                    observer.registerFrameCommitCallback(() -> event("run_frame", " preDraw=" + draw));
                }
                return true;
            }
        });
    }

    private static boolean hasContent(View view) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0
                || view.getWidth() == 0 || view.getHeight() == 0) return false;
        if (!(view instanceof ViewGroup group)) return view.isShown();
        for (int i = 0; i < group.getChildCount(); i++)
            if (hasContent(group.getChildAt(i))) return true;
        return false;
    }

    void built(long buildNs, PhoneBuild.Image image) {
        StringBuilder fields = new StringBuilder(" buildNs=").append(buildNs)
                .append(" resources=").append(resources).append(" codeSha256=").append(image.codeSha256());
        if (previewNs >= 0) fields.append(" previewNs=").append(previewNs);
        var m = image.metrics();
        fields.append(" vmCompiled=").append(m.compiled()).append(" vmReused=").append(m.reused())
                .append(" luaNs=").append(m.luaNs()).append(" lookupNs=").append(m.lookupNs())
                .append(" bindNs=").append(m.bindNs()).append(" emitNs=").append(m.emitNs())
                .append(" resourceCheckNs=").append(m.resourceCheckNs()).append(" whole=").append(m.whole())
                .append(" partial=").append(m.partial()).append(" extracted=").append(m.extracted());
        if (m.javaNs() > 0) fields.append(" javaNs=").append(m.javaNs());
        if (image.dex() != null) fields.append(" d8Ns=").append(m.d8Ns()).append(" d8Reused=").append(m.d8Reused());
        event("run_build", fields.toString());
    }
}
