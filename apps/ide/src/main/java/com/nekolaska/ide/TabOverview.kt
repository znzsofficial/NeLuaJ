package com.nekolaska.ide

import java.io.File

/** The popup is a snapshot. A stale row must never select a different file at the same index. */
internal class TabOverview(root: File, tabs: List<DocumentDeck.Tab>, private val revision: Long) {
    private val snapshot = tabs.toList()
    data class Row(val tab: DocumentDeck.Tab, val path: String) {
        val folder = path.substringBeforeLast('/', "工程根目录")
        val status = listOfNotNull(
            if (tab.selected) "当前" else null,
            if (tab.conflict) "磁盘内容已变化" else null,
            if (tab.dirty) "未保存" else null
        ).joinToString("，")
    }

    val rows = snapshot.map { Row(it, it.file.relativeTo(root).invariantSeparatorsPath) }

    fun current(tabs: List<DocumentDeck.Tab>, revision: Long) = this.revision == revision && tabs == snapshot

    companion object {
        // Measure against the entire strip minus the permanent "+" button. Measuring only
        // the scroller would leave the switcher visible after the last overflowing tab closes.
        fun overflows(count: Int, available: Int, minimum: Int) = count > 1 && count * minimum > available
    }
}
