package com.nekolaska.ui;

import org.luajvm.core.*;

/** Window-edge distances are physical pixels. The keyboard overlaps the navigation bar. */
record WindowPadding(int left, int top, int right, int bottom) {
    static final WindowPadding NONE = new WindowPadding(0, 0, 0, 0);

    // Both the OS and the installed host's target matter. The IDE's target can differ
    // from the standalone APK. Neither host uses an edge-to-edge opt-out theme.
    static boolean enforced(int sdk, int target) {
        return sdk >= 35 && target >= 35;
    }

    /** Mirror the export's window policy without pretending the IDE itself targets that SDK. */
    record EdgePolicy(boolean requested, int previewTarget) {
        boolean enabled(int sdk, boolean requestedNow) {
            return requestedNow || enforced(sdk, previewTarget);
        }
    }

    /** Geometry of the full-width content shell in window coordinates, after platform
     * or AppCompat decor fitting. A partial resize may cover just the navigation bar. */
    static WindowPadding consumed(int windowWidth, int windowHeight, int x, int y, int width, int height) {
        return new WindowPadding(Math.max(0, x), Math.max(0, y),
                Math.max(0, windowWidth - x - width), Math.max(0, windowHeight - y - height));
    }

    record Options(boolean left, boolean top, boolean right, boolean bottom, boolean ime) {
        static final Options ALL = new Options(true, true, true, true, true);

        static Options read(LuaTable options) {
            if (options.getmetatable() != null) throw new IllegalArgumentException("window.applyInsets 需要普通选项表");
            boolean left = true, top = true, right = true, bottom = true, ime = true;
            LuaValue key = LuaValue.NIL;
            var pair = new LuaValue[2];
            while (options.nextEntryOnStack(key, pair, 0) != 0) {
                key = pair[0];
                if (!(key instanceof LuaString s) || s.rawlen() > 6 || !(pair[1] instanceof LuaBoolean))
                    throw new IllegalArgumentException("window.applyInsets 选项需要布尔值");
                boolean enabled = pair[1].toboolean();
                switch (s.toJavaString()) {
                    case "left" -> left = enabled;
                    case "top" -> top = enabled;
                    case "right" -> right = enabled;
                    case "bottom" -> bottom = enabled;
                    case "ime" -> ime = enabled;
                    default -> throw new IllegalArgumentException("未知的 window.applyInsets 选项");
                }
            }
            return new Options(left, top, right, bottom, ime);
        }
    }

    /** A parent, decor or resized window may have already moved one or more edges inward. */
    WindowPadding remaining(Options options, int ime, WindowPadding offset) {
        return new WindowPadding(
                options.left ? Math.max(0, left - offset.left) : 0,
                options.top ? Math.max(0, top - offset.top) : 0,
                options.right ? Math.max(0, right - offset.right) : 0,
                Math.max(0, Math.max(options.bottom ? bottom : 0, options.ime ? ime : 0) - offset.bottom));
    }

    WindowPadding plus(WindowPadding other) {
        return new WindowPadding(left + other.left, top + other.top, right + other.right, bottom + other.bottom);
    }

    WindowPadding max(WindowPadding other) {
        return new WindowPadding(Math.max(left, other.left), Math.max(top, other.top),
                Math.max(right, other.right), Math.max(bottom, other.bottom));
    }

    WindowPadding logical(boolean rtl) {
        return rtl ? new WindowPadding(right, top, left, bottom) : this;
    }

    /** A direct setPadding or ui.update changes the base only on the edges it replaced. */
    WindowPadding observe(WindowPadding actual, WindowPadding added) {
        return new WindowPadding(left + added.left == actual.left ? left : actual.left,
                top + added.top == actual.top ? top : actual.top,
                right + added.right == actual.right ? right : actual.right,
                bottom + added.bottom == actual.bottom ? bottom : actual.bottom);
    }
}
