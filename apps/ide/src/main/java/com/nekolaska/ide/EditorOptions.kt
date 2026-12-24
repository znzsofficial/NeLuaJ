package com.nekolaska.ide

internal enum class EditorGroup(val title: String) {
    DISPLAY("文字与显示"), INPUT("缩进与输入"), MOTION("光标与滚动"), ANALYSIS("代码辅助")
}

/** Keep stored numbers distinct from spinner positions and preserve the original boolean keys. */
internal enum class EditorOption(
    val group: EditorGroup, val key: String, val label: String,
    val initial: Int, val choices: List<Int> = emptyList(), val unit: String = ""
) {
    SIZE(EditorGroup.DISPLAY, "size", "字号", 15, (11..26).toList(), "sp"),
    SPACING(EditorGroup.DISPLAY, "linePercent", "行距", 110, (100..160 step 10).toList(), "%"),
    NUMBERS(EditorGroup.DISPLAY, "numbers", "显示行号", 1),
    CURRENT(EditorGroup.DISPLAY, "currentLine", "高亮当前行", 1),
    WRAP(EditorGroup.DISPLAY, "wrap", "自动换行", 0),
    SPACES(EditorGroup.DISPLAY, "spaces", "显示空白字符", 0),
    WIDTH(EditorGroup.INPUT, "width", "Tab 宽度", 4, (1..8).toList(), " 格"),
    TABS(EditorGroup.INPUT, "tabs", "使用制表符缩进", 0),
    GUIDES(EditorGroup.INPUT, "guides", "缩进辅助线", 1),
    BRACKETS(EditorGroup.INPUT, "brackets", "高亮配对括号", 1),
    SYMBOLS(EditorGroup.INPUT, "symbols", "底部符号栏", 1),
    CURSOR(EditorGroup.MOTION, "cursorWidth", "光标宽度", 2, listOf(1, 2, 3, 4), "dp"),
    BLINK(EditorGroup.MOTION, "blink", "闪烁间隔", 500, listOf(0, 350, 500, 750, 1000), " ms"),
    ANIMATE(EditorGroup.MOTION, "animate", "光标动画", 0),
    FLING(EditorGroup.MOTION, "fling", "惯性滚动", 1),
    OVERSCROLL(EditorGroup.MOTION, "overScroll", "边缘回弹", 0),
    SCALE(EditorGroup.MOTION, "scalable", "双指缩放字号", 1),
    AUTO_COMPLETION(EditorGroup.ANALYSIS, "autoCompletion", "输入时显示补全", 1),
    DELAY(EditorGroup.ANALYSIS, "delay", "补全延迟", 65, listOf(35, 50, 65, 90, 120, 150, 180), " ms"),
    ADVICE(EditorGroup.ANALYSIS, "advice", "语义提示", 2, listOf(0, 1, 2));

    fun title(value: Int): String = when {
        this == ADVICE -> listOf("仅错误", "隐藏未使用", "全部")[value]
        this == BLINK && value == 0 -> "不闪烁"
        else -> "$value$unit"
    }

    fun read(raw: Map<String, *>): Int {
        val value = raw[key]
        if (choices.isEmpty()) return if (value is Boolean) (if (value) 1 else 0) else initial
        if (this == ADVICE && value == null && raw["suggest"] == false) return 0
        return (value as? Int)?.takeIf { it in choices } ?: initial
    }
}

internal class EditorOptions(raw: Map<String, *>) {
    private val values = EditorOption.values().associateWith { it.read(raw) }.toMutableMap()
    operator fun get(option: EditorOption) = values.getValue(option)
    fun enabled(option: EditorOption) = this[option] != 0
    fun adjacent(option: EditorOption, direction: Int): Int? {
        val values = option.choices
        return values.getOrNull(values.indexOf(this[option]) + direction)
    }
    operator fun set(option: EditorOption, value: Int) {
        require(if (option.choices.isEmpty()) value in 0..1 else value in option.choices)
        values[option] = value
    }
    fun reset(group: EditorGroup) {
        for (option in values.keys) if (option.group == group) this[option] = option.initial
    }

    fun sample(): String {
        val spaces = enabled(EditorOption.SPACES)
        val width = this[EditorOption.WIDTH]
        val indent = when {
            !spaces -> " ".repeat(width)
            enabled(EditorOption.TABS) -> "→".padEnd(width)
            else -> "·".repeat(width)
        }
        return listOf("local function greet(name)", indent + "return name ?? \"NeLua\"", "end")
            .mapIndexed { i, line -> if (enabled(EditorOption.NUMBERS)) "${i + 1}  $line" else line }
            .joinToString("\n")
    }
}
