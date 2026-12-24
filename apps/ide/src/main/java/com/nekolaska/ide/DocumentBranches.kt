package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentTree.Entry
import java.io.File

/** Presentation cache only. Every read and mutation still goes through EditorDocuments. */
internal class DocumentBranches(val root: File, private val limit: Int = 8192) {
    data class Row(val entry: Entry, val depth: Int, val expanded: Boolean)
    private val children = linkedMapOf<File, List<Entry>>()
    private var count = 0
    var folder = root
        private set

    fun expanded(file: File) = file in children

    fun pathTo(folder: File): List<File> {
        val path = mutableListOf<File>()
        var current = folder
        while (current != root) {
            path += current
            current = requireNotNull(current.parentFile)
        }
        path += root
        return path.asReversed()
    }

    fun select(directory: File) {
        require(expanded(directory))
        folder = directory
    }

    fun visible(directory: File) = directory == root ||
        directory.parentFile?.let { children[it] }?.any { it.directory && it.file == directory } == true

    fun show(directory: File, entries: List<Entry>) {
        require(visible(directory)) { "目录已改变，请刷新" }
        val previous = children[directory]
        val next = count - (previous?.size ?: 0) + entries.size
        check(next <= limit) { "展开项过多，请先收起部分目录" }
        count = next
        children[directory] = entries
        if (previous != null) {
            val present = entries.filter { it.directory }.mapTo(hashSetOf()) { it.file }
            previous.filter { it.directory && it.file !in present }.forEach { collapse(it.file) }
        }
    }

    fun collapse(directory: File) {
        val removed = children.remove(directory) ?: return
        count -= removed.size
        removed.forEach { if (it.directory) collapse(it.file) }
        if (folder == directory) folder = directory.parentFile.takeIf { it in children } ?: root
    }

    /** An outgoing move must also disappear from the source branch when focus follows its destination. */
    fun removed(file: File) {
        val parent = file.parentFile ?: return
        val entries = children[parent] ?: return
        val remaining = entries.filterNot { !it.directory && it.file == file }
        count -= entries.size - remaining.size
        children[parent] = remaining
    }

    fun rows(): List<Row> {
        val result = ArrayList<Row>(count)
        fun append(directory: File, depth: Int) {
            for (item in children[directory].orEmpty()) {
                val open = item.directory && expanded(item.file)
                result += Row(item, depth, open)
                if (open) append(item.file, depth + 1)
            }
        }
        append(root, 0)
        return result
    }
}
