package com.nekolaska.ideprobe;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import org.luaj.LuaTable;
import org.luaj.LuaValue;

import io.github.rosemoe.sora.widget.base.EditorPopupWindow;
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

/** A view of EditorCompletion results. Never queries, validates or edits the project itself. */
final class CompletionPopup extends EditorPopupWindow implements ViewTreeObserver.OnPreDrawListener {
    private static final int MAX_ROWS = 12;
    private final SoraPane pane;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final Rect visible = new Rect();
    private final Rect frame = new Rect();
    private final int[] location = new int[2];
    private final int primary, foreground, muted;
    private SoraPane.CompletionChoice choose;
    private int anchor, selected, widthLimit, desiredWidth, desiredHeight, x, y;

    CompletionPopup(SoraPane pane) {
        // We clamp against the visible editor and IME ourselves, including while reflowing.
        super(pane, FEATURE_SHOW_OUTSIDE_VIEW_ALLOWED);
        this.pane = pane;
        var scheme = pane.getColorScheme();
        primary = scheme.getColor(EditorColorScheme.LINE_NUMBER_CURRENT);
        foreground = scheme.getColor(EditorColorScheme.TEXT_NORMAL);
        muted = scheme.getColor(EditorColorScheme.LINE_NUMBER);
        var background = new GradientDrawable();
        background.setCornerRadius(dp(10));
        background.setColor(scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND));
        background.setStroke(dp(1), tint(foreground, 42));
        list = new LinearLayout(pane.getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(pane.getContext());
        scroll.setBackground(background);
        scroll.setPadding(dp(4), dp(4), dp(4), dp(4));
        scroll.setMinimumWidth(dp(158));
        scroll.addView(list, ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT);
        setContentView(scroll);
        PopupWindow window = getPopup();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setFocusable(false);
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        window.setOutsideTouchable(true);
        window.setAnimationStyle(0);
        window.setOnDismissListener(this::clear);
    }

    private int dp(int value) { return Math.round(value * pane.getDpUnit()); }
    private static int tint(int color, int alpha) { return (alpha << 24) | (color & 0xffffff); }

    void showRows(LuaTable rows, SoraPane.CompletionChoice callback) {
        anchor = pane.caretOffset();
        selected = -1;
        widthLimit = 0;
        choose = callback;
        int count = Math.min(MAX_ROWS, rows.rawlen());
        for (int i = 1; i <= count; i++) {
            LuaValue item = rows.rawget(i);
            if (!item.istable() || !item.rawget("label").isstring()) continue;
            var row = row(item, i);
            if (selected < 0 && row.isClickable()) selected = list.getChildCount();
            list.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        if (selected >= 0) highlight(selected, true);
        scroll.scrollTo(0, 0);
        if (list.getChildCount() == 0 || !position()) {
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
        list.removeAllViews();
    }

    private View row(LuaValue item, int index) {
        String label = item.rawget("label").tojstring();
        String detail = item.rawget("detail").optjstring("");
        String active = item.rawget("active").optjstring("");
        String kind = item.rawget("kind").optjstring("");
        boolean selectable = item.rawget("selectable").toboolean();
        var row = new LinearLayout(pane.getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        row.setPadding(dp(10), dp(6), dp(10), dp(6));
        if (selectable) {
            var badge = new TextView(pane.getContext());
            badge.setText(switch (kind) {
                case "class" -> "C";
                case "field" -> "F";
                case "method" -> "M";
                case "module" -> "ƒ";
                default -> "T";
            });
            badge.setTextColor(primary);
            badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            badge.setGravity(Gravity.CENTER);
            badge.setTextSize(12);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var chip = new GradientDrawable();
            chip.setColor(tint(primary, 26));
            chip.setCornerRadius(dp(5));
            badge.setBackground(chip);
            var params = new LinearLayout.LayoutParams(dp(22), dp(22));
            params.setMarginEnd(dp(9));
            row.addView(badge, params);
            row.setOnClickListener(v -> {
                if (v.getParent() != list || !isShowing() || choose == null || !current()) return;
                var action = choose;
                dismiss();
                action.choose(index);
            });
        }
        var text = new SpannableStringBuilder(label);
        int start = CompletionLayout.activeStart(label, item.rawget("index").optint(0), active);
        if (start >= 0) {
            int end = start + active.length();
            text.setSpan(new ForegroundColorSpan(primary), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (!detail.isEmpty()) {
            text.append("  ").append(detail);
            text.setSpan(new ForegroundColorSpan(muted), label.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new RelativeSizeSpan(0.86f), label.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        var title = new TextView(pane.getContext());
        title.setText(text);
        title.setTextColor(foreground);
        title.setTypeface(Typeface.MONOSPACE);
        title.setTextSize(14);
        title.setTextDirection(View.TEXT_DIRECTION_LTR);
        row.addView(title);
        return row;
    }

    private boolean current() {
        return pane.canShowCompletions() && pane.caretOffset() == anchor
                && !pane.getComponent(EditorDiagnosticTooltipWindow.class).isShowing();
    }

    @Override public boolean onPreDraw() {
        // The scroller can move after ScrollEvent, and wrapping or opening the keyboard
        // can move the caret without a scroll event. Only observe while visible.
        if (isShowing() && (!current() || !position())) dismiss();
        return true;
    }

    private boolean position() {
        if (pane.getLayout() == null || !pane.getLocalVisibleRect(visible)) return false;
        pane.getWindowVisibleDisplayFrame(frame);
        pane.getLocationOnScreen(location);
        frame.offset(-location[0], -location[1]);
        if (!visible.intersect(frame)) return false;
        int available = Math.min(dp(360), visible.width() - dp(8));
        if (available < dp(96)) return false;
        if (widthLimit != available) {
            widthLimit = available;
            scroll.measure(View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(dp(244), View.MeasureSpec.AT_MOST));
            // Keep the preferred size. PopupWindow later measures exactly for the current
            // viewport, which may grow again when the keyboard closes.
            desiredWidth = scroll.getMeasuredWidth();
            desiredHeight = scroll.getMeasuredHeight();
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

    private void highlight(int i, boolean on) {
        var row = list.getChildAt(i);
        row.setSelected(on);
        var fill = new GradientDrawable();
        fill.setCornerRadius(dp(7));
        fill.setColor(on ? tint(primary, 28) : Color.TRANSPARENT);
        row.setBackground(fill);
    }

    boolean handleKey(int key) {
        if (!isShowing() || !current()) return false;
        if (key == KeyEvent.KEYCODE_ESCAPE) {
            dismiss();
            return true;
        }
        if (selected < 0) return false; // Read-only signatures never consume Enter or Tab.
        if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_TAB || key == KeyEvent.KEYCODE_DPAD_CENTER) {
            return list.getChildAt(selected).performClick();
        }
        if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
        int step = key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
        for (int i = selected + step; i >= 0 && i < list.getChildCount(); i += step) {
            View row = list.getChildAt(i);
            if (!row.isClickable()) continue;
            highlight(selected, false);
            highlight(selected = i, true);
            int height = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
            int top = Math.max(row.getBottom() - height, scroll.getScrollY());
            scroll.scrollTo(0, Math.min(top, row.getTop()));
            break;
        }
        return true;
    }
}
