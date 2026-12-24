package com.nekolaska.ide

import com.nekolaska.editor.EditorDiagnostics
import com.nekolaska.editor.NeLuaRun
import java.io.File

/** Surround the actual edit, which can be far from the diagnostic (e.g. a missing end). */
internal fun EditorDiagnostics.Fix.preview(source: CharSequence): Pair<String, String>? {
    if (start !in 0..source.length || expected.length > source.length - start || replacement == expected)
        return null
    val end = start + expected.length
    fun boundary(index: Int): Boolean = index == 0 || index == source.length ||
        !(Character.isSurrogatePair(source[index - 1], source[index]) ||
            source[index - 1] == '\r' && source[index] == '\n')
    if (!boundary(start) || !boundary(end) || !expected.contentEquals(source.subSequence(start, end)))
        return null
    var left = start
    var right = end
    while (left > 0 && start - left < 48 && source[left - 1] !in "\r\n") left--
    while (right < source.length && right - end < 48 && source[right] !in "\r\n") right++
    if (!boundary(left)) left--
    if (!boundary(right)) right++
    val prefix = (if (left > 0 && source[left - 1] !in "\r\n") "…" else "") + source.subSequence(left, start)
    val suffix = source.subSequence(end, right).toString() +
        (if (right < source.length && source[right] !in "\r\n") "…" else "")
    return (prefix + expected + suffix) to (prefix + replacement + suffix)
}

/** Only structured targets carry navigation authority. Never infer a path or
 * offset from diagnostic prose, which can contain arbitrary source strings. */
internal class ProblemRows(val title: String, val rows: List<Row>) {
    class Row(val label: String, val detail: String, val location: NeLuaRun.Location?, val error: Boolean = false,
              val fix: EditorDiagnostics.Fix? = null) {
        // Identical text in another analysis does not authorize an old action.
        fun currentFix(file: File?, items: List<EditorDiagnostics.Problem>?): EditorDiagnostics.Fix? {
            val action = fix ?: return null
            if (location == null || file?.path != location.path) return null
            return action.takeIf { items?.any { it.offset == location.offset && it.fix === action } == true }
        }
    }

    // A full project report is readable but has no structured location.
    val locations = rows.count { it.location != null }
    val errors = rows.count { it.error }

    // A snapshot recreates output rows. Reuse only unchanged events from the same launch.
    // Diagnostics always keep their own references, including the exact Fix instance.
    fun outputRows(previous: List<Row>, previousRun: Long?, run: Long): List<Row> {
        if (previousRun != run || previous.isEmpty()) return rows
        val byLabel = previous.associateBy { it.label }
        return rows.map { next ->
            byLabel[next.label]?.takeIf {
                it.detail == next.detail && it.location === next.location && it.error == next.error && it.fix === next.fix
            } ?: next
        }
    }

    data class Submission(val id: Long, val generation: Long, val run: Long?) {
        fun current(latest: Long, opened: Long, activeRun: Long?, expanded: Boolean) =
            expanded && id == latest && generation == opened && run == activeRun
    }

    data class Anchor(val row: Row, val offset: Int, val run: Long?, val following: Boolean) {
        fun indexIn(rows: List<Row>, currentRun: Long?): Int? {
            if (run != currentRun) return null
            if (run == null) return rows.indexOf(row).takeIf { it >= 0 }
            // Event numbers survive eviction and the addition of the stale-location suffix.
            val event = row.label.substringBefore(' ')
            return rows.indexOfFirst { it.label.substringBefore(' ') == event }.takeIf { it >= 0 }
        }

        fun position(rows: List<Row>, currentRun: Long?): Pair<Int, Int>? {
            if (run != currentRun || rows.isEmpty()) return null
            if (following && run != null) return rows.lastIndex to 0
            val index = indexIn(rows, currentRun) ?: return 0 to 0
            return index to offset
        }
    }

    companion object {
        fun file(file: File, items: List<EditorDiagnostics.Problem>) = ProblemRows(
            "本文件有 ${items.size} 个问题",
            items.map { item ->
                val label = item.label.substringBefore("    ", "")
                Row(label.ifEmpty { file.name }, item.label.substringAfter("    "),
                    NeLuaRun.Location(file.path, 1, null, item.offset), item.error, item.fix)
            }
        )

        fun project(root: File, file: File, report: String, hit: NeLuaRun.Location?, detail: String?,
                    members: List<EditorDiagnostics.MissingMember>): ProblemRows {
            val rows = mutableListOf<Row>()
            if (hit != null) {
                val path = File(hit.path).relativeTo(root).invariantSeparatorsPath
                rows += Row("$path:${hit.line}", detail ?: report, hit, error = true)
            }
            val path = file.relativeTo(root).invariantSeparatorsPath
            for (item in members) {
                rows += Row("$path:${item.line}", "${item.relative} 没有导出 ${item.symbol}()",
                    NeLuaRun.Location(file.path, item.line, null, item.offset))
            }
            val title = if (rows.isEmpty()) "工程检查" else "工程检查可定位 ${rows.size} 处"
            rows += Row("完整报告", report, null)
            return ProblemRows(title, rows)
        }
    }
}
