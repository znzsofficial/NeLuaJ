package com.nekolaska.ideprobe;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ListView;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.List;

import io.github.rosemoe.sora.widget.base.EditorPopupWindow;
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow;
import io.github.rosemoe.sora.text.Content;

/** A view of EditorCompletion results. Never queries, validates or edits the project itself. */
final class CompletionPopup extends EditorPopupWindow implements ViewTreeObserver.OnPreDrawListener {
    private final SourcePane pane;
    private final ListView list;
    private List<CompletionItem> items;
    private final Rect visible = new Rect();
    private final Rect frame = new Rect();
    private final int[] location = new int[2];
    private final int primary, foreground, muted, secondary;
    private SourcePane.CompletionChoice choose;
    private boolean inspection;
    private boolean tapReplacement;
    private Content document;
    private long version;
    private int anchor, selected, widthLimit, heightLimit, desiredWidth, desiredHeight, x, y, preferredWidth;

    CompletionPopup(SourcePane pane) {
        // We clamp against the visible editor and IME ourselves, including while reflowing.
        super(pane, FEATURE_SHOW_OUTSIDE_VIEW_ALLOWED);
        this.pane = pane;
        var style = new PopupStyle(pane, pane.getColorScheme());
        primary = style.primary;
        foreground = style.foreground;
        muted = style.muted;
        boolean dark = Color.luminance(style.surface) < 0.45;
        secondary = dark ? 0xffb9d8e7 : 0xff3b6071;
        list = new ListView(pane.getContext());
        list.setDivider(null);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        var surface = new GradientDrawable();
        surface.setCornerRadius(dp(13));
        surface.setColor(dark ? 0xff24363e : Color.WHITE);
        surface.setStroke(dp(1), tint(foreground, dark ? 48 : 36));
        list.setBackground(surface);
        list.setPadding(dp(5), dp(5), dp(5), dp(5));
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (view instanceof Candidate row && row.adapter == list.getAdapter() && row.index == position)
                accept(position);
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {}
            @Override public void onScroll(AbsListView view, int first, int count, int total) {
                if (count == 0 || items == null || inspection || list.getAdapter() == null) return;
                int top = list.getPaddingTop(), bottom = list.getHeight() - list.getPaddingBottom();
                if (bottom <= top) return;
                int next = CompletionLayout.visibleChoice(selected, first, count,
                        list.getChildAt(0).getTop() < top, list.getChildAt(count - 1).getBottom() > bottom,
                        list.getAdapter()::isEnabled);
                highlight(next);
            }
        });
        setContentView(list);
        PopupWindow window = getPopup();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setElevation(dp(6));
        window.setFocusable(false);
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        window.setOutsideTouchable(true);
        window.setAnimationStyle(0);
        window.setOnDismissListener(this::clear);
    }

    private int dp(int value) { return Math.round(value * pane.getDpUnit()); }
    private static int tint(int color, int alpha) { return (alpha << 24) | (color & 0xffffff); }

    void showRows(List<CompletionItem> rows, SourcePane.CompletionChoice callback, boolean inspection,
                  boolean tapReplacement) {
        this.inspection = inspection;
        this.tapReplacement = tapReplacement;
        document = pane.getText();
        version = document.getDocumentVersion();
        anchor = pane.caretOffset();
        selected = -1;
        widthLimit = 0;
        choose = callback;
        items = rows;
        var adapter = new Rows();
        // Never materialize an entire lazy list just to scan disabled signatures.
        if (adapter.getCount() > 0) {
            CompletionItem first = adapter.getItem(0);
            if (!inspection && first.selectable()) selected = 0;
            // Keep small field lists near the caret. Never scan project-wide lazy results for width.
            boolean compact = !inspection && first.selectable() && first.label().length() <= 18
                    && first.label().indexOf('(') < 0 && first.detail().length() <= 20;
            preferredWidth = dp(compact ? 288 : 420);
        }
        list.setAdapter(adapter);
        list.setSelection(0);
        if (adapter.getCount() == 0 || !position()) {
            clear();
            return;
        }
        show();
        if (isShowing()) pane.getViewTreeObserver().addOnPreDrawListener(this);
        else clear();
    }

    private void clear() {
        var observer = pane.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        choose = null;
        document = null;
        items = null;
        list.setAdapter(null);
    }

    private void accept(int position) {
        if (!isShowing() || choose == null || !current() || items == null ||
                position < 0 || position >= list.getCount()) return;
        if (!inspection && !items.get(position).selectable()) return;
        var action = choose;
        dismiss();
        action.choose(position);
    }

    private final class Rows extends BaseAdapter {
        private final List<CompletionItem> snapshot = items;
        private final boolean inspecting = inspection;
        @Override public int getCount() { return snapshot.size(); }
        @Override public CompletionItem getItem(int position) { return snapshot.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) {
            return !inspecting && getItem(position).selectable();
        }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            CompletionItem item = getItem(position);
            if (inspecting) return new SymbolCard(pane, item, foreground, muted, primary, () -> {
                if (this == list.getAdapter()) accept(position);
            });
            Candidate row = recycled instanceof Candidate old ? old : new Candidate();
            row.adapter = this;
            row.index = position;
            row.bind(item, selected == position);
            return row;
        }
    }

    private final class Candidate extends LinearLayout {
        private Rows adapter;
        private int index;
        private final TextView badge = new TextView(pane.getContext());
        private final TextView title = new TextView(pane.getContext());
        private final TextView type = new TextView(pane.getContext());
        private final TextView detail = new TextView(pane.getContext());
        private final GradientDrawable fill = new GradientDrawable();

        Candidate() {
            super(pane.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(40));
            setPadding(dp(8), dp(5), dp(8), dp(5));
            fill.setCornerRadius(dp(8));
            setBackground(fill);
            badge.setTextColor(primary);
            badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            badge.setGravity(Gravity.CENTER);
            badge.setTextSize(12);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var chip = new GradientDrawable();
            chip.setColor(tint(primary, 26));
            chip.setCornerRadius(dp(5));
            badge.setBackground(chip);
            var params = new LinearLayout.LayoutParams(dp(20), dp(20));
            params.setMarginEnd(dp(8));
            addView(badge, params);
            var body = new LinearLayout(getContext());
            body.setOrientation(VERTICAL);
            addView(body, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            var heading = new LinearLayout(getContext());
            heading.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(heading, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            title.setTextColor(foreground);
            title.setTypeface(Typeface.MONOSPACE);
            title.setTextSize(14);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextDirection(View.TEXT_DIRECTION_LTR);
            heading.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            type.setTextColor(secondary);
            type.setTypeface(Typeface.MONOSPACE);
            type.setTextSize(12);
            type.setSingleLine();
            type.setEllipsize(TextUtils.TruncateAt.END);
            type.setTextDirection(View.TEXT_DIRECTION_LTR);
            type.setGravity(Gravity.END);
            type.setPadding(dp(8), 0, 0, 0);
            heading.addView(type, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            detail.setTextColor(muted);
            detail.setTextSize(12);
            detail.setMaxLines(2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            detail.setPadding(0, dp(2), 0, 0);
            body.addView(detail, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        }

        void highlight(boolean highlighted) {
            fill.setColor(highlighted ? tint(primary, 38) : Color.TRANSPARENT);
        }

        void bind(CompletionItem item, boolean highlighted) {
            highlight(highlighted);
            badge.setVisibility(item.selectable() && widthLimit >= dp(180) ? VISIBLE : GONE);
            badge.setText(switch (item.kind()) {
                case "class" -> "C";
                case "field" -> "F";
                case "method" -> "M";
                case "module", "function" -> "ƒ";
                case "resource" -> "R";
                case "name" -> "N";
                case "variable" -> "V";
                default -> "T";
            });
            title.setMaxLines(item.selectable() ? 2 : Integer.MAX_VALUE);
            title.setText(label(item));

            String note = item.detail();
            String tag = item.valueType();
            // The generated type and parameter counter use an ideographic space.
            // Ordinary spaces inside signatures and localized prose stay intact.
            int separator = note.indexOf('\u3000');
            String head = separator < 0 ? note : note.substring(0, separator);
            boolean mayContainType = switch (item.kind()) {
                case "signature", "field", "method", "module" -> true;
                default -> false;
            };
            if (tag.isEmpty() && mayContainType && (separator < 0 || item.index() > 0)
                    && shortTag(head)) tag = head;
            if (!tag.isEmpty() && tag.equals(head)) {
                note = separator < 0 ? "" : note.substring(separator + 1);
            }
            if (tag.startsWith("android.")) tag = tag.substring(tag.lastIndexOf('.') + 1);
            if (!tag.isEmpty() && (widthLimit < dp(225) || tag.length() > 14)) {
                note = note.isEmpty() ? tag : tag + "\u3000" + note;
                tag = "";
            }
            type.setMaxWidth(widthLimit / 3);
            type.setText(tag);
            type.setVisibility(tag.isEmpty() ? GONE : VISIBLE);
            detail.setText(note);
            detail.setVisibility(note.isEmpty() ? GONE : VISIBLE);
        }
    }

    private static boolean shortTag(String text) {
        if (text.isEmpty() || text.length() > 14) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c > 127 || (!Character.isLetterOrDigit(c) && "_$[]?.".indexOf(c) < 0)) return false;
        }
        return true;
    }

    private CharSequence label(CompletionItem item) {
        String label = item.label();
        String active = item.active();
        var text = new SpannableStringBuilder(label);
        int signature = label.indexOf('(');
        int nameEnd = signature < 0 ? label.length() : signature;
        int flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        if (nameEnd > 0) text.setSpan(new StyleSpan(Typeface.BOLD), 0, nameEnd, flags);
        if (signature < 0) return text;
        int start = CompletionLayout.activeStart(label, item.index(), active);
        int before = start < 0 ? label.length() : start;
        text.setSpan(new ForegroundColorSpan(secondary), signature, before, flags);
        text.setSpan(new RelativeSizeSpan(0.9f), signature, before, flags);
        if (start >= 0) {
            int end = start + active.length();
            text.setSpan(new ForegroundColorSpan(primary), start, end, flags);
            text.setSpan(new StyleSpan(Typeface.BOLD), start, end, flags);
            text.setSpan(new ForegroundColorSpan(secondary), end, label.length(), flags);
            text.setSpan(new RelativeSizeSpan(0.9f), end, label.length(), flags);
        }
        return text;
    }

    private boolean current() {
        return document != null && pane.canShowRows(inspection || tapReplacement)
                && document == pane.getText() && version == document.getDocumentVersion()
                && pane.caretOffset() == anchor && (pane.prefersInputRows()
                || !pane.getComponent(EditorDiagnosticTooltipWindow.class).isShowing());
    }

    @Override public boolean onPreDraw() {
        // The scroller can move after ScrollEvent, and wrapping or opening the keyboard
        // can move the caret without a scroll event. Only observe while visible.
        if (isShowing()) {
            if (!current() || !position()) dismiss();
            else if (pane.prefersInputRows()) {
                var diagnostic = pane.getComponent(EditorDiagnosticTooltipWindow.class);
                if (diagnostic.isShowing()) diagnostic.dismiss();
            }
        }
        return true;
    }

    private boolean position() {
        if (pane.getLayout() == null || !pane.getLocalVisibleRect(visible)) return false;
        pane.getWindowVisibleDisplayFrame(frame);
        pane.getLocationOnScreen(location);
        frame.offset(-location[0], -location[1]);
        if (!visible.intersect(frame)) return false;
        int available = Math.min(preferredWidth, visible.width() - dp(8));
        if (available < dp(96)) return false;
        int height = Math.min(dp(360), Math.max(dp(244), visible.height() / 2));
        if (widthLimit != available || heightLimit != height) {
            widthLimit = available;
            heightLimit = height;
            list.measure(View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST));
            // Keep the preferred size. PopupWindow later measures exactly for the current
            // viewport, which may grow again when the keyboard closes.
            desiredWidth = list.getMeasuredWidth();
            desiredHeight = list.getMeasuredHeight();
        }
        var cursor = pane.getCursor();
        int line = cursor.getLeftLine(), column = cursor.getLeftColumn();
        int caretX = Math.round(pane.getCharOffsetX(line, column));
        int caretY = Math.round(pane.getCharOffsetY(line, column));
        var bounds = CompletionLayout.place(visible.left, visible.top, visible.right, visible.bottom,
                caretX, caretY, pane.getRowHeight(), desiredWidth, desiredHeight, dp(6), dp(40));
        if (bounds == null) return false;
        pane.getLocationInWindow(location);
        int windowX = location[0] + bounds.x, windowY = location[1] + bounds.y;
        if (!isShowing() || x != windowX || y != windowY || desiredWidth != getWidth() || bounds.height != getHeight()) {
            x = windowX;
            y = windowY;
            setSize(desiredWidth, bounds.height);
            setLocationAbsolutely(bounds.x, bounds.y);
        }
        return true;
    }

    // Update attached rows without a layout pass that could interrupt a fling.
    private void highlight(int position) {
        if (position == selected) return;
        int first = list.getFirstVisiblePosition();
        if (list.getChildAt(selected - first) instanceof Candidate old) old.highlight(false);
        selected = position;
        if (list.getChildAt(position - first) instanceof Candidate row) row.highlight(true);
    }

    boolean handleKey(int key) {
        if (!isShowing() || !current()) return false;
        if (key == KeyEvent.KEYCODE_ESCAPE) {
            dismiss();
            return true;
        }
        if (selected < 0 || items == null) return false;
        if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_TAB || key == KeyEvent.KEYCODE_DPAD_CENTER) {
            accept(selected);
            return true;
        }
        if (key == KeyEvent.KEYCODE_PAGE_UP || key == KeyEvent.KEYCODE_PAGE_DOWN) {
            int next = CompletionLayout.pageChoice(selected, list.getChildCount(), list.getCount(),
                    key == KeyEvent.KEYCODE_PAGE_DOWN, list.getAdapter()::isEnabled);
            if (next != selected) {
                highlight(next);
                list.setSelectionFromTop(next, 0);
            }
            return true;
        }
        if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
        int step = key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
        for (int i = selected + step; i >= 0 && i < list.getCount(); i += step) {
            if (!list.getAdapter().isEnabled(i)) continue;
            highlight(i);
            int first = list.getFirstVisiblePosition();
            View child = list.getChildAt(i - first);
            if (child == null || child.getTop() < list.getPaddingTop()) list.setSelection(i);
            else if (child.getBottom() > list.getHeight() - list.getPaddingBottom()) {
                list.setSelectionFromTop(i, Math.max(0, list.getHeight() - list.getPaddingTop()
                        - list.getPaddingBottom() - child.getHeight()));
            }
            break;
        }
        return true;
    }
}
