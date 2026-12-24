package com.nekolaska.runner;

import android.os.Bundle;
import android.os.ResultReceiver;
import com.nekolaska.host.PageOutput;
import com.nekolaska.compiler.PhoneBuild;
import com.nekolaska.apk.AndroidResources;
import com.nekolaska.config.ProjectConfig;
import dalvik.system.InMemoryDexClassLoader;
import java.nio.ByteBuffer;
import com.nekolaska.language.RunDiagnostic;
import com.nekolaska.language.RunSnapshot;
import java.util.Map;
import java.util.UUID;
import com.nekolaska.ui.PageController;
import com.nekolaska.layout.RuntimeProfile;
import android.app.Activity;
import java.io.*;

/** One explicit IDE snapshot per run. Embedded Debug shares IDE permissions. */
public final class RunPage extends PageController {
    @Override protected ResourceFactory resourceFactory() { return RunnerResources::open; }

    public RunPage(Activity activity, RuntimeProfile profile, Class<? extends Activity> childTarget) {
        super(activity, profile != null, profile, childTarget, false);
    }

    private static final String PROCESS = UUID.randomUUID().toString();
    private ResultReceiver result;
    private PageOutput output;
    private RunBench bench;

    @Override public void onCreate(Bundle state, Object retainedState) {
        bench = RunBench.start(activity);
        super.onCreate(state, retainedState);
        if (bench != null) bench.watchContent(activity);
        result = activity.getIntent().getParcelableExtra("reply");
        if (result == null) activity.finish();
        else if (state != null && !PROCESS.equals(state.getString("runnerProcess")))
            error(new IOException("Runner session expired. Run again from the IDE."));
        else if (activity.getIntent().getBooleanExtra("nelua.output", false)) {
            // A configuration change must never grant another transmission budget.
            if (retainedState != null) output = retainedOutput(retainedState);
            else if (state == null) output = channel(result);
        }
    }

    private static PageOutput channel(ResultReceiver receiver) {
        return PageOutput.structured(event -> {
            Bundle data = new Bundle();
            if (event.module() != null)
                RunDiagnostic.at(event.text(), event.module(), event.line()).write(data::putString);
            else data.putString("nelua.output", event.text());
            receiver.send(2, data);
        }, problem -> {
            Bundle data = new Bundle();
            RunDiagnostic.from(problem).write(data::putString);
            receiver.send(3, data); // Non-terminal callback failure. The page may continue.
        });
    }

    @Override protected PageOutput outputToRetain() { return output; }

