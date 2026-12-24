package com.nekolaska.platform;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.OnBackPressedDispatcher;
import com.nekolaska.ui.PageBack;

/** Embedded and standalone support hosts share the same dispatcher chain. */
public final class SupportPageBack {
    private SupportPageBack() {}

    public static Runnable install(ComponentActivity activity, PageBack back) {
        OnBackPressedDispatcher dispatcher = activity.getOnBackPressedDispatcher();
        OnBackPressedCallback callback = new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                back.dispatch(() -> {
                    setEnabled(false);
                    try { dispatcher.onBackPressed(); }
                    finally { setEnabled(true); }
                });
            }
        };
        dispatcher.addCallback(callback);
        return callback::remove;
    }
}
