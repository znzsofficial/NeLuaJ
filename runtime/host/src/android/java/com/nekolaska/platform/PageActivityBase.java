package com.nekolaska.platform;

import com.nekolaska.ui.PageBack;

/** Lite and multi-profile runners must load before the project's profile is known. */
public abstract class PageActivityBase extends android.app.Activity implements PageBack.Host {
    private PageBack back;

    @Override public final Runnable installPageBack(PageBack callback) {
        Runnable detach = android.os.Build.VERSION.SDK_INT >= 33
                ? Api33.install(this, () -> callback.dispatch(this::defaultBack)) : null;
        back = callback;
        return () -> {
            back = null;
            if (detach != null) detach.run();
        };
    }

    @SuppressWarnings("deprecation")
    private void defaultBack() { super.onBackPressed(); }

    @Override public void onBackPressed() {
        if (back == null) defaultBack();
        else back.dispatch(this::defaultBack);
    }

    @android.annotation.TargetApi(33)
    private static final class Api33 {
        static Runnable install(android.app.Activity activity, Runnable action) {
            android.window.OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback = action::run;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }

    protected final boolean manifestOwnsTheme() { return false; }
    protected abstract Object retainPageState();
    protected final Object retainedPageState() { return getLastNonConfigurationInstance(); }
    @Override public final Object onRetainNonConfigurationInstance() { return retainPageState(); }
}
