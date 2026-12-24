package com.nekolaska.rules;

import com.nekolaska.config.ProjectClasses;
import java.util.regex.Pattern;

/** Preview-only Android SDK allowlist shared by source checks and the Class backend.
 * No classpath search or project class initialization. Only this public parent, public
 * constructor and protected non-final virtual method can be referenced. */
public final class DrawViewContract {
    private DrawViewContract() {}

    public static final String PARENT = "android/view/View";
    public static final String SUPER_CTOR = "(Landroid/content/Context;)V";
    public static final String METHOD = "onDraw";
    public static final String DRAW = "(Landroid/graphics/Canvas;)V";
    public static final String FRAME = "com/nekolaska/ui/ViewFrame";
    public static final String PAINTER = "L" + FRAME + "$Painter;";
    public static final String CTOR = "(Landroid/content/Context;" + PAINTER + ")V";
    public static final String DISPATCH = "(L" + PARENT + ";Landroid/graphics/Canvas;)V";
    private static final String MARK = "--@preview-view";
    private static final String TARGET = PARENT.replace('/', '.') + " " + METHOD + "(android.graphics.Canvas)";
    private static final Pattern NAME = Pattern.compile("(?:[A-Za-z_][A-Za-z_0-9]*\\.)+[A-Za-z_][A-Za-z_0-9]*");

    /** An explicit, first-line experiment in main.lua. Ordinary comments elsewhere are inert. */
    public static String declaration(String source, boolean trusted, boolean owner) {
        int start = source.startsWith("\ufeff") ? 1 : 0;
        if (!source.startsWith(MARK, start)) return null;
        int end = start + MARK.length();
        if (end < source.length() && !Character.isWhitespace(source.charAt(end))) return null;
        if (!trusted || !owner) throw new IllegalArgumentException("自定义 View 需要 trustedJava 和 experimentalSyncUi");
        int newline = source.indexOf('\n', end);
        String line = source.substring(end, newline < 0 ? source.length() : newline).trim();
        String[] parts = line.split("[ \\t]+", 3);
        if (parts.length != 3 || !parts[1].equals("extends") || !parts[2].equals(TARGET))
            throw new IllegalArgumentException("自定义 View 仅支持 extends " + TARGET);
        String name = parts[0];
        if (!ProjectClasses.accepts(name) || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("自定义 View 类名无效或占用保留包名");
        if (newline >= 0 && source.startsWith(MARK + " ", newline + 1))
            throw new IllegalArgumentException("原型只允许声明一个自定义 View");
        return name;
    }
}
