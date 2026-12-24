package com.nekolaska.ide

/** Linear scan for the changed line range. Keep only a bounded preview, even for generated files. */
internal object HistoryDiff {
    private const val MAX_LINES = 24
    private const val MAX_COLUMNS = 160

    fun preview(current: String, snapshot: String): String {
        if (current == snapshot) return "与当前缓冲相同"
        var prefix = 0
        var start = 0
        var line = 1
        while (prefix < minOf(current.length, snapshot.length) && current[prefix] == snapshot[prefix]) {
            if (current[prefix++] == '\n') { start = prefix; line++ }
        }
        var a = current.length
        var b = snapshot.length
        var endA = a
        var endB = b
        while (a > start && b > start && current[a - 1] == snapshot[b - 1]) {
            a--
            b--
            if ((a == start || current[a - 1] == '\n') && (b == start || snapshot[b - 1] == '\n')) {
                endA = a
                endB = b
            }
        }
        return buildString {
            append("从第 $line 行开始\n− 当前内容\n+ 历史版本\n")
            fun block(text: String, end: Int, marker: String) {
                var offset = start
                var shown = 0
                while (offset < end && shown++ < MAX_LINES) {
                    val next = text.indexOf('\n', offset).takeIf { it >= 0 } ?: end
                    val limit = minOf(offset + MAX_COLUMNS, next)
                    val safe = if (limit < next && text[limit - 1].isHighSurrogate()) limit - 1 else limit
                    append(marker).append(text.substring(offset, safe).replace("\r", "␍"))
                    if (safe < next) append("…（行已截断）")
                    if (next < end) append("↵")
                    append('\n')
                    offset = next + 1
                }
                if (offset < end) append("…（其余行已省略）\n")
            }
            block(current, endA, "− ")
            block(snapshot, endB, "+ ")
        }
    }
}
