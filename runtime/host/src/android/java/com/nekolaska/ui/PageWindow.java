package com.nekolaska.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.*;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.Function;

/** Owner-page window controls. No View listener is replaced and no insets are consumed. */
@SuppressWarnings("deprecation")
final class PageWindow implements AutoCloseable {
    private static final int LAYOUT = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
    private final Window window;
    private final View decor;
    private final int statusColor, navigationColor, initialFlags;
    private final boolean initialKeepOn, enforced, initialContrast;
    private final int softInput;
    private final ArrayList<Target> targets = new ArrayList<>();
    private final ViewTreeObserver.OnGlobalLayoutListener layout = () -> dirty = true;
    private final ViewTreeObserver.OnPreDrawListener draw = this::beforeDraw;
    private final int[] position = new int[2];
    private final IdentityHashMap<View, WindowPadding> requested = new IdentityHashMap<>();
    private Globals owner;
    private WindowInsets last;
    private boolean dirty = true, closed, keepChanged, deferred;
    private Boolean initialLight, initialLightNavigation, surfaceLight, explicitLight;
    private boolean edgeEnabled, controlledContrast, appearancePending;
    private View shell;

    private final WindowPadding.EdgePolicy edgePolicy;

    PageWindow(Activity activity, WindowPadding.EdgePolicy edgePolicy) {
        main();
        this.edgePolicy = edgePolicy;
        window = activity.getWindow();
        decor = window.getDecorView();
        statusColor = window.getStatusBarColor();
        navigationColor = window.getNavigationBarColor();
        initialFlags = decor.getSystemUiVisibility();
        initialKeepOn = (window.getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0;
        enforced = WindowPadding.enforced(Build.VERSION.SDK_INT, activity.getApplicationInfo().targetSdkVersion);
        initialContrast = Build.VERSION.SDK_INT >= 29 && window.isNavigationBarContrastEnforced();
        softInput = window.getAttributes().softInputMode;
        edge(edgePolicy.requested());
        decor.getViewTreeObserver().addOnGlobalLayoutListener(layout);
        decor.getViewTreeObserver().addOnPreDrawListener(draw);
    }

    void install(Globals g) {
        main();
        if (closed || owner != null || Globals.currentExecution() != g || !PageJavaContext.current().isSynchronous())
            throw new IllegalStateException("window 需要可信同步页面");
        owner = g;
        var api = new LuaTable(g);
        command(api, "width", 0, args -> LuaValue.valueOf(size(true)));
        command(api, "height", 0, args -> LuaValue.valueOf(size(false)));
        command(api, "insets", 0, args -> current().table(g));
        command(api, "edgeToEdge", 1, args -> {
            edge(args.arg1().checkboolean());
            return LuaValue.NONE;
        });
        command(api, "keepScreenOn", 1, args -> {
            keep(args.arg1().checkboolean());
            keepChanged = true;
            return LuaValue.NONE;
        });
        command(api, "lightStatusBar", 1, args -> {
            explicitLight = args.arg1().checkboolean();
            syncIcons();
            return LuaValue.NONE;
        });
        command(api, "applyInsets", 1, args -> {
            var options = args.narg() == 1 || args.arg(2).isnil() ? WindowPadding.Options.ALL
                    : WindowPadding.Options.read(args.checktable(2));
            track((View) args.arg1().checkuserdata(View.class), options, true);
            return LuaValue.NONE;
        });
        g.set("window", api);
    }

    private void command(LuaTable api, String name, int count, Function<Varargs,Varargs> action) {
        api.set(name, new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                main();
                if (closed || Globals.currentExecution() != owner) throw new LuaError("window 页面已关闭或不匹配");
                if (args.narg() != count && !(name.equals("applyInsets") && args.narg() == 2))
                    throw new LuaError("window." + name + " 参数数量错误");
                return action.apply(args);
            }
        });
    }

    private static void main() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("window 仅支持主线程");
    }

    private void edge(boolean enabled) {
        if (!closed) enabled = edgePolicy.enabled(Build.VERSION.SDK_INT, enabled);
        edgeEnabled = enforced || enabled;
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(!edgeEnabled);
        else flags(LAYOUT, edgeEnabled ? LAYOUT : initialFlags);
        if (!enforced) {
            window.setStatusBarColor(enabled ? Color.TRANSPARENT : statusColor);
            window.setNavigationBarColor(enabled ? Color.TRANSPARENT : navigationColor);
        }
        syncIcons();
        dirty = true;
        decor.requestApplyInsets();
    }

    private void flags(int mask, int value) {
        decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~mask) | (value & mask));
    }

    private void keep(boolean enabled) {
        int flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (enabled) window.addFlags(flag);
        else window.clearFlags(flag);
    }

    private void light(boolean enabled, boolean navigation) {
        if (Build.VERSION.SDK_INT >= 30) {
            var controller = window.getInsetsController();
            if (controller != null) {
                int mask = navigation ? WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                        : WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                rememberIcons(navigation, (controller.getSystemBarsAppearance() & mask) != 0);
                controller.setSystemBarsAppearance(enabled ? mask : 0, mask);
                return;
            }
        }
        int mask = navigation ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        rememberIcons(navigation, (initialFlags & mask) != 0);
        flags(mask, enabled ? mask : 0);
    }

    private void rememberIcons(boolean navigation, boolean initial) {
        if (navigation) {
            if (initialLightNavigation == null) initialLightNavigation = initial;
        } else if (initialLight == null) initialLight = initial;
    }

    private int size(boolean width) {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect bounds = window.getWindowManager().getCurrentWindowMetrics().getBounds();
            return width ? bounds.width() : bounds.height();
        }
        int value = width ? decor.getWidth() : decor.getHeight();
        var display = decor.getResources().getDisplayMetrics();
        return value > 0 ? value : width ? display.widthPixels : display.heightPixels;
    }

    private record Safe(WindowPadding bars, int ime, boolean visible) {
        LuaTable table(Globals g) {
            var result = new LuaTable(g);
            result.set("left", LuaValue.valueOf(bars.left()));
            result.set("top", LuaValue.valueOf(bars.top()));
            result.set("right", LuaValue.valueOf(bars.right()));
            result.set("bottom", LuaValue.valueOf(bars.bottom()));
            result.set("ime", LuaValue.valueOf(ime));
            result.set("imeVisible", LuaValue.valueOf(visible));
            return result;
        }
    }

    private Safe current() {
        var insets = decor.getRootWindowInsets();
        if (Build.VERSION.SDK_INT >= 30) {
            if (insets == null) insets = window.getWindowManager().getCurrentWindowMetrics().getWindowInsets();
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            return new Safe(new WindowPadding(safe.left, safe.top, safe.right, safe.bottom),
                    insets.getInsets(WindowInsets.Type.ime()).bottom, insets.isVisible(WindowInsets.Type.ime()));
        }
        if (insets == null) return new Safe(WindowPadding.NONE, 0, false);
        int left = insets.getSystemWindowInsetLeft(), top = insets.getSystemWindowInsetTop();
        int right = insets.getSystemWindowInsetRight(), bottom = insets.getSystemWindowInsetBottom();
        // Pre-R exposes a combined bottom inset. Only the excess over stable bars suggests IME.
        int stable = insets.getStableInsetBottom();
        int ime = bottom > stable + 80 * decor.getResources().getDisplayMetrics().density ? bottom : 0;
        if (ime > 0) bottom = stable;
        if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
            var cutout = insets.getDisplayCutout();
            left = Math.max(left, cutout.getSafeInsetLeft());
            top = Math.max(top, cutout.getSafeInsetTop());
            right = Math.max(right, cutout.getSafeInsetRight());
            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
        }
        return new Safe(new WindowPadding(left, top, right, bottom), ime, ime > 0);
    }

    /** An explicit policy installed before screen.show wins over its default. */
    void attach(View root, int surface) {
        track(root, WindowPadding.Options.ALL, false);
        shell = root;
        // On older platforms unspecified mode can pan the entire window, moving the
        // toolbar offscreen. Respect an explicit activity choice and restore on close.
        if ((softInput & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST) == 0)
            window.setSoftInputMode(softInput | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        // At relative luminance 0.179 black and white have the same contrast.
        surfaceLight = Color.luminance(surface) > 0.179f;
        controlledContrast = Color.alpha(surface) == 255;
        syncIcons();
    }

    private void syncIcons() {
        if (closed) return;
        appearancePending = !decor.isAttachedToWindow();
        if (explicitLight != null) light(explicitLight, false);
        else if (surfaceLight != null && (edgeEnabled || Color.alpha(statusColor) == 0)) light(surfaceLight, false);
        else if (initialLight != null) light(initialLight, false);
        if (surfaceLight == null) return;
        // Only screen.show owns the background behind both navigation modes. Keep
        // system contrast protection for arbitrary hand-built or translucent roots.
        if (controlledContrast && Build.VERSION.SDK_INT >= 29)
            window.setNavigationBarContrastEnforced(!edgeEnabled && initialContrast);
        if (edgeEnabled || Color.alpha(navigationColor) == 0) light(surfaceLight, true);
        else if (initialLightNavigation != null) light(initialLightNavigation, true);
    }

    private void track(View view, WindowPadding.Options options, boolean explicit) {
        main();
        if (closed || view.isAttachedToWindow() && view.getRootView() != decor)
            throw new IllegalArgumentException("window 只能适配当前页面控件");
        targets.removeIf(target -> target.view.get() == null);
        Target existing = null;
        for (var target : targets) if (target.view.get() == view) existing = target;
        if (existing == null) targets.add(new Target(view, options));
        else if (explicit) existing.options = options;
        dirty = true;
        decor.requestApplyInsets();
        decor.invalidate();
    }

    private boolean beforeDraw() {
        if (closed) return true;
        if (appearancePending && decor.isAttachedToWindow()) syncIcons();
        if (targets.isEmpty()) return true;
        var insets = decor.getRootWindowInsets();
        if (!dirty && java.util.Objects.equals(last, insets)) {
            deferred = false;
            return true;
        }
        dirty = false;
        last = insets;
        View content = shell != null && shell.getRootView() == decor ? shell : decor.findViewById(android.R.id.content);
        if (content == null) return true;
        // A full-size screen.show shell includes any offsets applied inside the
        // AppCompat content frame. Never infer offsets from a wrap_content widget.
        content.getLocationInWindow(position);
        var offset = WindowPadding.consumed(decor.getWidth(), decor.getHeight(), position[0], position[1],
                content.getWidth(), content.getHeight());
        var safe = current();
        boolean changed = false;
        try {
            for (var target : targets) {
                View view = target.view.get();
                if (view == null || !view.isAttachedToWindow() || view.getRootView() != decor) continue;
                requested.put(view, safe.bars.remaining(target.options, safe.ime, offset));
            }
            for (var target : targets) {
                View view = target.view.get();
                var desired = requested.get(view);
                if (desired == null) continue;
                var inherited = WindowPadding.NONE;
                for (var parent = view.getParent(); parent instanceof View ancestor; parent = ancestor.getParent()) {
                    var prior = requested.get(ancestor);
                    if (prior != null) inherited = inherited.max(prior);
                }
                changed |= target.apply(view, desired.remaining(WindowPadding.Options.ALL, 0, inherited));
            }
        } finally {
            requested.clear();
        }
        // At most one deferred draw, even if a custom widget rewrites its padding on layout.
        deferred = changed && !deferred;
        return !deferred;
    }

    private static final class Target {
        final WeakReference<View> view;
        WindowPadding.Options options;
        WindowPadding base = WindowPadding.NONE, added = WindowPadding.NONE;

        Target(View view, WindowPadding.Options options) {
            this.view = new WeakReference<>(view);
            this.options = options;
        }

        boolean apply(View v, WindowPadding next) {
            boolean relative = v.isPaddingRelative();
            boolean rtl = relative && v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            var actual = new WindowPadding(relative ? v.getPaddingStart() : v.getPaddingLeft(), v.getPaddingTop(),
                    relative ? v.getPaddingEnd() : v.getPaddingRight(), v.getPaddingBottom());
            base = base.observe(actual, added);
            added = next.logical(rtl);
            var result = base.plus(added);
            if (result.equals(actual)) return false;
            if (relative) v.setPaddingRelative(result.left(), result.top(), result.right(), result.bottom());
            else v.setPadding(result.left(), result.top(), result.right(), result.bottom());
            return true;
        }
    }

    @Override public void close() {
        main();
        if (closed) return;
        closed = true;
        owner = null;
        var observer = decor.getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnGlobalLayoutListener(layout);
            observer.removeOnPreDrawListener(draw);
        }
        for (var target : targets) {
            View view = target.view.get();
            if (view != null) target.apply(view, WindowPadding.NONE);
        }
        targets.clear();
        if (keepChanged) keep(initialKeepOn);
        if (initialLight != null) light(initialLight, false);
        if (initialLightNavigation != null) light(initialLightNavigation, true);
        if (controlledContrast && Build.VERSION.SDK_INT >= 29)
            window.setNavigationBarContrastEnforced(initialContrast);
        if (shell != null && (softInput & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST) == 0)
            window.setSoftInputMode(softInput);
        shell = null;
        edge(false);
    }
}
