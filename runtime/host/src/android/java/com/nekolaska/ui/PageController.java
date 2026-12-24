package com.nekolaska.ui;

import android.content.pm.ActivityInfo;
import android.app.Activity;
import android.content.Context;
import android.util.AttributeSet;
import android.view.InflateException;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import static android.app.Activity.RESULT_OK;
import com.nekolaska.layout.RuntimeProfile;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;
import com.nekolaska.async.TaskScope;
import com.nekolaska.config.ProjectConfig;
import com.nekolaska.host.ExternalRequest;
import com.nekolaska.host.PageOutput;
import java.util.HashMap;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.http.HttpRequests;
import com.nekolaska.files.AppFiles;
import org.luajvm.bind.Coercion;

import java.util.Collections;
import java.util.Map;
import com.nekolaska.ui.PageRequests.ChildResult;
import com.nekolaska.ui.PageRequests.Kind;

/** One Lua state per Activity. Only host-defined routes and scalar payloads cross screens. */
public class PageController implements LuaTaskHost.Operations {
    protected final Activity activity;
    private final boolean manifestTheme;
    private final RuntimeProfile expected;
    private final Class<? extends Activity> childTarget;
    private final boolean childPage;

    public PageController(Activity activity, boolean manifestTheme, RuntimeProfile expected,
                          Class<? extends Activity> childTarget, boolean childPage) {
        this.activity = activity;
        this.manifestTheme = manifestTheme;
        this.expected = expected;
        this.childTarget = childTarget;
        this.childPage = childPage;
    }

    private record Retained(PageRequests.Retention requests, PageOutput output, String image) {}
    private String restoredImage;

    protected PageOutput outputToRetain() { return null; }

    public final Object retained() {
        String image = session.loading == null ? restoredImage : session.loading.retainedImage();
        return new Retained(requests.retain(), outputToRetain(), image);
    }

    protected static PageOutput retainedOutput(Object state) {
        return state instanceof Retained saved ? saved.output() : null;
    }

    private static final String VALUE = "com.nekolaska.ui.value";
    private static final String REASON = "nelua.childReason";
    private static final String NEXT = "nelua.nextChild", PENDING = "nelua.pendingChild";
    private final PageRequests<LuaTaskHost.Reply> requests = new PageRequests<>(LuaTaskHost.Reply::isActive);
    private final ExternalRequest<Intent> external = new ExternalRequest<>(Intent.class, Intent::new);
    private LuaUi ui;
    private PageDocuments documents;
    private LuaHost app;
    private LuaProject project;
    private int depth;
    private final PageSession session = new PageSession(this::report);
    private PageBack back;
    private final PageMenu<Menu, MenuItem> menus = new PageMenu<>(this::interactivePage,
            session::createOptionsMenu, session::optionsItemSelected);
    private Map<String, Class<? extends LuaScreenActivity>> targets;
    private Object input;

    /** In-process only. The caller chooses the format explicitly, never by inspecting asset names. */
    protected static final class EditorSnapshot {
        final Map<String,byte[]> files;
        final boolean compiled;
        final PageOutput output;

        final ClassLoader generated;
        final byte[] resourceApk;
        private EditorSnapshot(Map<String,byte[]> files, boolean compiled, PageOutput output, ClassLoader generated) {
            this(files, compiled, output, generated, null);
        }
        private EditorSnapshot(Map<String,byte[]> files, boolean compiled, PageOutput output, ClassLoader generated,
                               byte[] resourceApk) {
            this.generated = generated;
            this.resourceApk = resourceApk;
            this.files = files;
            this.compiled = compiled;
            this.output = output;
        }

        public static EditorSnapshot sources(Map<String,byte[]> files) { return new EditorSnapshot(files, false, null, null); }
        /** Only freshly compiled output of the local host. Never pass bytes received via IPC. */
        public static EditorSnapshot compiled(Map<String,byte[]> files, ClassLoader generated) {
            return new EditorSnapshot(files, true, null, generated);
        }
        public static EditorSnapshot compiled(Map<String,byte[]> files, ClassLoader generated, byte[] resourceApk) {
            return new EditorSnapshot(files, true, null, generated, resourceApk);
        }
        public EditorSnapshot withOutput(PageOutput output) {
            return new EditorSnapshot(files, compiled, output, generated, resourceApk);
        }
    }