    @Override protected void onReady(Object[] values) {
        if (result == null || activity.isDestroyed() || activity.isChangingConfigurations()) return;
        super.onReady(values);
        if (bench != null) bench.event("run_ready", "");
        if (output == null || activity.isFinishing()) return;
        Bundle data = new Bundle();
        data.putString("nelua.stage", "ready");
        try { result.send(2, data); }
        catch (RuntimeException disconnected) {
            android.util.Log.w("NeLuaScreen", "Runner status delivery failed", disconnected);
        }
    }

    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("runnerProcess", PROCESS);
    }

    @Override protected String storageScope() {
        return activity.getIntent().getStringExtra("nelua.storageScope");
    }

    @Override protected SnapshotSource snapshot() {
        var app = activity.getApplication();
        var uri = activity.getIntent().getData();
        var resolver = activity.getContentResolver();
        String contract = activity.getIntent().getStringExtra(RunSnapshot.CONTRACT_KEY);
        String apk = activity.getApplicationInfo().sourceDir;
        PageOutput channel = output;
        RunBench trace = bench;
        return cancelled -> {
            if (trace != null) trace.event("run_input", "");
            if (uri == null || !"content".equals(uri.getScheme()))
                throw new IOException("Expected IDE snapshot");
            RunSnapshot.checkInput(contract, uri.getAuthority(), uri.getPath());
            try (java.util.zip.ZipFile host = new java.util.zip.ZipFile(apk)) {
                RunSnapshot.checkRuntime(host);
            }
            Map<String,byte[]> sources;
            long read = trace == null ? 0 : RunBench.now();
            try (InputStream input = resolver.openInputStream(uri)) {
                if (input == null) throw new IOException("Snapshot unavailable");
                sources = RunSnapshot.read(new BufferedInputStream(input));
            }
            if (trace != null) trace.event("run_read", " readNs=" + (RunBench.now() - read) + " files=" + sources.size());
            // Both protocols carry text. Close the provider before compiling on the host IO queue.
            if (!RunSnapshot.DIRECT_CONTRACT.equals(contract))
                return EditorSnapshot.sources(sources).withOutput(channel);
            var json = sources.get("nelua.json");
            var config = json == null ? null : ProjectConfig.parse(json);
            if (config != null) {
                config.checkFiles(sources::containsKey);
                config.checkLibraries(sources.keySet().stream().anyMatch(RunSnapshot::library));
            }
            var selection = config == null ? com.nekolaska.config.ModuleSelection.VM : config.selection;
            long build = trace == null ? 0 : RunBench.now();
            var image = PhoneBuild.compileLinked(app.getNoBackupFilesDir(), sources, selection,
                    config != null && config.trustedJava, cancelled, config == null ? null : config.packageName,
                    files -> {
                        if (trace != null) trace.resources = files.size();
                        if (files.isEmpty()) return null;
                        if (android.os.Build.VERSION.SDK_INT < 30) {
                            if (channel != null) channel.buildReport("Android 资源预览需要 API 30 或更高版本，请用独立 APK 验证");
                            return null;
                        }
                        long link = trace == null ? 0 : RunBench.now();
                        var preview = AndroidResources.preview(config == null ? "nelua.preview" : config.packageName,
                                files, () -> {
                                    if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
                                });
                        if (trace != null) trace.previewNs = RunBench.now() - link;
                        return new PhoneBuild.Symbols(preview.getLinked().getSymbols(),
                                preview.getLinked().getStyleables(), preview.getBytes());
                    });
            if (trace != null) trace.built(RunBench.now() - build, image);
            if (config != null) image.android().manifest().check(config.minSdk, config.permissions);
            if (channel != null && !image.report().isEmpty()) channel.buildReport(image.report());
            ClassLoader loader = null;
            long load = trace == null ? 0 : RunBench.now();
            if (image.dex() != null) {
                try {
                    loader = new InMemoryDexClassLoader(ByteBuffer.wrap(image.dex()), app.getClassLoader());
                } catch (LinkageError failure) {
                    throw new IOException("无法装载本次编译的 DEX", failure);
                }
            }
            if (trace != null) trace.event("run_loader", loader == null ? " dexBytes=0" :
                    " loaderNs=" + (RunBench.now() - load) + " dexBytes=" + image.dex().length);
            return EditorSnapshot.compiled(image.assets(), loader, image.android().preview()).withOutput(channel);
        };
    }

    @Override protected void error(Throwable problem) {
        if (bench != null) bench.event("run_error", "");
        activity.runOnUiThread(() -> {
            if (result == null || activity.isDestroyed() || activity.isChangingConfigurations()) return;
            Bundle data = new Bundle();
            RunDiagnostic.from(problem).write(data::putString);
            try { complete(1, data); }
            finally { activity.finish(); }
        });
    }

    private void complete(int code, Bundle data) {
        ResultReceiver target = result;
        result = null;
        if (output != null) output.close();
        if (target != null) {
            try { target.send(code, data); }
            catch (RuntimeException disconnected) {
                android.util.Log.w("NeLuaScreen", "Runner result delivery failed", disconnected);
            }
        }
    }

    @Override public void onDestroy() {
        try {
            if (activity.isChangingConfigurations()) result = null;
            else complete(0, null);
        } finally { super.onDestroy(); }
    }
}
