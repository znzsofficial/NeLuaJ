package com.nekolaska.ide

import com.nekolaska.ide.EditorBar.Action

/** Keep frequently used commands visible, without hiding overflow behind a horizontal swipe. */
internal class EditorActions(
    slots: Int, lua: Boolean, layout: Boolean, topUndo: Boolean = false, json: Boolean = false,
    config: Boolean = false, bottomFind: Boolean = false
) {
    enum class Scene(val title: String) {
        EDIT("编辑与格式化"), CODE("代码与重构"), FILE("文件与历史"), PROJECT("工程管理"), SETTINGS("设置与帮助")
    }

    private val structured = json || config

    val visible = buildList {
        if (!topUndo) add(Action.UNDO)
        if (!bottomFind) add(Action.FIND)
        add(Action.REDO)
        if (lua) add(Action.COMMENT)
        add(Action.PACK)
        if (lua || structured) add(Action.FORMAT)
        add(Action.CHECK)
    }.take(slots.coerceAtLeast(0))

    val groups = linkedMapOf(
        Scene.EDIT to buildList {
            add(Action.UNDO)
            add(Action.REDO)
            add(Action.FIND)
            if (lua) add(Action.COMMENT)
            if (lua || structured) add(Action.FORMAT)
        },
        Scene.CODE to buildList {
            if (structured) add(Action.JSON_TREE)
            if (lua && layout) addAll(listOf(Action.LAYOUT, Action.PREVIEW))
            if (lua) addAll(listOf(Action.OUTLINE, Action.DEFINITION, Action.REFERENCES))
            add(Action.RETURN)
            if (lua) addAll(listOf(Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT))
        },
        Scene.FILE to listOf(Action.SAVE, Action.SAVE_ALL, Action.FILES, Action.HISTORY, Action.COPY, Action.RELOAD, Action.BACK),
        Scene.PROJECT to buildList {
            add(Action.RUN)
            add(Action.PACK)
            if (lua) addAll(listOf(Action.DEBUG, Action.DEBUG_PLAIN))
            addAll(listOf(Action.CHECK, Action.ISSUES, Action.OUTPUT, Action.RESOURCES, Action.CONFIG, Action.DEPENDENCIES))
        },
        Scene.SETTINGS to buildList {
            if (lua) add(Action.SYMBOL_HELP)
            addAll(listOf(Action.API, Action.PREFERENCES, Action.HELP))
        }
    )

    // Search uses the full catalogue so a scene matches its shortcuts too.
    val toolbar = buildList {
        add(Action.FILES)
        if (topUndo) add(Action.UNDO)
        add(Action.RUN)
        if (bottomFind) add(Action.FIND)
        addAll(visible)
    }

    val quick = buildList {
        add(Action.SAVE)
        when {
            lua && layout -> addAll(listOf(Action.LAYOUT, Action.PREVIEW))
            lua -> addAll(listOf(Action.PACK, Action.DEBUG))
            config -> addAll(listOf(Action.CONFIG, Action.JSON_TREE))
            json -> addAll(listOf(Action.JSON_TREE, Action.FORMAT))
            else -> addAll(listOf(Action.PACK, Action.CHECK))
        }
        add(Action.FIND)
        if (layout || config) add(Action.PACK)
        if (lua && !layout) addAll(listOf(Action.OUTPUT, Action.CHECK, Action.OUTLINE))
        addAll(listOf(Action.CHECK, Action.PACK, Action.HISTORY, Action.OUTPUT, Action.COPY))
    }.distinct().filterNot { it in toolbar }.take(4)

    fun shortLabel(action: Action) = when (action) {
        Action.SAVE -> "保存"
        Action.COPY -> "另存为"
        Action.PREVIEW -> "预览"
        Action.LAYOUT -> "布局"
        Action.DEBUG -> "调试"
        Action.PACK -> "打包"
        Action.CONFIG -> "配置"
        Action.JSON_TREE -> "JSON 树"
        Action.FORMAT -> "格式化"
        Action.FIND -> "查找"
        Action.OUTLINE -> "大纲"
        Action.CHECK -> "检查"
        Action.HISTORY -> "历史"
        Action.OUTPUT -> "输出"
        else -> error("Missing shortcut label: $action")
    }

    fun menuGroups(shortcuts: List<Action>) = groups.mapValues { (_, commands) ->
        commands - shortcuts - toolbar
    }
}

/** Height excludes mounted panels and IME insets. Keep the source usable in split screen. */
internal class EditorRoom(
    width: Int, height: Int, ime: Boolean, symbols: Boolean, panel: Boolean = false, showSymbols: Boolean = ime,
    tabCount: Int = 2, issueWidth: Int = 48, locationWidth: Int = 64, apiWidth: Int = 0,
    wide: Boolean = false
) {
    // Leave at least 80dp for source below the 56dp bar, even in landscape with IME.
    val attachment = height >= 184 && !panel && width >= 144
    val tabs = tabCount > 1 && height >= (if (attachment) 232 else 184)
    val undo = wide && width >= 336
    val issues = if (issueWidth > 0) issueWidth.coerceIn(48, 72) else 0
    private val reserve = if (symbols) 96 else 48
    private val lookup = if (width - issues >= reserve + 48 + apiWidth) apiWidth else 0
    val location = locationWidth.coerceIn(48, (width - issues - reserve - lookup).coerceIn(48, 112))
    private val room = width - issues - location
    val keys = attachment && symbols && room >= 96
    val showingSymbols = keys && showSymbols
    private val remaining = room - if (keys) 48 else 0
    val api = attachment && apiWidth > 0 && remaining >= apiWidth + 48
    private val commands = remaining - if (api) apiWidth else 0
    val find = showingSymbols && commands >= 144
    val slots = if (!attachment || showingSymbols) 0 else (commands / 48).coerceIn(0, 7)
}
