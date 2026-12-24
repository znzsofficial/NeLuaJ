package com.nekolaska.ideprobe;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.widget.component.DiagnosticTooltipLayout;
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import kotlin.Pair;

/** Sora still owns diagnostic selection, positioning and lifecycle. */
final class DiagnosticCard implements DiagnosticTooltipLayout {
    private final SourcePane pane;
    private final ScrollView scroll;
    private final LinearLayout body;
    private EditorDiagnosticTooltipWindow window;
    private PopupStyle style;
    private boolean hovering;

    DiagnosticCard(SourcePane pane) {
        this.pane = pane;
        scroll = new ScrollView(pane.getContext());
        body = new LinearLayout(pane.getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        scroll.setOnHoverListener((view, event) -> {
            hovering = event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT;
            return false;
        });
    }

    @Override public void attach(EditorDiagnosticTooltipWindow window) {
        this.window = window;
        window.getPopup().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.getPopup().setElevation(0);
    }

    @Override public View createView(LayoutInflater inflater) { return scroll; }
    @Override public boolean isPointerOverPopup() { return hovering; }
    @Override public boolean isMenuShowing() { return false; }
    @Override public void onWindowDismissed() { hovering = false; }

    @Override public void applyColorScheme(EditorColorScheme scheme) {
        style = new PopupStyle(pane, scheme);
        style.apply(scroll);
        body.setPadding(style.dp(10), style.dp(8), style.dp(10), style.dp(7));
    }

    private TextView label(CharSequence value, int color, int size, boolean bold) {
        var text = new TextView(pane.getContext());
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    @Override public void renderDiagnostic(DiagnosticDetail detail) {
        renderDiagnostic(detail, null);
    }

    @Override public void renderDiagnostic(DiagnosticDetail detail, DiagnosticRegion region) {
        body.removeAllViews();
        scroll.scrollTo(0, 0);
        if (detail == null) return;
        // Delayed analysis may finish after a member list has opened. Keep the
        // underline, but let typing finish first. An explicit tap still wins.
        if (!pane.prefersInputRows()) pane.hideCompletionRows();
        boolean dark = Color.luminance(style.surface) < 0.45;
        int severity = region == null ? 0 : region.severity;
        int color = switch (severity) {
            case DiagnosticRegion.SEVERITY_ERROR -> dark ? 0xffffada9 : 0xffb3261e;
            case DiagnosticRegion.SEVERITY_WARNING -> dark ? 0xffffcc80 : 0xff985600;
            default -> dark ? 0xff9ecaff : 0xff225da9;
        };
        var header = new LinearLayout(pane.getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        var badge = label(severity >= DiagnosticRegion.SEVERITY_WARNING ? "!" : "i", color, 14, true);
        var circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor((color & 0xffffff) | 0x20000000);
        badge.setBackground(circle);
        badge.setGravity(Gravity.CENTER);
        header.addView(badge, style.dp(22), style.dp(22));
        var title = label(detail.getBriefMessage(), style.foreground, 15, true);
        title.setPadding(style.dp(8), 0, 0, 0);
        header.addView(title);
        body.addView(header);
        var message = detail.getDetailedMessage();
        if (message != null && message.length() > 0) {
            var description = label(message, style.muted, 13, false);
            description.setPadding(0, style.dp(6), 0, style.dp(3));
            body.addView(description);
        }
        if (detail.getQuickfixes() == null) return;
        for (var fix : detail.getQuickfixes()) {
            var action = label(fix.resolveTitle(pane.getContext()), style.primary, 13, true);
            action.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            action.setMinHeight(style.dp(44));
            action.setOnClickListener(v -> {
                if (!window.isShowing() || v.getParent() != body || pane.isReleased()
                        || fix.getDocumentVersion() != pane.getText().getDocumentVersion()) return;
                window.dismiss();
                fix.executeQuickfix();
            });
            body.addView(action);
        }
    }

    @Override public Pair<Integer, Integer> measureContent(int maxWidth, int maxHeight) {
        scroll.measure(View.MeasureSpec.makeMeasureSpec(Math.min(maxWidth, style.dp(320)), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        return new Pair<>(scroll.getMeasuredWidth(), scroll.getMeasuredHeight());
    }
}
