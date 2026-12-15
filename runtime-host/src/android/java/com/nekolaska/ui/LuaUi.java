package com.nekolaska.ui;

import com.nekolaska.layout.LayoutRenderer;
import org.luajvm.core.LuaTable;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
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
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Ordered widget commands for a single trusted Lua page. Only names and scalar
 * properties cross into the main queue. No View is returned to a script.
 */
public final class LuaUi implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, View> views = new HashMap<>();
    private Activity activity;
    private Consumer<Throwable> errors;
    private boolean closed;
    private boolean rendered;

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
            LinearLayout group = (LinearLayout) find(parent);
            group.addView(child, new LinearLayout.LayoutParams(group.getOrientation() == LinearLayout.VERTICAL
                    ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        views.put(name, child);
    }

    /** Capture the table before returning to Lua. Publish bindings only after a complete render. */
    public void render(LuaTable layout) {
        var root = LayoutTable.parse(layout);
        post(() -> {
            if (rendered || !views.isEmpty()) throw new IllegalStateException("Root already defined");
            Map<String, View> bindings = new HashMap<>();
            View content = LayoutRenderer.render(activity, root, bindings);
            activity.setContentView(content);
            views.putAll(bindings);
            rendered = true;
        });
    }

    /** Start a scrollable page. Call mount after defining the initial tree. */
    public void root(String name) {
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
        post(() -> {
            ListView list = new ListView(activity);
            list.setDivider(new ColorDrawable(0xFFE5EDE9));
            list.setDividerHeight(dp(1));
            list.setAdapter(new Rows(titleId, detailId));
            list.setOnItemClickListener((owner, row, position, id) -> {
                if (!closed && owner.isEnabled() && owner.getItemAtPosition(position) != null)
                    selected.accept(position + 1);
            });
            attach(parent, name, list);
        });
    }

    /** Stage a replacement dataset, then publish it in one UI update with showRows. */
    public void row(String name, String title, String detail, String badge, boolean highlighted) {
        post(() -> {
            Rows adapter = (Rows) ((ListView) find(name)).getAdapter();
            adapter.pending.add(new Row(title, detail, badge, highlighted));
        });
    }

    public void showRows(String name, int firstVisible) {
        post(() -> {
            ListView list = (ListView) find(name);
            Rows adapter = (Rows) list.getAdapter();
            adapter.pages = null;
            list.setOnScrollListener(null);
            adapter.items = adapter.pending;
            adapter.pending = new ArrayList<>();
            adapter.notifyDataSetChanged();
            if (firstVisible > 0 && firstVisible <= adapter.getCount())
                list.setSelection(firstVisible - 1);
        });
    }

    /** The caller supplies the first page; subsequent callbacks receive a zero-based offset. */
    public void pages(String name, int total, int size, int current, IntConsumer request) {
        post(() -> {
            if (size < 1 || size > 256 || current < 1 || current > total)
                throw new IllegalArgumentException("Invalid page dimensions");
            ListView list = (ListView) find(name);
            Rows adapter = (Rows) list.getAdapter();
            list.setOnScrollListener(null);
            adapter.pending.clear();
            adapter.items.clear();
            adapter.pages = new Pages(list, total, size, current - 1, request);
            adapter.notifyDataSetChanged();
        });
    }

    /** A failed request keeps its ticket; retry the same offset without queuing partial rows. */
    public void commitRows(String name, int offset) {
        post(() -> {
            Rows adapter = (Rows) ((ListView) find(name)).getAdapter();
            Pages pages = adapter.pages;
            if (pages == null || offset != pages.waiting || offset < 0
                    || adapter.pending.size() != Math.min(pages.size, pages.total - offset)) {
                adapter.pending.clear();
                throw new IllegalArgumentException("Unexpected list page");
            }
            boolean first = pages.cache.isEmpty();
            pages.cache.put(offset, adapter.pending);
            adapter.pending = new ArrayList<>();
            pages.waiting = -1;
            adapter.notifyDataSetChanged();
            if (first) {
                pages.list.setSelection(pages.initial);
                pages.list.setOnScrollListener(pages);
            }
            post(pages::fill);
        });
    }

    /** One outstanding request per list. Evict distant pages; scrolling back reloads them. */
    private final class Pages implements AbsListView.OnScrollListener {
        final ListView list;
        final int total, size, initial;
        final IntConsumer request;
        final LinkedHashMap<Integer, ArrayList<Row>> cache = new LinkedHashMap<>();
        int waiting;

        Pages(ListView list, int total, int size, int initial, IntConsumer request) {
            this.list = list;
            this.total = total;
            this.size = size;
            this.initial = initial;
            this.request = request;
            waiting = offset(initial);
        }

        int offset(int position) { return position - position % size; }

        @Override public void onScrollStateChanged(AbsListView view, int state) {}
        @Override public void onScroll(AbsListView view, int first, int visible, int count) {
            if (!closed && visible > 0) fill();
        }

        void fill() {
            if (waiting >= 0 || ((Rows) list.getAdapter()).pages != this) return;
            int first = list.getFirstVisiblePosition(), last = list.getLastVisiblePosition();
            if (first < 0 || last < first) return;
            // Include one extra row on both sides, even if the first page fits the screen.
            int start = offset(Math.max(0, first - 1));
            int end = offset(Math.min(total - 1, last + 1));
            for (var keys = cache.keySet().iterator(); cache.size() > 8 && keys.hasNext();) {
                int key = keys.next();
                if (key < start || key > end) keys.remove();
            }
            for (int position = start; position <= end; position += size) {
                if (!cache.containsKey(position)) {
                    waiting = position;
                    request.accept(position);
                    return;
                }
                if (position == end) break; // no increment past Integer.MAX_VALUE
            }
        }
    }

    private record Row(String title, String detail, String badge, boolean highlighted) {}

    private final class Rows extends BaseAdapter {
        private final int titleId, detailId;
        private ArrayList<Row> items = new ArrayList<>(), pending = new ArrayList<>();
        private Pages pages;

        Rows(String titleName, String detailName) {
            titleId = activity.getResources().getIdentifier(titleName, "id", activity.getPackageName());
            detailId = activity.getResources().getIdentifier(detailName, "id", activity.getPackageName());
        }

        @Override public int getCount() {
            return pages == null ? items.size() : pages.cache.isEmpty() ? 0 : pages.total;
        }
        @Override public Row getItem(int position) {
            if (pages == null) return items.get(position);
            var page = pages.cache.get(pages.offset(position));
            return page == null ? null : page.get(position % pages.size);
        }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Cells cells = recycled == null ? new Cells(titleId, detailId) : (Cells) recycled;
            Row row = getItem(position);
            if (row == null) row = new Row("…", "", "", false);
            cells.title.setText(row.title());
            cells.detail.setText(row.detail());
            cells.badge.setText(row.badge());
            cells.badge.setVisibility(row.badge().isEmpty() ? View.GONE : View.VISIBLE);
            cells.setBackgroundColor(row.highlighted() ? 0xFFDBEFE6 : Color.WHITE);
            return cells;
        }
    }

    private final class Cells extends LinearLayout {
        final TextView title, detail, badge;

        Cells(int titleId, int detailId) {
            super(activity);
            setOrientation(VERTICAL);
            setPadding(dp(16), dp(14), dp(16), dp(14));
            LinearLayout heading = new LinearLayout(activity);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            title = new TextView(activity);
            if (titleId != 0) title.setId(titleId);
            title.setTextSize(18);
            title.setTextColor(0xFF18332F);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            heading.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            badge = new TextView(activity);
            badge.setTextColor(0xFF176452);
            badge.setTextSize(13);
            heading.addView(badge);
            addView(heading);
            detail = new TextView(activity);
            if (detailId != 0) detail.setId(detailId);
            detail.setPadding(0, dp(5), 0, 0);
            detail.setTextSize(15);
            detail.setTextColor(0xFF405B53);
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
        post(() -> ((TextView) find(name)).setText(value));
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
        post(() -> find(name).setOnClickListener(v -> action.run()));
    }

    public void finish() {
        post(() -> activity.finish());
    }

    @Override public synchronized void close() {
        requireMain();
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        for (View view : views.values()) {
            if (view instanceof ListView list) {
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
