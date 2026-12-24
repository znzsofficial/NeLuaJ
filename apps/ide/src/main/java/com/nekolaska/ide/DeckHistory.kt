package com.nekolaska.ide

import com.nekolaska.io.AtomicFile
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.security.MessageDigest

/** Private, replaceable navigation hints. EditorDocuments alone owns recovery text. */
internal class DeckHistory(directory: File, private val root: File, identity: ProjectIdentity? = null) {
    data class Row(val file: File, val selected: Boolean, val fingerprint: String, val anchor: Int, val caret: Int)

    private val path: java.nio.file.Path

    init {
        val workspace = FileMutationEngine.path(root.path)
        val state = FileMutationEngine.path(directory.path)
        require(!state.startsWith(workspace) && !workspace.startsWith(state))
        path = state.resolve((identity?.key ?: digest(workspace.toString())) + ".tabs")
    }

    // Allowed file names contain no control characters, so each line can be
    // validated independently, even if another line is corrupt.
    fun load(): List<Row> {
        val bytes = read() ?: return emptyList()
        var start = 0
        fun nextLine(): String? {
            var end = start
            while (end < bytes.size && bytes[end] != 10.toByte()) end++
            val line = FileMutationEngine.decodeUtf8(bytes.copyOfRange(start, end))
            start = end + 1
            return line
        }
        if (nextLine() != HEADER) return emptyList()
        val rows = mutableListOf<Row>()
        while (start < bytes.size && rows.size < DocumentDeck.LIMIT) {
            val line = nextLine() ?: continue
            val parts = line.split('\t', limit = 5)
            if (parts.size != 5 || (parts[0] != "0" && parts[0] != "1") || !HASH.matches(parts[1])) continue
            val anchor = parts[2].toIntOrNull()?.takeIf { it >= 0 } ?: continue
            val caret = parts[3].toIntOrNull()?.takeIf { it >= 0 } ?: continue
            if (!EditorDocumentTree.allowedPath(parts[4])) continue
            val file = root.resolve(parts[4])
            if (rows.none { it.file == file }) rows.add(Row(file, parts[0] == "1", parts[1], anchor, caret))
        }
        return rows
    }

    fun save(deck: DocumentDeck) {
        val data = buildString {
            appendLine(HEADER)
            for (entry in deck.entries) {
                val relative = entry.file.relativeTo(root).invariantSeparatorsPath
                require(EditorDocumentTree.allowedPath(relative))
                append(if (deck.current(entry)) "1\t" else "0\t")
                append(entry.fingerprint).append('\t').append(entry.anchor).append('\t')
                append(entry.caret).append('\t').appendLine(relative)
            }
        }
        val bytes = data.toByteArray()
        require(bytes.size <= MAX_BYTES)
        if (bytes.contentEquals(read())) return
        AtomicFile.replaceBytesOrThrow(FileMutationEngine.path(path.toString()).toString(), bytes)
    }

    private fun read(): ByteArray? = try {
        FileMutationEngine.readFileBytes(FileMutationEngine.path(path.toString()), MAX_BYTES)
    } catch (_: Exception) { null }

    companion object {
        private const val HEADER = "NeLuaTabs-1"
        private const val MAX_BYTES = com.nekolaska.io.EditorDocuments.TAB_MANIFEST_BYTES
        private val HASH = Regex("[0-9a-f]{64}")
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
