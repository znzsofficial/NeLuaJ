package com.androlua;

import android.content.Context;
import android.view.KeyEvent;

import com.myopicmobile.textwarrior.common.ColorScheme;

/**
 * LuaEditor 子类：在 TextWarrior ColorScheme 上暴露光标色。
 * {@link #setDark(boolean)} 会换整套 Light/Dark scheme，自定义色会记在字段里并在切换后重施。
 */
public class EnhancedLuaEditor extends LuaEditor {

    private Integer caretForeground;
    private Integer caretBackground;
    private Integer caretDisabled;
    private Runnable bufferEditListener;

    /**
     * TextWarrior uses its own private change listener for completion. Its controller
     * also calls setEdited(true) after typing, IME replacements, paste and delete,
     * even when the document was already dirty. Keep that listener intact.
     * The callback only invalidates pending reads. It must not edit the document.
     */
    public void setBufferEditListener(Runnable listener) {
        bufferEditListener = listener;
    }

    @Override
    public void setEdited(boolean edited) {
        super.setEdited(edited);
        if (edited && bufferEditListener != null) bufferEditListener.run();
    }

    public EnhancedLuaEditor(Context context) {
        super(context);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        boolean right = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (!right && keyCode != KeyEvent.KEYCODE_DPAD_LEFT) {
            return super.onKeyDown(keyCode, event);
        }
        // TextWarrior anchors Shift at the old caret and moves by one UTF-16 unit.
        // A touch may already have left the initial caret inside a pair.
        if (!isSelectText()) snapCaret(true);
        boolean handled = super.onKeyDown(keyCode, event);
        if (handled) snapCaret(right);
        return handled;
    }

    private void snapCaret(boolean forward) {
        int caret = getCaretPosition();
        if (Utf16Caret.boundary(getText(), caret, forward) == caret) return;
        // Use the native controller so Shift keeps its original selection anchor.
        if (forward) super.moveCaretRight();
        else super.moveCaretLeft();
    }

    @Override
    public void setDark(boolean dark) {
        super.setDark(dark);
        reapplyCaretColors();
    }

    /** 光标（CARET_FOREGROUND） */
    public void setCaretColor(int color) {
        caretForeground = color;
        applyColor(ColorScheme.Colorable.CARET_FOREGROUND, color);
    }

    public int getCaretColor() {
        if (caretForeground != null) return caretForeground;
        return readColor(ColorScheme.Colorable.CARET_FOREGROUND);
    }

    /** 光标行背景（CARET_BACKGROUND） */
    public void setCaretBackgroundColor(int color) {
        caretBackground = color;
        applyColor(ColorScheme.Colorable.CARET_BACKGROUND, color);
    }

    public int getCaretBackgroundColor() {
        if (caretBackground != null) return caretBackground;
        return readColor(ColorScheme.Colorable.CARET_BACKGROUND);
    }

    /** 无焦点时的光标色（CARET_DISABLED） */
    public void setCaretDisabledColor(int color) {
        caretDisabled = color;
        applyColor(ColorScheme.Colorable.CARET_DISABLED, color);
    }

    public int getCaretDisabledColor() {
        if (caretDisabled != null) return caretDisabled;
        return readColor(ColorScheme.Colorable.CARET_DISABLED);
    }

    /**
     * 显示空白字符（空格 / Tab / 换行等），由 TextWarrior 绘制 NonPrinting 字形。
     * 颜色对应 ColorScheme.NON_PRINTING_GLYPH（与 setLineColor 同源）。
     */
    public void setShowWhitespace(boolean show) {
        setNonPrintingCharVisibility(show);
    }

    /** Tab 显示宽度（空格数），封装父类 {@link #setTabSpaces(int)} */
    public void setTabWidth(int spaces) {
        if (spaces < 1) spaces = 1;
        if (spaces > 16) spaces = 16;
        setTabSpaces(spaces);
    }

    private void reapplyCaretColors() {
        if (caretForeground != null) {
            applyColor(ColorScheme.Colorable.CARET_FOREGROUND, caretForeground);
        }
        if (caretBackground != null) {
            applyColor(ColorScheme.Colorable.CARET_BACKGROUND, caretBackground);
        }
        if (caretDisabled != null) {
            applyColor(ColorScheme.Colorable.CARET_DISABLED, caretDisabled);
        }
    }

    private void applyColor(ColorScheme.Colorable key, int color) {
        ColorScheme scheme = getColorScheme();
        if (scheme == null) return;
        scheme.setColor(key, color);
        invalidate();
    }

    private int readColor(ColorScheme.Colorable key) {
        ColorScheme scheme = getColorScheme();
        if (scheme == null) return 0;
        return scheme.getColor(key);
    }
}