    /** Runner-only extension. The application image owns the provider, each Activity owns its detach hook. */
    public interface NativeResources extends AutoCloseable {
        Runnable attach(Activity activity);
        @Override void close();
    }
    protected interface ResourceFactory {
        NativeResources open(byte[] apk) throws java.io.IOException;
    }
    protected ResourceFactory resourceFactory() { return null; }

    protected interface SnapshotSource {
        EditorSnapshot compile(java.util.function.BooleanSupplier cancelled) throws Exception;
    }
    protected SnapshotSource snapshot() { return null; }
    protected String storageScope() { return null; }
    protected String module() { return "main"; }
    protected boolean trustedJava() { return false; }
    protected Map<String,String> endpoints() { return Collections.emptyMap(); }
    protected Map<String,Class<? extends LuaScreenActivity>> routes() { return Collections.emptyMap(); }

    public void onCreate(Bundle state, Object retained) {
        app = LuaHost.of(activity.getApplication());
        ui = new LuaUi(activity, this::report);
        documents = new PageDocuments(activity.getApplication().getContentResolver());
        if (retained instanceof Retained previous) {
            requests.restore(previous.requests());
            restoredImage = previous.image();
        } else if (state != null) {
            Intent saved = state.getParcelable(VALUE);
            requests.restore(state.getInt(NEXT), state.getInt(PENDING, -1),
                    saved == null ? null : ChildResult.saved(payload(saved), saved.getStringExtra(REASON)));
        }
        targets = routes();
        if (childPage) depth = activity.getIntent().getIntExtra("depth", 0);
        // Never unpack extras supplied to the exported launcher.
        if (activity.getCallingActivity() != null && activity.getPackageName().equals(activity.getCallingActivity().getPackageName()))
            input = payload(activity.getIntent());
    }

    /** Activity's private inflater callback runs after the ordinary view factories. Avoid
     * publishing a session DEX loader to Android or AppCompat's process-wide constructor caches. */
    public final View createProjectView(String name, Context context, AttributeSet attrs) {
        if (project == null || project.session == null || session.closed() || !project.trustedJava) return null;
        try {
            return NativeWidget.inflate(project.classes, name, View.class, Context.class, context, AttributeSet.class, attrs);
        } catch (IllegalArgumentException failure) {
            throw new InflateException(attrs.getPositionDescription() + " 无法创建工程控件 " + name, failure);
        }
    }

    public void onSaveInstanceState(Bundle state) {
        requests.paused();
        var snapshot = requests.snapshot();
        state.putInt(NEXT, snapshot.next());
        state.putInt(PENDING, snapshot.child());
        ChildResult restored = snapshot.outcome();
        state.remove(VALUE);
        if (restored != null) {
            Intent saved = put(new Intent(), restored.value());
            if (restored.reason() != null) saved.putExtra(REASON, restored.reason());
            state.putParcelable(VALUE, saved);
        }
    }

    public void onResume() {
        if (activity.isFinishing() || session.closed()) return;
        requests.resumed();
        resumePage();
        if (activity.isFinishing() || activity.isDestroyed()) return;
        requests.drain(ui::post);
        if (session.loading != null) return;
        String entry = childPage ? activity.getIntent().getStringExtra("module") : module();
        String image = childPage ? activity.getIntent().getStringExtra("session") : restoredImage;
        try {
            session.loading = app.prepare(snapshot(), resourceFactory(), storageScope(), image, loaded -> ui.post(() -> {
                if (session.closed() || activity.isFinishing() || activity.isDestroyed()) return;
                try { startPage(entry, loaded); }
                catch (RuntimeException | LinkageError | StackOverflowError failure) { startupFailed(failure); }
            }), failure -> ui.post(() -> startupFailed(failure)));
        } catch (RuntimeException failure) { startupFailed(failure); }
    }

    private void startupFailed(Throwable failure) {
        if (session.closed() || activity.isFinishing() || activity.isDestroyed() || activity.isChangingConfigurations()) return;
        try {
            if (childPage) ProjectPageActivity.failed(activity, failure);
            else error(failure);
        }
        finally { closePage(false); }
    }

