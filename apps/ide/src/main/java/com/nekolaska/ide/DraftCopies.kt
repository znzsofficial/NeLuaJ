package com.nekolaska.ide

import com.nekolaska.io.AtomicFile
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.util.UUID

/** Private escape hatch for simultaneous editors. Never applied automatically to a project. */
internal class DraftCopies(directory: File, private val root: File, identity: ProjectIdentity? = null) {
    data class Copy(val slot: Int, val revision: String, val source: String, val preview: String)
    private val workspace = FileMutationEngine.path(root.path)
    private val state = FileMutationEngine.path(directory.path).also {
        require(!it.startsWith(workspace) && !workspace.startsWith(it))
    }
    private val key = identity?.key ?: DeckHistory.digest(workspace.toString())
    private val owned = mutableMapOf<File, Copy>()
    private fun path(slot: Int) = FileMutationEngine.path(state.resolve("$key.$slot.rescue").toString())
    private fun exists(slot: Int) = !Files.notExists(path(slot), NOFOLLOW_LINKS)
    fun pending() = synchronized(lock) { slots.any(::exists) }

    private fun read(slot: Int): Pair<Copy, String>? {
        require(slot in slots)
        val bytes = try {
            FileMutationEngine.readFileBytes(path(slot), FileMutationEngine.editorSaveLimitBytes() + 4200)
        } catch (_: NoSuchFileException) { return null }
        val parts = requireNotNull(FileMutationEngine.decodeUtf8(bytes)).split('\n', limit = 3)
        require(parts.size == 3 && EditorDocumentTree.allowedPath(parts[1])) { "冲突副本损坏，已保留" }
        return Copy(slot, parts[0], parts[1], parts[2].take(64).replace('\n', ' ')) to parts[2]
    }

    data class Listing(val readable: List<Copy>, val unavailable: Int)

    fun inspect() = synchronized(lock) {
        var unavailable = 0
        val readable = slots.mapNotNull {
            try { read(it)?.first } catch (_: Exception) {
                // Keep the unreadable slot reserved without blocking unrelated drafts.
                unavailable++
                null
            }
        }
        Listing(readable, unavailable)
    }

    fun retain(entry: DocumentDeck.Entry) = synchronized(lock) {
        val relative = entry.file.relativeTo(root).invariantSeparatorsPath
        require(EditorDocumentTree.allowedPath(relative))
        val prior = owned[entry.file]?.let { copy -> read(copy.slot)?.takeIf { it.first == copy } }
        if (prior?.second == entry.text) return@synchronized
        val slot = prior?.first?.slot ?: slots.firstOrNull { !exists(it) }
            ?: error("冲突副本已满，请在文件菜单中另存已有副本")
        val revision = UUID.randomUUID().toString()
        val text = entry.text
        EditorDocuments.validate(text)
        AtomicFile.replaceBytesOrThrow(path(slot).toString(), "$revision\n$relative\n$text".toByteArray())
        owned[entry.file] = Copy(slot, revision, relative, text.take(64).replace('\n', ' '))
    }

    /** Save As may race the next checkpoint. Retire only the text actually published. */
    fun released(file: File, savedText: String): Unit = synchronized(lock) {
        val copy = owned.remove(file) ?: return@synchronized
        try {
            val current = read(copy.slot) ?: return@synchronized
            if (current.first == copy && current.second == savedText) Files.deleteIfExists(path(copy.slot))
        } catch (_: Exception) { /* A duplicate is safer than reporting a failed publication. */ }
    }

    fun export(copy: Copy, docs: EditorDocuments, name: String) = synchronized(lock) {
        val current = read(copy.slot)
        require(current != null && current.first == copy) { "副本已变化，请重新选择" }
        val target = docs.tree.newFile(root, name)
        docs.create(target, current.second)
        try { Files.deleteIfExists(path(copy.slot)) } catch (_: Exception) { }
        target
    }

    private companion object {
        val lock = Any()
        val slots = 0 until DocumentDeck.LIMIT
    }
}
