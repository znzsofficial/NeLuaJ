package com.nekolaska.ide

import com.nekolaska.io.EditorDocuments
import java.io.File

internal class ProjectReplacement(val term: String, val replacement: String, val exact: Boolean, val word: Boolean,
                                  private val restrict: ProjectTextSearch.Scope? = null) {
    init {
        require(replacement.length <= 4096) { "替换内容最多 4096 个字符" }
        EditorDocuments.validate(replacement)
    }

    fun scan(root: File, overlays: Map<File, String>) =
        ProjectTextSearch.find(root, overlays, term, exact, word, restrict).complete()
            .also { restrict?.checkHits(root, it) }

    class Preview(val request: ProjectReplacement, val entries: List<DocumentDeck.Entry>,
                  val hits: List<ProjectTextSearch.Hit>, val pins: Map<File, EditorDocuments.DraftPin>) {
        val groups = hits.groupBy { File(it.location.path) }
        val opened = entries.map { it.file }.toSet()
        val available = DocumentDeck.LIMIT - entries.size
        val atomic = request.restrict?.atomic == true

        init {
            if (atomic) require(groups.keys.count { it !in opened } <= available) {
                "此重构需要同时打开所有相关文件，请先关闭无关标签或减少工程引用"
            }
        }

        fun checkSelection(files: Set<File>) {
            require(files.isNotEmpty() && groups.keys.containsAll(files)) { "请选择文件" }
            require(!atomic || files == groups.keys) { "为保持引用一致，必须同时应用全部修改" }
            require(files.count { it !in opened } <= available) { "还可打开 $available 个文件，请减少选择或关闭标签" }
        }
    }

    class Edit(val text: String, val anchor: Int, val caret: Int)

    fun edit(text: String, hits: List<ProjectTextSearch.Hit>, anchor: Int, caret: Int): Edit {
        var from = 0
        val result = buildString {
            for (hit in hits) {
                append(text, from, hit.start)
                append(replacement)
                from = hit.end
            }
            append(text, from, text.length)
        }
        fun mapped(position: Int): Int {
            var at = position.coerceIn(0, text.length)
            for (hit in hits) {
                if (position <= hit.start) break
                at += replacement.length - (minOf(position, hit.end) - hit.start)
            }
            return if (at in 1 until result.length && (result[at].isLowSurrogate() ||
                result[at - 1] == '\r' && result[at] == '\n')) at + 1 else at
        }
        return Edit(result, mapped(anchor), mapped(caret))
    }
}
