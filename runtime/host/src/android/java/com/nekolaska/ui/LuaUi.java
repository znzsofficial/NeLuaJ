package com.nekolaska.ui;

import com.nekolaska.layout.LayoutRenderer;
import com.nekolaska.layout.LayoutPalette;
import com.nekolaska.layout.LayoutClass;
import com.nekolaska.layout.LayoutTheme;
import com.nekolaska.layout.LayoutImages;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.PhotoView;
import com.nekolaska.layout.ImageAsset;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaError;
import org.luajvm.core.Varargs;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import com.nekolaska.runtime.PageJavaContext;
import com.nekolaska.ui.ListRows.Anchor;
import com.nekolaska.ui.ListRows.Row;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Ordered widget commands for a single trusted Lua page. Only names and scalar
 * properties cross into the main queue. Only a synchronous owner can load real Views.
 */
public final class LuaUi implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, View> views = new HashMap<>();
    private final Map<String, Rows> recyclers = new HashMap<>();
    private Activity activity;
    private Consumer<Throwable> errors;
    private boolean closed;
    private boolean rendered;
    private LayoutImages images = new LayoutImages();
    private Globals synchronousOwner;
    private LayoutSpec.Resources systemResources;
    private boolean rootRequested;
    private boolean mountingNative;
    private ProjectText assets;
    private PageDocuments documents;
    private LayoutImages.Cache imageCache;
    private LayoutState state = new LayoutState(null);
    private View contentView;
    private LayoutTheme theme;
    private final FormEvents events = new FormEvents();
    private WidgetHandles handles;
    private volatile PageClasses nativeClasses;
    private int nativeCount;
    private Toast toast;

    void nativeAccess(boolean trusted, PageClasses classes) {
        requireMain();
        nativeClasses = trusted && !closed ? Objects.requireNonNull(classes) : null;
    }

    void synchronousAccess(Globals owner) {
        requireMain();
        if (nativeClasses == null) throw new SecurityException("Synchronous UI requires trustedJava");
        synchronousOwner = Objects.requireNonNull(owner);
        owner.set("activity", Coercion.toLua(owner, activity()));
        owner.set("loadlayout", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() != 2) throw new LuaError("loadlayout(layout, views) 需要布局和空表");
                return Coercion.toLua(owner, loadlayout(args.checktable(1), args.checktable(2)));
            }
        });
    }

    void assets(ProjectText source, LayoutSpec.Resources values, PageDocuments documents, LayoutImages.Cache cache) {
        requireMain();
        if (!closed) {
            assets = source;
            this.documents = documents;
            imageCache = cache;
            systemResources = values;
            state = new LayoutState(values);
        }
    }

    public LuaUi(Activity activity) {
        this(activity, error -> Log.e("LuaUi", "Widget command failed", error));
    }

    public LuaUi(Activity activity, Consumer<Throwable> errors) {
        requireMain();
        this.activity = Objects.requireNonNull(activity);
        this.errors = Objects.requireNonNull(errors);
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Main thread required");
    }

    public synchronized void post(Runnable action) {
        if (!closed) main.post(() -> {
            if (closed) return;
            try { action.run(); }
            catch (RuntimeException failure) { errors.accept(failure); }
        });
    }

    private int dp(int value) {
        return Math.round(activity.getResources().getDisplayMetrics().density * value);
    }

    private View find(String name) {
        View view = views.get(name);
        if (view == null) throw new IllegalArgumentException("Unknown widget: " + name);
        return view;
    }

    private void attach(String parent, String name, View child) {
        if (views.containsKey(name)) throw new IllegalArgumentException("Duplicate widget: " + name);
        int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
        child.setId(id == 0 ? View.generateViewId() : id);
        if (parent != null) {
            View container = find(parent);
            if (container instanceof LinearLayout group) {
                group.addView(child, new LinearLayout.LayoutParams(group.getOrientation() == LinearLayout.VERTICAL
                        ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (container instanceof FrameLayout box) {
                box.addView(child, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            } else throw new IllegalArgumentException("Expected a container: " + parent);
        }
        views.put(name, child);
    }

    /** Capture the table before returning to Lua. Publish bindings only after a complete render. */
    public void render(LuaTable layout) {
        mountLayout(layout, false);
    }

    public LuaTable inflate(LuaTable layout) {
        return mountLayout(layout, true);
    }

    /** Build one page on its owner thread. The script decides when to call setContentView. */
    public View loadlayout(LuaTable layout, LuaTable output) {
        requireOwner();
        if (closed || activity.isFinishing() || activity.isDestroyed())
            throw new IllegalStateException("Page closed");
        if (mountingNative || rootRequested || rendered || !views.isEmpty()) throw new IllegalStateException("Root already defined");
        if (output == null || output.getClass() != LuaTable.class || output.getmetatable() != null
                || !output.nextEntry(LuaValue.NIL).arg1().isnil())
            throw new IllegalArgumentException("Expected an empty plain views table");

        var pending = new LayoutState(systemResources);
        boolean night = night();
        pending.theme(night ? "dark" : "light");
        var factory = new NativeLayout<>(nativeClasses, View.class, Context.class, synchronousOwner);
        var root = pending.mount(LayoutTable.snapshot(layout, factory));
        var bindings = new HashMap<String, View>();
        var mounted = new LayoutTheme(night);
        var staged = new LayoutImages();
        mountingNative = true;
        try {
            View content = LayoutRenderer.render(activity, root, bindings, staged, mounted, factory);
            for (View view : bindings.values()) if (view instanceof LayoutTheme.ThemedList list)
                list.setAdapter(new Rows(list, null, null));
            factory.bind();
            if (closed || activity.isFinishing() || activity.isDestroyed()) throw new IllegalStateException("Page closed");
            startImages(staged);
            bindings.forEach((id, view) ->
                    output.rawset(LuaValue.valueOf(id), Coercion.toLua(synchronousOwner, view)));
            images.close();
            images = staged;
            state = pending;
            theme = mounted;
            contentView = content;
            views.putAll(bindings);
            rendered = true;
            return content;
        } catch (RuntimeException | Error failure) {
            factory.rollback(failure);
            output.clearTable();
            staged.close();
            throw failure;
        } finally {
            mountingNative = false;
        }
    }

    public void nativeView(String parent, String id, String className) {
        PageClasses classes = nativeClasses;
        NativeWidget request = NativeWidget.request(classes, className);
        int capacity = state.nativeCapacity(parent, id);
        post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (!rendered || !views.containsKey(parent)) throw new IllegalStateException("Layout not mounted");
            if (views.containsKey(id)) throw new IllegalArgumentException("Duplicate widget: " + id);
            if (nativeCount >= capacity) throw new IllegalStateException("Layout tree limit exceeded");
            View widget = request.create(classes.loader, View.class, Context.class, activity);
            attach(parent, id, widget);
            nativeCount++;
        });
    }

    /** Explicit trusted bridge only. This does not move the calling Lua task to the UI thread.
     * Use the queued widget commands for UI work. Never export a process-wide Activity. */
    public synchronized Activity activity() {
        if (closed || activity == null) throw new IllegalStateException("Page closed");
        if (nativeClasses == null) throw new SecurityException("activity requires trustedJava");
        return activity;
    }

    void requireOwner() {
        requireMain();
        if (nativeClasses == null || synchronousOwner == null || Globals.currentExecution() != synchronousOwner)
            throw new SecurityException("需要可信原生页面");
    }

    public PageDrawable drawable(PageDrawable.Painter painter) {
        requireOwner();
        return new PageDrawable(painter);
    }

    public int themeColor(String role) {
        requireOwner();
        return PageColors.resolve(activity(), role, night(), nativeClasses.profile);
    }

    public void setTitle(String title) {
        if (title == null || title.length() > 8192) throw new IllegalArgumentException("Invalid title");
        post(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) activity.setTitle(title);
        });
    }

    public void toast(String message) {
        if (message == null || message.length() > 8192) throw new IllegalArgumentException("Invalid toast");
        post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (toast != null) toast.cancel();
            toast = Toast.makeText(activity.getApplicationContext(), message, Toast.LENGTH_SHORT);
            toast.show();
        });
    }

    private LuaTable mountLayout(LuaTable layout, boolean expose) {
        if (mountingNative) throw new IllegalStateException("Root already defined");
        var root = state.mount(LayoutTable.snapshot(layout));
        rootRequested = true;
        var resources = state.resources();
        WidgetHandles widgets = expose ? new WidgetHandles(new WidgetHandles.Commands() {
            public void text(String id, String value) { LuaUi.this.text(id, value); }
            public void error(String id, String message) { post(() -> ((TextView) find(id)).setError(message)); }
            public void focus(String id) { post(() -> find(id).requestFocus()); }
            public void enabled(String id, boolean value) { LuaUi.this.enabled(id, value); }
            public void click(String id, Runnable action) { LuaUi.this.click(id, action); }
        }) : null;
        LuaTable result = expose ? widgets.create(root) : null;
        synchronized (this) {
            if (closed) throw new IllegalStateException("Page closed");
            handles = widgets;
        }
        post(() -> {
            if (rendered || !views.isEmpty()) throw new IllegalStateException("Root already defined");
            Map<String, View> bindings = new HashMap<>();
            var mounted = new LayoutTheme(resources == null ? LayoutTheme.systemNight(activity) : resources.night);
            View content = LayoutRenderer.render(activity, root, bindings, images, mounted);
            theme = mounted;
            for (View view : bindings.values()) if (view instanceof ListView list)
                list.setAdapter(new Rows(list, null, null));
            if (widgets != null) bindings.forEach((id, view) -> {
                if (view instanceof EditText input) events.observe(input, value -> widgets.input(id, value));
            });
            contentView = content;
            activity.setContentView(content);
            views.putAll(bindings);
            rendered = true;
            startImages(images);
        });
        return result;
    }

    private void startImages(LayoutImages target) {
        ProjectText project = assets;
        PageDocuments picks = documents;
        if (project != null) target.start(path -> path.startsWith("picked:")
                ? picks.image(Long.parseLong(path.substring(7))) : project.image(path), imageCache);
    }

    boolean night() { return state.resources().night; }

    public void theme(String mode) {
        var change = state.theme(mode);
        if (handles != null && change != null) handles.theme(change.before(), change.after());
        boolean night = night();
        post(() -> {
            if (change != null) {
                LayoutRenderer.theme(contentView, change.before(), change.after(), images, events);
                theme.switchMode(night, change.after());
                refreshRows();
            } else if (theme == null) {
                for (View view : views.values()) if (view instanceof LayoutTheme.ThemedList list)
                    list.palette(LayoutPalette.of(night));
            }
        });
    }

    public void update(String name, LuaTable fields) {
        var patch = state.update(name, LayoutTable.snapshot(fields));
        Runnable applied = handles != null && patch.get("text") instanceof String value
                ? handles.publish(name, value) : null;
        post(() -> {
            View view = find(name);
            try { LayoutRenderer.update(view, patch, events); }
            finally { if (applied != null) applied.run(); }
            theme.update(view, patch);
            if (patch.get("background") != null) refreshRows();
        });
    }

    /** Start a scrollable page. Call mount after defining the initial tree. */
    public void root(String name) {
        if (mountingNative) throw new IllegalStateException("Root already defined");
        rootRequested = true;
        post(() -> {
            if (rendered || !views.isEmpty()) throw new IllegalStateException("Root already defined");
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            attach(null, name, body);
        });
    }

    public void mount(String name) {
        post(() -> {
            ScrollView scroll = new ScrollView(activity);
            scroll.setFillViewport(true);
            scroll.addView(find(name), ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            activity.setContentView(scroll);
        });
    }

    /** A ListView must own its scroll range instead of being measured by a ScrollView. */
    public void mountFixed(String name) {
        post(() -> activity.setContentView(find(name)));
    }

    /** Row IDs identify child roles, shared by recycled rows. Lua receives a one-based index. */
    public void list(String parent, String name, String titleId, String detailId, IntConsumer selected) {
        var resources = state.resources();
        post(() -> {
            var list = new LayoutTheme.ThemedList(activity);
            list.palette(LayoutPalette.of(resources == null ? LayoutTheme.systemNight(activity) : resources.night));
            list.setAdapter(new Rows(list, titleId, detailId));
            select(list, selected);
            attach(parent, name, list);
        });
    }

    public void onItem(String name, IntConsumer selected) {
        post(() -> {
            if (find(name) instanceof ListView list) select(list, selected);
            else rows(name).selected = selected;
        });
    }

    private void refreshRows() {
        for (Rows rows : recyclers.values()) if (rows.recycler.attached()) rows.publish(rows.visible());
    }

    private void select(ListView list, IntConsumer selected) {
        list.setOnItemClickListener(selected == null ? null : (owner, row, position, id) -> {
            if (!closed && owner.isEnabled() && row instanceof Cells cells && cells.loaded && cells.boundId == id
                    && owner.getItemIdAtPosition(position) == id && owner.getItemAtPosition(position) != null)
                selected.accept(position + 1);
        });
    }

    private Rows rows(String name) {
        View view = find(name);
        if (view instanceof LayoutTheme.ThemedList list && list.getAdapter() instanceof Rows rows)
            return rows;
        if (synchronousOwner != null && nativeClasses != null) {
            String type = view.getClass().getName();
            LayoutClass widget = LayoutClass.resolve(type);
            if (widget != null && widget.recycler() && nativeClasses.profile.allowsClass(type)) {
                Rows rows = recyclers.computeIfAbsent(name, key -> new Rows(view));
                if (!rows.recycler.attached()) throw new IllegalStateException("RecyclerView 适配器或布局管理器已更换");
                return rows;
            }
        }
        throw new IllegalArgumentException("Expected a managed List widget: " + name);
    }

    /** Unkeyed rows retain identity only when their complete contents remain unique. */
    public void row(String name, String title, String detail, String badge, boolean highlighted) {
        post(() -> rows(name).model.add(new Row(null, title, detail, badge, highlighted)));
    }

    /** Use a unique, durable string key for small lists whose labels or order change. */
    public void keyedRow(String name, String key, String title, String detail, String badge, boolean highlighted) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Expected a non-empty row key");
        post(() -> rows(name).model.add(new Row(key, title, detail, badge, highlighted)));
    }

    /** Publish a replacement. Pass zero to keep the first visible row and its pixel offset. */
    public void showRows(String name, int firstVisible) {
        post(() -> rows(name).replace(firstVisible));
    }

    /** The caller supplies the first page; subsequent callbacks receive a zero-based offset. */
    public void pages(String name, int total, int size, int current, IntConsumer request) {
        post(() -> rows(name).begin(total, size, current, request));
    }

    /** A failed request keeps its ticket; retry the same offset without queuing partial rows. */
    public void commitRows(String name, int offset) {
        post(() -> rows(name).commit(offset));
    }

    private static final Row LOADING = new Row(null, "…", "", "", false);

    private final class Rows extends BaseAdapter implements AbsListView.OnScrollListener, RecyclerPort.Source {
        private final ListRows model = new ListRows();
        private final ListView list;
        private final RecyclerPort recycler;
        private IntConsumer selected;
        private final int titleId, detailId;
        private IntConsumer request;
        private Anchor awaitingLayout;
        private long revision;
        private boolean scrolling;

        Rows(ListView list, String titleName, String detailName) {
            this.list = list;
            recycler = null;
            titleId = titleName == null ? 0 : activity.getResources().getIdentifier(titleName, "id", activity.getPackageName());
            detailId = detailName == null ? 0 : activity.getResources().getIdentifier(detailName, "id", activity.getPackageName());
        }

        Rows(View view) {
            list = null;
            titleId = detailId = 0;
            recycler = RecyclerPort.attach(view, this);
        }

        @Override public void click(View view, int position) {
            if (!closed && selected != null && view instanceof Cells cell && cell.loaded
                    && cell.revision == revision && model.selectable(position, cell.boundId))
                selected.accept(position + 1);
        }

        private Anchor visible() {
            // A second update in the same frame must not read positions from stale children.
            if (recycler != null) {
                if (!(recycler.firstCell() instanceof Cells first) || first.revision != revision) return awaitingLayout;
                return model.anchor(recycler.first(), recycler.top(first));
            }
            if (!(list.getChildAt(0) instanceof Cells first) || first.revision != revision) return awaitingLayout;
            return model.anchor(list.getFirstVisiblePosition(), first.getTop() - list.getListPaddingTop());
        }

        private void publish(Anchor anchor) {
            revision++;
            awaitingLayout = anchor;
            if (recycler != null) {
                recycler.publish(anchor);
                return;
            }
            notifyDataSetChanged();
            if (anchor != null) list.setSelectionFromTop(anchor.position(), anchor.top());
        }

        void replace(int firstVisible) {
            var before = visible();
            request = null;
            if (list != null) list.setOnScrollListener(null);
            publish(model.replace(firstVisible, before));
        }

        void begin(int total, int size, int current, IntConsumer callback) {
            Objects.requireNonNull(callback, "Missing page loader");
            model.begin(total, size, current);
            request = callback;
            scrolling = false;
            if (list != null) list.setOnScrollListener(null);
            publish(null);
        }

        void commit(int offset) {
            boolean initial = model.count() == 0;
            // Stable slots let the platform keep an active drag or fling uninterrupted.
            boolean moving = recycler == null ? scrolling : recycler.scrolling();
            publish(model.commit(offset, moving ? null : visible()));
            if (initial && list != null) list.setOnScrollListener(this);
            post(this::fill);
        }

        @Override public void onScrollStateChanged(AbsListView view, int state) {
            scrolling = state != SCROLL_STATE_IDLE;
        }

        @Override public void onScroll(AbsListView view, int first, int visible, int count) {
            if (visible > 0) fill();
        }

        @Override public void fill() {
            if (closed || request == null) return;
            int next;
            if (recycler != null) {
                if (!recycler.attached() || !(recycler.firstCell() instanceof Cells first)
                        || first.revision != revision) return;
                next = model.request(recycler.first(), recycler.last());
            } else {
                if (list.getAdapter() != this || !(list.getChildAt(0) instanceof Cells first)
                        || first.revision != revision) return;
                next = model.request(list.getFirstVisiblePosition(), list.getLastVisiblePosition());
            }
            if (next >= 0) request.accept(next);
        }

        @Override public int getCount() { return model.count(); }
        @Override public Row getItem(int position) { return model.item(position); }
        @Override public boolean hasStableIds() { return true; }
        @Override public long getItemId(int position) { return model.id(position); }

        @Override public Cells newCell() { return new Cells(activity, titleId, detailId); }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Cells cells = recycled == null ? newCell() : (Cells) recycled;
            cells.boundId = getItemId(position);
            cells.revision = revision;
            Row row = getItem(position);
            cells.loaded = row != null;
            if (row == null) row = LOADING;
            cells.title.setText(row.title());
            cells.detail.setText(row.detail());
            cells.badge.setText(row.badge());
            cells.badge.setVisibility(row.badge().isEmpty() ? View.GONE : View.VISIBLE);
            LayoutPalette palette;
            if (recycler == null) palette = ((LayoutTheme.ThemedList) parent).palette(row.highlighted());
            else {
                palette = theme == null ? LayoutPalette.of(night()) : theme.surface(parent);
                if (row.highlighted()) palette = LayoutPalette.on(palette.highlight());
            }
            cells.setBackgroundColor(palette.surface());
            cells.title.setTextColor(palette.text());
            cells.badge.setTextColor(palette.accent());
            cells.detail.setTextColor(palette.detail());
            return cells;
        }
    }

    private static final class Cells extends LinearLayout {
        final TextView title, detail, badge;
        long boundId, revision;
        boolean loaded;

        private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

        Cells(Context activity, int titleId, int detailId) {
            super(activity);
            setOrientation(VERTICAL);
            setPadding(dp(16), dp(14), dp(16), dp(14));
            LinearLayout heading = new LinearLayout(activity);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            title = new TextView(activity);
            if (titleId != 0) title.setId(titleId);
            title.setTextSize(18);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            heading.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            badge = new TextView(activity);
            badge.setTextSize(13);
            heading.addView(badge);
            addView(heading);
            detail = new TextView(activity);
            if (detailId != 0) detail.setId(detailId);
            detail.setPadding(0, dp(5), 0, 0);
            detail.setTextSize(15);
            detail.setLineSpacing(dp(3), 1f);
            addView(detail);
        }
    }

    public void group(String parent, String name, boolean horizontal) {
        post(() -> {
            LinearLayout group = new LinearLayout(activity);
            group.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            if (horizontal) group.setGravity(Gravity.CENTER_VERTICAL);
            attach(parent, name, group);
        });
    }

    public void label(String parent, String name, String text) {
        post(() -> {
            TextView label = new TextView(activity);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setLineSpacing(dp(4), 1f);
            label.setText(text);
            attach(parent, name, label);
        });
    }

    public void button(String parent, String name, String text) {
        post(() -> {
            Button button = new Button(activity, null, android.R.attr.borderlessButtonStyle);
            button.setAllCaps(false);
            button.setText(text);
            button.setMinHeight(dp(48));
            button.setMinWidth(0);
            attach(parent, name, button);
        });
    }

    public void meter(String parent, String name) {
        post(() -> attach(parent, name, new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal)));
    }

    public void progress(String name, int value, int max) {
        post(() -> {
            ProgressBar bar = (ProgressBar) find(name);
            bar.setMax(max);
            bar.setProgress(value);
        });
    }

    public void font(String name, int sp, String color, boolean bold) {
        post(() -> {
            TextView text = (TextView) find(name);
            text.setTextSize(sp);
            text.setTextColor(Color.parseColor(color));
            if (theme != null) theme.explicitText(text);
            text.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL);
        });
    }

    public void background(String name, String color, int radius) {
        post(() -> {
            View view = find(name);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(Color.parseColor(color));
            shape.setCornerRadius(dp(radius));
            view.setBackground(view instanceof Button
                    ? new RippleDrawable(ColorStateList.valueOf(0x26000000), shape, null) : shape);
            if (theme != null) {
                theme.background(view, Color.parseColor(color));
                refreshRows();
            }
        });
    }

    public void padding(String name, int horizontal, int vertical) {
        post(() -> find(name).setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical)));
    }

    /** Flexible rows share width. Vertical weights grow from intrinsic height so long text can scroll. */
    public void layout(String name, int weight, int minHeight, int above, int below) {
        post(() -> {
            View view = find(name);
            LinearLayout parent = (LinearLayout) view.getParent();
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
            params.weight = weight;
            if (parent.getOrientation() == LinearLayout.HORIZONTAL)
                params.width = weight > 0 ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
            else if (view instanceof ListView && weight > 0)
                params.height = 0;
            params.topMargin = dp(above);
            params.bottomMargin = dp(below);
            view.setMinimumHeight(dp(minHeight));
            view.setLayoutParams(params);
        });
    }

    public void text(String name, String value) {
        Runnable applied = handles == null ? null : handles.publish(name, value);
        post(() -> {
            try { events.text((TextView) find(name), value); }
            finally { if (applied != null) applied.run(); }
        });
    }

    public void checked(String name, boolean value) {
        post(() -> events.checked((CompoundButton) find(name), value));
    }

    public void onText(String name, LuaValue handler) {
        Consumer<String> changed = PageJavaContext.current().bindLatest(name, handler);
        post(() -> events.listen((EditText) find(name), changed));
    }

    public void onChecked(String name, LuaValue handler) {
        Consumer<Boolean> changed = PageJavaContext.current().bindLatest(name, handler);
        post(() -> events.listen((CompoundButton) find(name), changed));
    }

    public void clearChange(String name) {
        PageJavaContext.current().clearLatest(name);
        post(() -> events.remove(find(name)));
    }

    public void image(String name, String path) {
        var resources = state.resources();
        post(() -> {
            if (path.startsWith("content://")) {
                long id = documents.access.id(path);
                if (id == 0) throw new IllegalArgumentException("Select a document on this page first");
                images.bind((ImageView) find(name), "picked:" + id);
                return;
            }
            String resolved = "drawable".equals(LayoutSpec.Property.referenceType(path))
                    ? (String) resources.catalog.resolve(path, resources.locale, resources.night) : path;
            if (!ImageAsset.valid(resolved)) throw new IllegalArgumentException("Invalid image path");
            images.bind((ImageView) find(name), resolved);
        });
    }

    public void resetZoom(String name) {
        post(() -> ((PhotoView) find(name)).resetZoom());
    }

    public void announce(String name) {
        post(() -> find(name).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE));
    }

    public void enabled(String name, boolean value) {
        post(() -> {
            View view = find(name);
            view.setEnabled(value);
            view.setAlpha(value ? 1f : 0.55f);
        });
    }

    public void click(String name, Runnable action) {
        post(() -> find(name).setOnClickListener(action == null ? null : v -> action.run()));
    }

    public void finish() {
        post(() -> activity.finish());
    }

    @Override public synchronized void close() {
        requireMain();
        if (closed) return;
        closed = true;
        nativeClasses = null;
        synchronousOwner = null;
        systemResources = null;
        if (toast != null) {
            toast.cancel();
            toast = null;
        }
        if (handles != null) handles.close();
        main.removeCallbacksAndMessages(null);
        events.close();
        images.close();
        assets = null;
        documents = null;
        imageCache = null;
        contentView = null;
        theme = null;
        for (Rows rows : recyclers.values()) {
            rows.selected = null;
            rows.request = null;
            rows.recycler.close();
        }
        recyclers.clear();
        for (View view : views.values()) {
            if (view instanceof LayoutTheme.ThemedList list) {
                list.setOnItemClickListener(null);
                list.setOnScrollListener(null);
                list.setAdapter(null);
            }
            if (view.hasOnClickListeners()) view.setOnClickListener(null);
        }
        views.clear();
        activity = null;
        errors = null;
    }
}
