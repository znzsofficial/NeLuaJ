package com.nekolaska.ui;

import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import androidx.appcompat.widget.Toolbar;
import java.util.function.Predicate;

/** Also accepts MaterialToolbar, which extends the AppCompat toolbar. */
final class SupportToolbarMenu implements PageEnvironment.ToolbarMenu {
    private final Toolbar bar;

    SupportToolbarMenu(View view, Predicate<MenuItem> listener) {
        bar = (Toolbar) view;
        bar.setOnMenuItemClickListener(listener::test);
    }

    @Override public Menu get() { return bar.getMenu(); }
}