    private void startPage(String entry, LuaProject loaded) {
        if (childPage && (depth < 1 || depth > 16 ||
                entry == null || !loaded.pages.containsValue(entry)))
            throw new IllegalStateException("Page route expired");
        if (expected != null && expected != loaded.profile)
            throw new IllegalStateException("运行快照与页面宿主档位不一致，请重新运行");
        project = loaded;
        if (loaded.nativeResources != null) session.detachResources = loaded.nativeResources.attach(activity);
        // Embedded and packaged support profiles already have their theme before onCreate.
        // A separately installed platform companion still discovers it after reading the snapshot.
        String themeName = loaded.profile.themeName();
        if (!manifestTheme && themeName != null) {
            int theme = activity.getResources().getIdentifier(themeName, "style", activity.getPackageName());
            if (theme == 0) throw new IllegalStateException("Runtime 缺少主题 " + themeName);
            activity.setTheme(theme);
        }
        if (loaded.appName != null) activity.setTitle(loaded.appName);
        int orientation = switch (loaded.orientation) {
            case "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            case "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
            default -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        };
        if (orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED && activity.getRequestedOrientation() != orientation)
            activity.setRequestedOrientation(orientation);
        var values = com.nekolaska.layout.LayoutConfiguration.capture(
                activity.getResources().getConfiguration(), loaded.resources);
        ui.assets(loaded.text, values, documents, loaded.imageCache);
        boolean javaEnabled = trustedJava() || loaded.trustedJava;
        ui.nativeAccess(javaEnabled, loaded.classes);
        java.util.function.Consumer<org.luajvm.core.Globals> configure = g -> {
            // Android 14+ asks the listener for its default haptic feedback policy
            // after a consumed long click. Never route that query to the Lua handler.
            if (loaded.synchronousUi) {
                if (loaded.trustedJava) {
                    ui.synchronousAccess(g);
                    session.environment = new PageEnvironment(activity, ui, loaded.profile,
                            childPage, loaded.edgePolicy, this::navigateUp, menus::selectToolbarItem);
                    session.environment.install(g);
                    external.install(g);
                }
                com.nekolaska.runtime.PageJavaContext.current().registerDefaults(
                        android.view.View.OnLongClickListener.class, view -> false);
            }
            if (loaded.output != null) PageOutput.install(g, loaded.output);
            g.set("ui", Coercion.toLua(g, ui));
            LuaResources.install(g, values.catalog, values.locale, ui::night);
            if (javaEnabled) loaded.classes.install(g);
        };
        Map<String,String> urls = new HashMap<>(loaded.endpoints);
        urls.putAll(endpoints());
        session.http = new HttpRequests(urls);
        // Match store's host-supplied workspace identity. A package name alone
        // must never let an imported project open another project's data.
        String fileScope = loaded.storage == null ? "standalone" : loaded.storage.preferences;
        java.io.File privateRoot = activity.getNoBackupFilesDir();
        if (fileScope != null && privateRoot != null)
            session.files = new AppFiles(new java.io.File(privateRoot, "appfile-" + fileScope));
        session.workers = loaded.runtime.newWorkers(1, 8,
                failure -> Log.e("NeLuaScreen", "Worker cleanup failed", failure));
        if (loaded.synchronousUi) {
            session.owner = loaded.runtime.newSynchronousPage(this::report, configure);
            session.owner.enableRequests(this, action -> ui.post(() ->
                    requests.whenResumed(() -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) action.run();
                    })), this::report);
            session.owner.startModule(entry);
            if (interactivePage()) resumePage();
            ui.post(() -> { if (!activity.isFinishing()) onReady(null); });
            return;
        }
        session.page = loaded.runtime.newPage(3, 8, this::report, configure, this);
        session.page.startModule(entry, 10000, result -> {
            if (result.status != TaskScope.Status.SUCCESS)
                ui.post(() -> startupFailed(result.error != null ? result.error : new IllegalStateException(result.status.name())));
            else ui.post(() -> { if (!activity.isFinishing()) onReady(result.value); });
        });
    }

    private boolean interactivePage() {
        return requests.interactive() && !session.closed() && !activity.isFinishing()
                && !activity.isDestroyed() && !activity.isChangingConfigurations();
    }

    private void resumePage() {
        session.resume();
        if (back == null && interactivePage() && activity instanceof PageBack.Host host
                && session.hasBackHandler()) {
            back = new PageBack(host, this::interactivePage, session::backPressed);
        }
        if (interactivePage() && session.hasMenuHandler()) {
            menus.resume(session.environment.toolbarMenu(), activity::invalidateOptionsMenu);
        }
    }

    private void navigateUp() {
        if (!interactivePage()) return;
        if (back != null) back.dispatch(activity::finish);
        else activity.finish();
    }

    public boolean onCreateOptionsMenu(Menu menu) {
        return menus.createActivityMenu(menu) && menu.hasVisibleItems();
    }

    public boolean onOptionsItemSelected(MenuItem item) {
        return menus.selectActivityItem(item);
    }

    private void detachBack() {
        if (back != null) back.close();
        back = null;
    }

    public void onPause() {
        detachBack();
        requests.paused();
        session.pause();
    }

    @Override public final Runnable register(String key, Object[] args, LuaTaskHost.Reply reply) {
        switch (key) {
            case "worker":
                return session.workers.registerWorker(args, reply);
            case "http.get":
                if (args.length == 1 && args[0] instanceof String name) return session.http.register(name, reply);
                break;
            case "http.request":
                return session.http.registerRequest(args, reply);
            case "appfile.read": case "appfile.write": case "appfile.readBytes":
            case "appfile.writeBytes": case "appfile.exists": case "appfile.list": case "appfile.delete":
                if (session.files != null) return session.files.register(key, args, reply);
                reply.success(null, "scope");
                return null;
            case "http.cancel":
                if (args.length == 1 && args[0] instanceof String name) {
                    reply.success(session.http.cancel(name));
                    return null;
                }
                break;
            case "page.input":
                if (args.length != 0) break;
                reply.success(input);
                return null;
            case "page.restored":
                if (args.length != 0) break;
                return launch(reply, () -> deliver(reply, requests.consumeRestored()));
            case "page.open":
                if (args.length < 1 || args.length > 2 || !(args[0] instanceof String route)) break;
                Object value = args.length == 2 ? args[1] : null;
                if (!valid(value)) break;
                return launch(reply, () -> open(route, value, reply));
            case "page.external":
                // Only a request frozen by this native page carries a launchable Intent.
                Intent intent = external.payload(args);
                if (intent == null) break;
                return launch(reply, () -> openExternal(intent, reply));
            case "permission.request":
                if (args.length != 1 || !(args[0] instanceof String permission) || permission.isEmpty() ||
                        permission.length() > 128) break;
                return launch(reply, () -> systemRequest(Kind.PERMISSION, permission, reply));
            case "file.read":
                if (args.length == 1 && args[0] instanceof String uri) return documents.text(uri, reply);
                break;
            case "file.pick":
                if (args.length != 1 || !(args[0] instanceof String mime) || !PageRequests.validMime(mime)) break;
                return launch(reply, () -> systemRequest(Kind.DOCUMENT, mime, reply));
            case "file.save":
                if (args.length != 2 || !(args[0] instanceof String name) || !(args[1] instanceof String text)) break;
                DocumentExport export = DocumentExport.prepare(name, text, reply);
                if (export == null) return null;
                if (!documents.reserve(export)) {
                    reply.success(null, "busy");
                    return null;
                }
                Runnable cancel = launch(reply, () -> systemRequest(Kind.EXPORT, name, reply));
                return () -> { cancel.run(); documents.release(export); };
            case "page.finish":
                if (args.length != 1 || !valid(args[0])) break;
                return launch(reply, () -> {
                    activity.setResult(RESULT_OK, put(new Intent(), args[0]));
                    reply.success(true);
                    activity.finish();
                });
            default:
                return app.register(project, key, args, reply);
        }
        reply.success(null, "arguments");
        return null;
    }

    private static boolean valid(Object value) {
        return value == null || value instanceof Long || value instanceof Boolean || value instanceof Double
                || (value instanceof String text && text.length() <= 8192);
    }

    private static Intent put(Intent intent, Object value) {
        if (value instanceof Long n) intent.putExtra(VALUE, n.longValue());
        else if (value instanceof Double d) intent.putExtra(VALUE, d.doubleValue());
        else if (value instanceof Boolean flag) intent.putExtra(VALUE, flag.booleanValue());
        else if (value instanceof String text) intent.putExtra(VALUE, text);
        return intent;
    }

    private static Object payload(Intent intent) {
        if (intent == null || !intent.hasExtra(VALUE)) return null;
        Object value = intent.getExtras().get(VALUE);
        return valid(value) ? value : null;
    }

    private Runnable launch(LuaTaskHost.Reply reply, Runnable action) {
        return requests.post(reply, ui::post, () -> {
            if (!requests.interactive() || activity.isFinishing()) {
                reply.success(null, "busy");
                return;
            }
            try { action.run(); }
            catch (RuntimeException failure) {
                requests.cancel(reply);
                reply.success(null, "unavailable");
            }
        });
    }

    private boolean declared(String name) {
        if (!project.permissions.contains(name)) return false;
        try {
            String[] names = activity.getPackageManager().getPackageInfo(activity.getPackageName(),
                    PackageManager.GET_PERMISSIONS).requestedPermissions;
            return names != null && java.util.Arrays.asList(names).contains(name);
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    private void systemRequest(Kind kind, String arg, LuaTaskHost.Reply reply) {
        if (kind == Kind.PERMISSION) {
            if (!declared(arg) || ProjectConfig.FINE.equals(arg) && !declared(ProjectConfig.COARSE)) {
                reply.success(null, "undeclared");
                return;
            }
            if (android.os.Build.VERSION.SDK_INT < ProjectConfig.permissionApi(arg) ||
                    android.os.Build.VERSION.SDK_INT >= 33 && "android.permission.READ_EXTERNAL_STORAGE".equals(arg)) {
                reply.success(null, "unavailable");
                return;
            }
            if (activity.checkSelfPermission(arg) == PackageManager.PERMISSION_GRANTED) {
                reply.success(true);
                return;
            }
            // Manifest-only grants cannot be acquired with a runtime prompt.
            if (!ProjectConfig.DANGEROUS_PERMISSIONS.contains(arg)) {
                reply.success(null, "unavailable");
                return;
            }
        }
        int code = requests.begin(kind, reply, kind == Kind.PERMISSION ? arg : null);
        if (code < 0) reply.success(null, "busy");
        else if (kind == Kind.PERMISSION) activity.requestPermissions(PageRequests.permissionGroup(arg), code);
        else if (kind == Kind.EXPORT) activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, arg).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION), code);
        else activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(arg)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), code);
    }

    public void onRequestPermissionsResult(int code, String[] names, int[] grants) {
        if (activity.isFinishing() || activity.isDestroyed() || !requests.matches(Kind.PERMISSION, code)) return;
        var decision = requests.decision(names, grants, PackageManager.PERMISSION_GRANTED);
        requests.arrive(Kind.PERMISSION, code, null, reply -> {
            switch (decision) {
                case GRANTED -> reply.success(true);
                case DENIED -> reply.success(false, "denied");
                case CANCELLED -> reply.success(null, "cancelled");
            }
        });
    }

    private void open(String route, Object value, LuaTaskHost.Reply reply) {
        Class<? extends Activity> target = targets.get(route);
        String child = project.pages.get(route);
        if (target == null && child != null) target = childTarget;
        if (target == null || activity.isFinishing() || depth >= 16) {
            reply.success(null, target == null ? "unknown" : "busy");
            return;
        }
        int code = requests.begin(Kind.CHILD, reply, null);
        if (code < 0) {
            reply.success(null, "busy");
            return;
        }
        Intent intent = put(new Intent(activity, target), value);
        if (target == childTarget) {
            intent.putExtra("module", child);
            intent.putExtra("session", project.session);
            intent.putExtra("depth", depth + 1);
        }
        activity.startActivityForResult(intent, code);
    }

    private void openExternal(Intent intent, LuaTaskHost.Reply reply) {
        // These flags break or redirect the caller's result relationship.
        if ((intent.getFlags() & (Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_FORWARD_RESULT)) != 0) {
            reply.success(null, "arguments");
            return;
        }
        int code = requests.begin(Kind.EXTERNAL, reply, null);
        if (code < 0) reply.success(null, "busy");
        else activity.startActivityForResult(intent, code);
    }

    public void onActivityResult(int request, int result, Intent data) {
        // Android normally delivers before onResume, so paused is still valid.
        // Once the page is leaving, never attach a temporary grant to it.
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (requests.matches(Kind.EXTERNAL, request)) {
            // Treat data as opaque. Never decode an extra, remember a grant or save an
            // external Intent as a child result. A cancelled reply discards data entirely.
            if (result == Activity.RESULT_CANCELED) {
                requests.arrive(Kind.EXTERNAL, request, null, reply -> reply.success(null, "cancelled"));
            } else {
                requests.arrive(Kind.EXTERNAL, request, null,
                        reply -> reply.success(result, null, external.result(data)));
            }
            return;
        }
        boolean exporting = requests.matches(Kind.EXPORT, request);
        if (exporting || requests.matches(Kind.DOCUMENT, request)) {
            // Return a temporary content URI only. Do not persist grants, resolve
            // filesystem paths, inspect arbitrary extras or open the provider here.
            Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
            String selected = uri != null && "content".equals(uri.getScheme()) && uri.getAuthority() != null &&
                    !uri.getAuthority().isEmpty() && uri.toString().length() <= 8192 ? uri.toString() : null;
            requests.arrive(exporting ? Kind.EXPORT : Kind.DOCUMENT, request, null, reply -> {
                if (result != RESULT_OK) reply.success(null, "cancelled");
                else if (exporting && selected != null) documents.write(selected, reply);
                else if (selected != null && documents.access.remember(selected)) reply.success(selected);
                else reply.success(null, "unavailable");
            });
            return;
        }
        if (!requests.matches(Kind.CHILD, request)) return;
        ChildResult outcome = result == RESULT_OK ? ChildResult.success(payload(data))
                : result == ProjectPageActivity.FAILED ? ChildResult.failed() : ChildResult.cancelled();
        String error = result == ProjectPageActivity.FAILED && data != null ? data.getStringExtra("error") : null;
        requests.arrive(Kind.CHILD, request, outcome, waiting -> {
            if (waiting != null) deliver(waiting, outcome);
            if (result == ProjectPageActivity.FAILED)
                report(new IllegalStateException(error == null ? "Page failed" : error));
        });
    }

    private static void deliver(LuaTaskHost.Reply reply, ChildResult outcome) {
        if (outcome != null && outcome.reason() != null) reply.success(null, outcome.reason());
        else reply.success(outcome == null ? null : outcome.value());
    }

    /** An entry returning scalars without a mounted view is useful for IDE smoke tests. */
    protected void onReady(Object[] values) {
        android.view.ViewGroup content = activity.findViewById(android.R.id.content);
        if (content.getChildCount() != 0) return;
        android.widget.TextView output = new android.widget.TextView(activity);
        output.setTextSize(18);
        output.setPadding(40, 80, 40, 40);
        output.setText(values == null || values.length == 0 ? "NeLua" : java.util.Arrays.toString(values));
        activity.setContentView(output);
    }

    /** Only startup failures terminate a Runner or propagate a failed child result. */
    protected void error(Throwable problem) {
        recordFailure(problem);
        // Startup immediately closes the UI queue, so report the failure on main now.
        Toast.makeText(activity, "页面启动失败，请检查工程配置和入口", Toast.LENGTH_SHORT).show();
        activity.finish();
    }

    private void recordFailure(Throwable problem) {
        LuaProject current = project;
        if (current != null && current.output != null) current.output.report(problem);
        Log.e("NeLuaScreen", "Page operation failed", problem);
    }

    private void report(Throwable problem) {
        recordFailure(problem);
        ui.post(() -> Toast.makeText(activity, "操作失败，请重试", Toast.LENGTH_SHORT).show());
    }

    private void closePage(boolean changingConfiguration) {
        detachBack();
        requests.clear();
        session.close(ui, documents, changingConfiguration);
    }

    public void onDestroy() {
        closePage(activity.isChangingConfigurations());
    }
}
