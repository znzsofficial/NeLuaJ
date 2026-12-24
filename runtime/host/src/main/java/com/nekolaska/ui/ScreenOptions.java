package com.nekolaska.ui;

import org.luajvm.core.*;

/** Pure argument decoding. Never evaluate metamethods while inspecting an options table. */
record ScreenOptions(LuaTable layout, String title, boolean toolbar, boolean back) {
    static ScreenOptions read(Varargs args, String defaultTitle, boolean child) {
        LuaTable first = args.checktable(1);
        LuaValue layout = first.rawget(LuaValue.valueOf("layout"));
        if (layout.isnil()) {
            if (args.narg() > 3) throw new LuaError("screen.show(layout[, title[, toolbar]])");
            return new ScreenOptions(first, title(args.arg(2), defaultTitle), flag(args.arg(3), true), child);
        }
        if (args.narg() != 1) throw new LuaError("screen.show 选项表须单独传入");
        LuaValue[] pair = new LuaValue[2];
        LuaValue key = LuaValue.NIL;
        while (first.nextEntryOnStack(key, pair, 0) != 0) {
            key = pair[0];
            switch (key.checkJavaString()) {
                case "layout", "title", "toolbar", "back" -> {}
                default -> throw new LuaError("未知 screen.show 选项 " + key.checkJavaString());
            }
        }
        return new ScreenOptions(layout.checktable(), title(first.rawget(LuaValue.valueOf("title")), defaultTitle),
                flag(first.rawget(LuaValue.valueOf("toolbar")), true),
                flag(first.rawget(LuaValue.valueOf("back")), child));
    }

    private static String title(LuaValue value, String fallback) {
        return value.isnil() ? fallback : value.checkJavaString();
    }

    private static boolean flag(LuaValue value, boolean fallback) {
        return value.isnil() ? fallback : value.checkboolean();
    }
}
