package com.nekolaska.home

import com.nekolaska.config.JsonSyntax
import com.nekolaska.io.AtomicFile
import com.nekolaska.io.FileMutationEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/** Actual project opens, never directory mtimes. Pass the full LuaKV file path.
 * All entry points perform disk IO and belong on a worker thread. */
class HomeProjectHistory(private val path: String) {
    data class Record(val path: String, val openedAt: Long)

    class Snapshot internal constructor(val records: List<Record>, val error: String? = null) {
        val count get() = records.size
        fun recordAt(index: Int) = records[index]
    }

    private companion object {
        const val LIMIT = 30
        const val MAX_BYTES = 256 * 1024
        const val CORRUPT = "recent_corrupt"
        const val WRITE_FAILED = "recent_write_failed"
        // Different pages and Lua states construct different objects for the same key.
        val writers = Any()
        val separators = Regex("[/\\\\]+")

        fun normalize(value: String): String? {
            if (value.isEmpty() || value.length > 4096 || value.any { it == '\u0000' || it == '\n' || it == '\r' })
                return null
            val name = value.replace(separators, "/").removeSuffix("/")
            if (!name.startsWith('/') && !File(name).isAbsolute) return null
            if (name.split('/').any { it == "." || it == ".." } || !Charsets.UTF_8.newEncoder().canEncode(name))
                return null
            return name
        }
    }

    /** A missing primary may be an interrupted older LuaKV replacement. Reading a
     * backup does not rename it over a file another page has just published. */
    private fun current(): FileMutationEngine.Observation {
        fun inspect(file: String) = FileMutationEngine.inspect(file, null, MAX_BYTES, allowDirectory = false)
        val primary = inspect(path)
        return if (primary.kind == "missing") inspect("$path.bak") else primary
    }

    private fun decode(bytes: ByteArray?): Snapshot {
        if (bytes == null) return Snapshot(emptyList())
        val invalid = Snapshot(emptyList(), CORRUPT)
        val text = FileMutationEngine.decodeUtf8(bytes) ?: return invalid
        if (JsonSyntax.check(text, { false }, MAX_BYTES, true)?.line != 0) return invalid
        return try {
            val wrapper = JSONObject(text.removePrefix("\uFEFF"))
            if (wrapper.length() != 1) return invalid
            val payload = wrapper.opt("v")
            // Legacy json.encode turns an empty Lua table into {}.
            if (payload is JSONObject && payload.length() == 0) return Snapshot(emptyList())
            if (payload !is JSONArray || payload.length() > LIMIT) return invalid
            val records = ArrayList<Record>(payload.length())
            for (i in 0 until payload.length()) {
                val row = payload.getJSONObject(i)
                val key = normalize(row.opt("path") as? String ?: return invalid) ?: return invalid
                if (row.length() != (if (row.has("openedAt")) 2 else 1)) return invalid
                val time = when (val raw = row.opt("openedAt")) {
                    null -> 0L
                    is Number, is String -> raw.toString().toBigDecimal().longValueExact()
                    else -> return invalid
                }
                if (time < 0) return invalid
                records.add(Record(key, time))
            }
            Snapshot(records.sortedByDescending { it.openedAt }.distinctBy { it.path })
        } catch (_: Exception) {
            invalid
        }
    }

    fun list(): Snapshot = try {
        decode(current().bytes)
    } catch (_: Exception) {
        Snapshot(emptyList(), "read_failed")
    }

    /** Mutators return null on success or a stable error key for the rename journal. */
    @JvmOverloads fun record(path: String, openedAt: Long = System.currentTimeMillis()): String? {
        val key = normalize(path) ?: return WRITE_FAILED
        if (openedAt < 0) return WRITE_FAILED
        return update { rows ->
            val time = maxOf(openedAt, rows.firstOrNull { it.path == key }?.openedAt ?: 0)
            (listOf(Record(key, time)) + rows.filterNot { it.path == key })
                .sortedByDescending { it.openedAt }.take(LIMIT)
        }
    }

    fun rename(oldPath: String, newPath: String): String? {
        val old = normalize(oldPath) ?: return WRITE_FAILED
        val new = normalize(newPath) ?: return WRITE_FAILED
        if (old == new) return null
        return update { rows ->
            if (rows.none { it.path == old }) return@update rows
            // Newest first, so duplicate destinations retain the newer timestamp.
            rows.map { if (it.path == old) it.copy(path = new) else it }.distinctBy { it.path }
        }
    }

    /** Replay a managed move without adopting an unrelated previous occupant's recent time. */
    internal fun relocate(oldPath: String, newPath: String, openedAt: Long?): String? {
        val old = normalize(oldPath) ?: return WRITE_FAILED
        val new = normalize(newPath) ?: return WRITE_FAILED
        return update { rows ->
            val kept = rows.filterNot { it.path == old || it.path == new }
            if (openedAt == null) kept else (listOf(Record(new, openedAt)) + kept)
                .sortedByDescending { it.openedAt }.take(LIMIT)
        }
    }

    private fun update(change: (List<Record>) -> List<Record>): String? = synchronized(writers) {
        try {
            val target = FileMutationEngine.path(path)
            Files.createDirectories(target.parent)
            // Keep a stable lock inode across AtomicFile's rename. A busy peer
            // must not let a project rename continue with unmodified history.
            val lock = target.resolveSibling(".${target.fileName}.lock")
            FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                val lease = channel.tryLock() ?: return WRITE_FAILED
                lease.use {
                    val previous = current()
                    val snapshot = decode(previous.bytes)
                    snapshot.error?.let { return it }
                    val rows = change(snapshot.records)
                    if (rows == snapshot.records) return null
                    val values = JSONArray()
                    rows.forEach { values.put(JSONObject().put("path", it.path).put("openedAt", it.openedAt)) }
                    val data = JSONObject().put("v", values).toString().toByteArray()
                    if (data.size > MAX_BYTES || current().version != previous.version) return WRITE_FAILED
                    AtomicFile.replaceBytesOrThrow(target.toString(), data)
                    null
                }
            }
        } catch (_: Exception) {
            WRITE_FAILED
        }
    }
}
