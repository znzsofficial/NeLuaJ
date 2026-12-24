package com.nekolaska.ide

import com.nekolaska.ide.EditorBar.Action

/** Keep frequently used commands visible, without hiding overflow behind a horizontal swipe. */
internal class EditorActions(slots: Int, lua: Boolean, layout: Boolean, topUndo: Boolean = false, json: Boolean = false) {
    enum class Scene(val title: String) {
        EDIT("编辑"), CODE("代码与重构"), PROJECT("工程与输出"), FILE("文件操作"), SETTINGS("设置与参考")
    }

    // Keep search reachable even when the top row already has Undo and there is only one slot.
    val visible = buildList {
        if (!topUndo) add(Action.UNDO)
        add(Action.FIND)
        add(Action.REDO)
        if (lua) add(Action.COMMENT)
        add(Action.PACK)
        if (lua || json) add(Action.FORMAT)
        add(Action.CHECK)
    }.take(slots.coerceAtLeast(0))

    // Packing stays first in the menu even when the keyboard replaces its toolbar shortcut.
    val quick = buildList {
        add(Action.PACK)
        if (json) add(Action.JSON_TREE)
        if (lua && layout) {
            add(Action.LAYOUT)
            add(Action.PREVIEW)
        }
        if (lua) add(Action.SYMBOL_HELP)
        add(Action.API)
    }

    val groups = linkedMapOf(
        Scene.EDIT to buildList {
            if (!topUndo) add(Action.UNDO)
            add(Action.REDO)
            add(Action.FIND)
            if (lua) add(Action.COMMENT)
            if (lua || json) add(Action.FORMAT)
        },
        Scene.CODE to buildList {
            if (lua) addAll(listOf(Action.OUTLINE, Action.DEFINITION, Action.REFERENCES))
            add(Action.RETURN)
            if (lua) addAll(listOf(Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT))
        },
        Scene.PROJECT to buildList {
            if (lua && !layout) add(Action.DEBUG)
            addAll(listOf(Action.CHECK, Action.ISSUES, Action.OUTPUT, Action.RESOURCES, Action.CONFIG, Action.DEPENDENCIES))
        },
        Scene.FILE to listOf(Action.SAVE_ALL, Action.HISTORY, Action.COPY, Action.RELOAD),
        Scene.SETTINGS to listOf(Action.PREFERENCES, Action.HELP)
    ).mapValues { (_, commands) -> commands - visible }.filterValues { it.isNotEmpty() }
}

/** Height excludes mounted panels and IME insets. Keep the source usable in split screen. */
internal class EditorRoom(
    width: Int, height: Int, ime: Boolean, symbols: Boolean, panel: Boolean = false, showSymbols: Boolean = ime
) {
    val tabs = height >= 208
    val status = height >= 356 && width >= 276 && !panel
    val breadcrumb = height >= 440 && width >= 276 && !panel
    val undo = width >= 332
    val attachment = height >= (if (ime) 272 else 244) && !panel && (!ime || symbols)
    val keys = attachment && symbols
    val showingSymbols = keys && showSymbols
    val slots = if (!attachment || showingSymbols) 0 else (width / 48 - if (keys) 1 else 0).coerceIn(0, 7)
}
