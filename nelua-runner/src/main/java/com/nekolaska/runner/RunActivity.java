package com.nekolaska.runner;

import android.os.Bundle;
import android.os.ResultReceiver;
import com.nekolaska.language.RunSnapshot;
import java.util.Map;
import java.util.UUID;
import com.nekolaska.ui.LuaScreenActivity;
import java.io.*;
import java.util.concurrent.Callable;

/** One explicit IDE snapshot per run. Embedded Debug shares IDE permissions. */
public final class RunActivity extends LuaScreenActivity {
    private static final String PROCESS = UUID.randomUUID().toString();
    private ResultReceiver result;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        result = getIntent().getParcelableExtra("reply");
        if (result == null) finish();
        else if (state != null && !PROCESS.equals(state.getString("runnerProcess")))
            error(new IOException("Runner session expired. Run again from the IDE."));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("runnerProcess", PROCESS);
    }

    @Override protected Callable<Map<String,byte[]>> snapshot() {
        var uri = getIntent().getData();
        var resolver = getContentResolver();
        return () -> {
            if (uri == null || !"content".equals(uri.getScheme()) ||
                    !"github.znzsofficial.neluaj.fileprovider".equals(uri.getAuthority()) ||
                    uri.getPath() == null || !uri.getPath().matches("/cache/nelua-runs/run-[A-Za-z0-9_-]+[.]nlr"))
                throw new IOException("Expected IDE snapshot");
            try (InputStream input = resolver.openInputStream(uri)) {
                if (input == null) throw new IOException("Snapshot unavailable");
                return RunSnapshot.read(new BufferedInputStream(input));
            }
        };
    }

    @Override protected void error(Throwable problem) {
        runOnUiThread(() -> {
            if (result == null || isDestroyed()) return;
            String message = problem.getMessage();
            if (message == null) message = problem.getClass().getSimpleName();
            Bundle data = new Bundle();
            data.putString("error", message.substring(0, Math.min(message.length(), 2048)));
            result.send(1, data);
            result = null;
            finish();
        });
    }

    @Override protected void onDestroy() {
        if (result != null && !isChangingConfigurations()) result.send(0, null);
        result = null;
        super.onDestroy();
    }
}
