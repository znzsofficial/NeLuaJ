package com.nekolaska.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import com.nekolaska.layout.RuntimeProfile;
import org.luajvm.bind.Coercion;
import org.luajvm.core.*;

import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** One synchronous page. The toolbar belongs to its content, never to a shared ActionBar. */
final class PageEnvironment implements AutoCloseable {
    private final Activity activity;
    private final LuaUi ui;
    private final RuntimeProfile profile;
    private final boolean child;
    private final PageWindow window;
    private final Runnable navigate;
    private final Predicate<MenuItem> select;
    private ToolbarMenu menu;
    private View toolbar;
    private boolean closed;

    PageEnvironment(Activity activity, LuaUi ui, RuntimeProfile profile, boolean child, WindowPadding.EdgePolicy edgePolicy,
                    Runnable navigate, Predicate<MenuItem> select) {
        this.activity = activity;
        this.ui = ui;
        this.profile = profile;
        this.child = child;
        this.navigate = navigate;
        this.select = select;
        window = new PageWindow(activity, edgePolicy);
    }

    void install(Globals g) {
        window.install(g);
        var screen = new LuaTable(g);
        bind(screen, "show", 1, 3, args -> show(g, ScreenOptions.read(args,
                activity.getTitle() == null ? "" : activity.getTitle().toString(), child)));
        bind(screen, "toolbar", 0, 0, args -> toolbarValue(g));
        bind(screen, "title", 1, 1, args -> {
            title(args.arg1().checkJavaString());
            return LuaValue.NONE;
        });
        g.set("screen", screen);
        var theme = new LuaTable(g);
        bind(theme, "isDark", 0, 0, args -> LuaValue.valueOf(ui.night()));
        bind(theme, "color", 1, 1, args -> LuaValue.valueOf(ui.themeColor(args.arg1().checkJavaString())));
        g.set("theme", theme);
    }

    private void bind(LuaTable table, String name, int min, int max, Function<Varargs, Varargs> body) {
        table.set(name, new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (closed) throw new LuaError("页面已关闭");
                ui.requireOwner();
                if (args.narg() < min || args.narg() > max) throw new LuaError(name + " 参数数量错误");
                try {
                    return body.apply(args);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    throw new LuaError(name + ": " + e.getMessage(), e);
                }
            }
        });
    }

    private Varargs show(Globals g, ScreenOptions options) {
        var views = new LuaTable(g);
        var shell = new LinearLayout(activity);
        shell.setOrientation(LinearLayout.VERTICAL);
        int surface = ui.themeColor("surface");
        shell.setBackgroundColor(surface);
        View bar = options.toolbar() ? createToolbar(options.back()) : null;
        if (bar != null) shell.addView(bar, -1, -2);
        View content = ui.loadlayout(options.layout(), views);
        // Install before exposing the bar so an explicit Lua listener always wins.
        if (bar != null) menu = bindMenu(bar, item -> !closed && select.test(item));
        shell.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        toolbar = bar;
        title(options.title());
        activity.setContentView(shell);
        window.attach(shell, surface);
        return Varargs.of(views, toolbarValue(g));
    }

    private LuaValue toolbarValue(Globals g) {
        return toolbar == null ? LuaValue.NIL : Coercion.toLua(g, toolbar);
    }

    private void title(String title) {
        if (toolbar != null) set(toolbar, "setTitle", CharSequence.class, title);
        activity.setTitle(title);
    }

    // Only resolve optional classes from the host. Lite must load without AppCompat or Material.
    private View createToolbar(boolean back) {
        String name = switch (profile) {
            case LITE -> "android.widget.Toolbar";
            case ANDROIDX -> "androidx.appcompat.widget.Toolbar";
            case MATERIAL -> "com.google.android.material.appbar.MaterialToolbar";
        };
        View bar;
        try {
            bar = Class.forName(name, false, PageEnvironment.class.getClassLoader())
                    .asSubclass(View.class).getConstructor(Context.class).newInstance(activity);
        } catch (ReflectiveOperationException e) {
            throw new LuaError("无法创建 " + name, e);
        }
        int foreground = ui.themeColor("onSurface");
        bar.setMinimumHeight(Math.round((profile == RuntimeProfile.MATERIAL ? 64 : 56)
                * activity.getResources().getDisplayMetrics().density));
        bar.setBackgroundColor(ui.themeColor("surface"));
        set(bar, "setTitleTextColor", int.class, foreground);
        if (back) {
            var attrs = activity.obtainStyledAttributes(new int[]{android.R.attr.homeAsUpIndicator});
            Drawable icon;
            try {
                icon = attrs.getDrawable(0);
            } finally {
                attrs.recycle();
            }
            if (icon == null) icon = activity.getDrawable(android.R.drawable.ic_menu_revert);
            icon = icon.mutate();
            icon.setTint(foreground);
            set(bar, "setNavigationIcon", Drawable.class, icon);
            set(bar, "setNavigationContentDescription", CharSequence.class, activity.getText(android.R.string.cancel));
            set(bar, "setNavigationOnClickListener", View.OnClickListener.class,
                    (View.OnClickListener) v -> { if (!closed) navigate.run(); });
        }
        return bar;
    }

    interface ToolbarMenu extends Supplier<Menu> {}

    ToolbarMenu toolbarMenu() { return menu; }

    private static ToolbarMenu bindMenu(View bar, Predicate<MenuItem> listener) {
        if (bar instanceof android.widget.Toolbar platform) {
            platform.setOnMenuItemClickListener(listener::test);
            return platform::getMenu;
        }
        try {
            return Class.forName("com.nekolaska.ui.SupportToolbarMenu").asSubclass(ToolbarMenu.class)
                    .getDeclaredConstructor(View.class, Predicate.class).newInstance(bar, listener);
        } catch (ReflectiveOperationException failure) {
            throw new LuaError("工具栏菜单绑定失败", failure);
        }
    }

    private static void set(View bar, String method, Class<?> type, Object value) {
        try {
            bar.getClass().getMethod(method, type).invoke(bar, value);
        } catch (ReflectiveOperationException e) {
            throw new LuaError("Toolbar." + method + " 调用失败", e);
        }
    }

    @Override public void close() {
        closed = true;
        menu = null;
        toolbar = null;
        window.close();
    }
}
