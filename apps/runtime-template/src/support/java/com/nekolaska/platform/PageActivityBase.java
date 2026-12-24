package com.nekolaska.platform;

import com.nekolaska.ui.PageBack;

/** Both packaged support profiles receive their own AppCompat theme before onCreate. */
public abstract class PageActivityBase extends androidx.appcompat.app.AppCompatActivity implements PageBack.Host {
    @Override public final Runnable installPageBack(PageBack callback) {
        return SupportPageBack.install(this, callback);
    }

    protected final boolean manifestOwnsTheme() { return true; }
    protected abstract Object retainPageState();
    protected final Object retainedPageState() { return getLastCustomNonConfigurationInstance(); }
    @Override public final Object onRetainCustomNonConfigurationInstance() { return retainPageState(); }
}
