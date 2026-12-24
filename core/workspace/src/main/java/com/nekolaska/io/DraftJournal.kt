package com.nekolaska.io

import com.nekolaska.io.EditorDocumentStore.Record
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Called under EditorDocuments' shared lock. One bounded undo image per slot; the
 * manifest contains only relative paths and transaction-owned revision IDs. */
internal class DraftJournal(
    private val path: (String) -> Path,
    private val load: (String) -> Record?,
    private val put: (String, Record?) -> Unit,
    private val read: (Path, Int) -> String?,
    private val backup: (Path, String, Record) -> Unit,
    private val restore: (Path, String) -> Record?
) {
    class Change(val name: String, val prior: Record?, val next: Record)
    class Hints(val id: String, val names: List<String>)
    private class Row(val name: String, val revision: String, val exists: Boolean)
    private class Batch(val id: String, val rows: List<Row>, val raw: String)
    private val pending get() = path("draft-batch.pending")
    private val completed get() = path("draft-batch.tabs")
    private fun slot(i: Int) = path("draft-batch.$i.before")

    private fun manifest(file: Path): Batch? {
        val raw = read(file, EditorDocuments.TAB_MANIFEST_BYTES) ?: return null
        val lines = raw.split('\n')
        require(lines.size in 2..(EditorDocuments.MAX_OPEN + 1) && UUID.fromString(lines.first()).toString() == lines.first()) { "草稿批次记录损坏" }
        val rows = lines.drop(1).map { line ->
            val parts = line.split('\t', limit = 3)
            require(parts.size == 3 && parts[0] in listOf("0", "1") &&
                UUID.fromString(parts[1]).toString() == parts[1] && EditorDocumentTree.allowedPath(parts[2]))
            Row(parts[2], parts[1], parts[0] == "1")
        }
        require(rows.distinctBy { it.name }.size == rows.size)
        return Batch(lines.first(), rows, raw)
    }

    fun hints(): Hints? {
        val batch = manifest(completed) ?: return null
        return Hints(batch.id, batch.rows.mapNotNull { row ->
            val state = load(row.name)
            row.name.takeIf { state?.draft != null && state.revision == row.revision }
        })
    }

    fun acknowledge(id: String) {
        // A failed cleanup must not leave a pending manifest without its commit marker.
        recover()
        if (manifest(completed)?.id == id) Files.deleteIfExists(completed)
    }

    private fun clear() {
        // Never remove a backup until the manifest has been retired.
        Files.deleteIfExists(pending)
        for (i in 0 until EditorDocuments.MAX_OPEN) try { Files.deleteIfExists(slot(i)) } catch (_: IOException) { }
    }

    private fun rollback(batch: Batch) {
        val failures = mutableListOf<Exception>()
        for (i in batch.rows.indices.reversed()) try {
            val row = batch.rows[i]
            // Also makes recovery restartable after a second interruption. Never
            // replace a newer private record, even if its text is byte-identical.
            if (load(row.name)?.revision != row.revision) continue
            val prior = if (!row.exists) null else {
                restore(slot(i), row.name) ?: throw IOException("缺少 ${row.name} 的草稿备份，已保留恢复记录")
            }
            put(row.name, prior)
        } catch (failure: Exception) {
            // A single unreadable slot must not prevent restoring the other drafts.
            failures.add(failure)
        }
        if (failures.isNotEmpty()) throw IOException("部分草稿待恢复，请重新打开工程").apply {
            failures.forEach { addSuppressed(it) }
        }
        clear()
    }

    fun recover() {
        val batch = manifest(pending) ?: return
        if (manifest(completed)?.id == batch.id) clear()
        else if (batch.rows.all { load(it.name)?.revision == it.revision }) {
            AtomicFile.replaceBytesOrThrow(completed.toString(), batch.raw.toByteArray())
            clear()
        } else rollback(batch)
    }

    fun publish(rows: List<Change>, afterWrite: (Int) -> Unit): String {
        require(rows.size in 1..EditorDocuments.MAX_OPEN && rows.distinctBy { it.name }.size == rows.size)
        recover()
        val id = UUID.randomUUID().toString()
        val raw = buildString {
            append(id)
            for ((i, row) in rows.withIndex()) {
                require(EditorDocumentTree.allowedPath(row.name) && row.next.revision != row.prior?.revision)
                if (load(row.name) != row.prior) throw EditorDocumentConflict("草稿已变化，请重新核对")
                row.prior?.let { backup(slot(i), row.name, it) }
                append('\n').append(if (row.prior == null) '0' else '1')
                append('\t').append(row.next.revision).append('\t').append(row.name)
            }
        }.toByteArray()
        require(raw.size <= EditorDocuments.TAB_MANIFEST_BYTES)
        AtomicFile.replaceBytesOrThrow(pending.toString(), raw)
        val batch = requireNotNull(manifest(pending))
        try {
            for ((i, row) in rows.withIndex()) {
                // A previous slot may have taken time to sync. Never replace a newly occupied path.
                if (load(row.name) != row.prior) throw EditorDocumentConflict("草稿已变化，请重新核对")
                put(row.name, row.next)
                afterWrite(i)
            }
            AtomicFile.replaceBytesOrThrow(completed.toString(), raw)
        } catch (failure: Exception) {
            val committed = try {
                val published = manifest(completed)?.id == id
                if (!published) rollback(batch)
                published
            } catch (restoreFailure: Exception) {
                failure.addSuppressed(restoreFailure)
                throw IOException("草稿恢复未完成，请重新打开工程", failure)
            }
            if (!committed) throw failure
        }
        // The committed hint is durable even if cleanup has to wait until restart.
        try { clear() } catch (_: IOException) { }
        return id
    }
}
