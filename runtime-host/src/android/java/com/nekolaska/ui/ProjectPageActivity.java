package com.nekolaska.ui;

import android.content.Intent;

/** Internal route target. Only the parent can select a configured entry. */
public final class ProjectPageActivity extends LuaScreenActivity {
    static final int FAILED = RESULT_FIRST_USER;

    @Override protected String module() { return getIntent().getStringExtra("module"); }

    @Override protected void error(Throwable problem) {
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            String message = problem.getMessage();
            if (message == null) message = problem.getClass().getSimpleName();
            Intent result = new Intent().putExtra("error", message.substring(0, Math.min(2048, message.length())));
            setResult(FAILED, result);
            finish();
        });
    }
}
