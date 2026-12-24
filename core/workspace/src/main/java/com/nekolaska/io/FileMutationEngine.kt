package com.nekolaska.io

import com.nekolaska.ktx.io.InitConfigBusyException
import com.nekolaska.ktx.io.InitConfigLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

private typealias Failure = FileMutationFailure

/** Process-wide, token-owned coordinator. Tokens deliberately have no thread affinity.
 *
 * The journal is authoritative; the history index and result files are replayable projections.
 * External writers must also use this coordinator for a strict compare-and-swap guarantee:
 * portable filesystem APIs cannot atomically compare a hash and rename a file.
 */
object FileMutationEngine {
    const val MAX_BYTES = 1572864
    private const val MAX_FILES = 2000
    @Volatile private var owner = ""
    private val ownership = Any()
    private var ownerDirectory: AuthorizedProjectDirectory? = null
    private var pins = 0
    private var releaseRequested = false
    internal var checkpoint: ((String) -> Unit)? = null
    private fun fail(code: String, message: String): Nothing = throw Failure(code, message)
    private fun hit(name: String) { checkpoint?.invoke(name) }
    private fun obj(vararg values: Pair<String, Any?>) = JSONObject().apply {
        values.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
    }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun id() = UUID.randomUUID().toString()
    private fun own(token: String) { if (token.isEmpty() || token != owner) fail("LOCK_REQUIRED", "Invalid transaction token") }

    fun tryAcquire(requestId: String): String = tryAcquire(requestId, null)

    fun tryAcquire(requestId: String, directory: AuthorizedProjectDirectory?): String = synchronized(ownership) {
        if (owner.isNotEmpty()) return@synchronized ""
        owner = id()
        ownerDirectory = directory
        pins = 0
        releaseRequested = false
        owner
    }
    fun release(token: String) = synchronized(ownership) {
        if (token.isNotEmpty() && token == owner) {
            releaseRequested = true
            if (pins == 0) clearOwner()
        }
    }

    private fun clearOwner() {
        ownerDirectory = null
        owner = ""
    }

    /** Keep a timed-out UI prepare's token valid until that callback actually exits.
     * Closing a pin is idempotent; releasing the transaction never releases its pins.
     */
    fun pin(token: String): AutoCloseable = synchronized(ownership) {
        own(token)
        check(!releaseRequested) { "Transaction already released" }
        pins++
        var closed = false
        AutoCloseable {
            synchronized(ownership) {
                if (!closed) {
                    closed = true
                    pins--
                    if (pins == 0 && releaseRequested) clearOwner()
                }
            }
        }
    }

    /** Only the well-known Android shared-storage prefix may be resolved through aliases.
     * Everything below that prefix, including the final component, is checked without following links. */
    internal fun physicalPath(value: String): Path {
        var p = Paths.get(value)
        if (!p.isAbsolute) fail("INVALID_PATH", "Absolute path required")
        if (p.any { it.toString() == ".." }) fail("INVALID_PATH", "Parent traversal is not allowed")
        p = p.normalize()
        val android = (System.getProperty("java.vm.name", "") ?: "").contains("Dalvik", true)
        if (android) {
            val alias = listOf("/sdcard", "/storage/emulated/0").map { Paths.get(it) }
                .firstOrNull { p.startsWith(it) }
            if (alias != null) p = alias.toRealPath().resolve(alias.relativize(p))
        }
        if (p.parent == null) fail("INVALID_PATH", "Filesystem root cannot be mutated")
        return p
    }

    fun rejectLinks(path: Path) {
        var current = path.root
        for (part in path) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) fail("SYMLINK", "Symbolic link rejected: $current")
        }
    }

    fun path(value: String): Path = physicalPath(value).also(::rejectLinks)

    /** Read no more than the admitted size, even if the file grows while open. */
    fun readFileBytes(node: Path, maxBytes: Int): ByteArray {
        val before = attributes(node) ?: throw NoSuchFileException(node.toString())
        if (!before.isRegularFile) fail("UNSUPPORTED_TYPE", "Not a regular file: $node")
        if (before.size() > maxBytes) fail("SNAPSHOT_LIMIT", "File exceeds the available read budget")
        val data = ByteArray(before.size().toInt())
        Files.newInputStream(node, READ, NOFOLLOW_LINKS).use { input ->
            var offset = 0
            while (offset < data.size) {
                val count = input.read(data, offset, data.size - offset)
                if (count <= 0) fail("CONFLICT", "File changed during snapshot")
                offset += count
            }
        }
        val after = attributes(node)
        if (after?.isRegularFile != true || after.size() != before.size()) fail("CONFLICT", "File changed during snapshot")
        return data
    }

    private fun snap(p: Path): JSONObject {
        path(p.toString())
        val entries = JSONArray()
        var bytes = 0
        var count = 0
        fun visit(node: Path, relative: String) {
            if (++count > MAX_FILES) fail("SNAPSHOT_LIMIT", "Snapshot exceeds 2000 entries")
            if (Files.isSymbolicLink(node)) fail("SYMLINK", "Symbolic link rejected: $node")
            if (Files.isDirectory(node, NOFOLLOW_LINKS)) {
                entries.put(obj("path" to relative, "kind" to "dir"))
                Files.newDirectoryStream(node).use { stream ->
                    stream.toList().sortedBy { it.fileName.toString() }.forEach {
                        visit(it, if (relative.isEmpty()) it.fileName.toString() else "$relative/${it.fileName}")
                    }
                }
            } else if (Files.isRegularFile(node, NOFOLLOW_LINKS)) {
                val data = readFileBytes(node, MAX_BYTES - bytes)
                bytes += data.size
                entries.put(obj("path" to relative, "kind" to "file", "contentBase64" to Base64.getEncoder().encodeToString(data)))
            } else fail("UNSUPPORTED_TYPE", "Not a regular file or directory: $node")
        }
        val kind = if (attributes(p) == null) "missing" else {
            visit(p, "")
            if (Files.isDirectory(p, NOFOLLOW_LINKS)) "dir" else "file"
        }
        return snapshot(kind, entries)
    }

    private fun attributes(p: Path): BasicFileAttributes? = try {
        Files.readAttributes(p, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (e: NoSuchFileException) {
        val parent = p.parent
        if (parent != null) {
            val a = attributes(parent)
            if (a != null && !a.isDirectory) fail("NOT_DIRECTORY", "Parent is not a directory: $parent")
        }
        null
    }

    // This framing is also the on-disk journal version contract.
    private fun MessageDigest.addFrame(data: ByteArray) {
        addLength(data.size.toLong())
        update(data)
    }

    private fun MessageDigest.addLength(size: Long) = update(ByteBuffer.allocate(8).putLong(size).array())

    /** Same framing as inspect(file), without retaining another full copy during verification. */
    class FileVersions {
        private val buffer = ByteArray(16 * 1024)

        fun read(value: String, maxBytes: Int): String {
            val node = path(value)
            val before = attributes(node) ?: return version(missing())
            if (!before.isRegularFile) fail("NOT_FILE", "A regular file is required")
            if (before.size() > maxBytes) fail("SNAPSHOT_LIMIT", "File exceeds the available read budget")
            val digest = versionDigest("file").apply {
                addVersionEntry("", "file", null)
                addLength(before.size())
            }
            Files.newInputStream(node, READ, NOFOLLOW_LINKS).use { input ->
                var left = before.size().toInt()
                while (left > 0) {
                    if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
                    val count = input.read(buffer, 0, minOf(left, buffer.size))
                    if (count <= 0) fail("CONFLICT", "File changed during snapshot")
                    digest.update(buffer, 0, count)
                    left -= count
                }
            }
            val after = attributes(node)
            if (after?.isRegularFile != true || after.size() != before.size() || after.fileKey() != before.fileKey() ||
                after.lastModifiedTime() != before.lastModifiedTime()) fail("CONFLICT", "File changed during snapshot")
            return digest.hexDigest()
        }
    }

    private fun versionDigest(kind: String) = MessageDigest.getInstance("SHA-256").apply {
        addFrame(kind.toByteArray(Charsets.UTF_8))
    }

    private fun MessageDigest.addVersionEntry(path: String, kind: String, bytes: ByteArray?) {
        addFrame(path.toByteArray(Charsets.UTF_8))
        addFrame(kind.toByteArray(Charsets.UTF_8))
        if (bytes != null) addFrame(bytes)
    }

    private fun MessageDigest.hexDigest() = digest().joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun snapshot(kind: String, entries: JSONArray): JSONObject {
        val digest = versionDigest(kind)
        entries.objects().forEach { e ->
            val entryKind = e.getString("kind")
            val bytes = if (entryKind == "file") Base64.getDecoder().decode(e.getString("contentBase64")) else null
            digest.addVersionEntry(e.getString("path"), entryKind, bytes)
        }
        return obj("kind" to kind, "entries" to entries, "version" to digest.hexDigest())
    }
    private fun missing() = snapshot("missing", JSONArray())
    private fun version(s: JSONObject) = s.getString("version")
    private fun summary(s: JSONObject) = obj("version" to version(s), "kind" to s.getString("kind"))
    fun observe(path: String): String = observe(path, null)

    internal fun observe(path: String, directory: AuthorizedProjectDirectory?): String {
        val observation = inspect(path, directory)
        val result = obj("path" to observation.path.toString(), "kind" to observation.kind, "version" to observation.version)
        observation.bytes?.let { bytes ->
            result.put("contentBase64", Base64.getEncoder().encodeToString(bytes))
            decodeUtf8(bytes)?.let { result.put("text", it) }
        }
        observation.manifest?.let { result.put("manifest", it) }
        return result.toString()
    }

    data class Observation(
        val path: Path,
        val kind: String,
        val version: String,
        val bytes: ByteArray? = null,
        val manifest: JSONArray? = null,
    )

    fun decodeUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    fun inspect(
        path: String, directory: AuthorizedProjectDirectory?, maxBytes: Int = MAX_BYTES, allowDirectory: Boolean = true,
    ): Observation {
        directory?.requireActive()
        val p = directory?.path(path) ?: path(path)
        val attrs = attributes(p)
        val observation = when {
            attrs == null -> Observation(p, "missing", version(missing()))
            attrs.isRegularFile -> {
                val bytes = readFileBytes(p, maxBytes)
                val digest = versionDigest("file").apply { addVersionEntry("", "file", bytes) }
                Observation(p, "file", digest.hexDigest(), bytes)
            }
            attrs.isDirectory -> {
                if (!allowDirectory) fail("NOT_FILE", "A regular file is required")
                val s = snap(p)
                if (s.getString("kind") != "dir") fail("CONFLICT", "Directory changed during snapshot")
                Observation(p, "dir", version(s), manifest = s.getJSONArray("entries"))
            }
            else -> fail("UNSUPPORTED_TYPE", "Not a regular file or directory: $p")
        }
        directory?.requireActive()
        return observation
    }

    /** Bounded, read-only context evidence. It never runs recovery or exposes file contents. */
    @Synchronized fun observeFileVersions(token: String, storageDir: String, scopeId: String, pathsJson: String): String {
        own(token)
        val root = path(scopeId)
        val journalDir = path(storageDir)
        val result = JSONObject()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !Files.isDirectory(journalDir, NOFOLLOW_LINKS) || blocked(journalDir, scopeId)) {
            return result.toString()
        }
        val paths = JSONArray(pathsJson)
        require(paths.length() <= 8) { "Too many paths for a context checkpoint" }
        for (i in 0 until paths.length()) {
            val relative = paths.getString(i)
            if ('\\' in relative || relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) continue
            val info = runCatching {
                val entry = path(root.resolve(relative).toString())
                if (entry == root || !entry.startsWith(root)) return@runCatching null
                val attrs = attributes(entry)
                if (attrs != null && (!attrs.isRegularFile || attrs.size() > MAX_BYTES)) return@runCatching null
                summary(snap(entry)).takeUnless { it.getString("kind") == "dir" }
            }.getOrNull()
            if (info != null) result.put(relative, info)
        }
        return result.toString()
    }

    private fun syncDir(p: Path): Boolean = try {
        FileChannel.open(p, READ).use { it.force(true) }; true
    } catch (_: Exception) { false }
    private fun writeFile(p: Path, bytes: ByteArray) {
        FileChannel.open(p, CREATE_NEW, WRITE).use { c ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) c.write(buffer)
            c.force(true)
        }
    }
    private fun persist(p: Path, json: JSONObject): Boolean {
        if (p.fileName.toString().startsWith("tx-")) json.put("schemaVersion", 1)
        val temp = Files.createTempFile(p.parent, ".journal-", ".tmp")
        try {
            FileChannel.open(temp, WRITE, TRUNCATE_EXISTING).use { c ->
                val buffer = ByteBuffer.wrap(json.toString().toByteArray(Charsets.UTF_8))
                while (buffer.hasRemaining()) c.write(buffer)
                c.force(true)
            }
            Files.move(temp, p, ATOMIC_MOVE, REPLACE_EXISTING)
            return syncDir(p.parent)
        } finally { Files.deleteIfExists(temp) }
    }
    private fun readMetadata(p: Path): JSONObject {
        val safe = path(p.toString())
        if (Files.size(safe) > 16L * 1024 * 1024) fail("CORRUPT_JOURNAL", "Metadata exceeds budget")
        return JSONObject(String(Files.readAllBytes(safe), Charsets.UTF_8))
    }

    private fun read(p: Path): JSONObject {
        val j = readMetadata(p)
        if (p.fileName.toString().startsWith("tx-")) validateJournal(p, j)
        return j
    }
    private fun validateSnapshot(s: JSONObject) {
        fun bad(): Nothing = fail("CORRUPT_JOURNAL", "Invalid snapshot")
        val kind = s.getString("kind")
        if (kind !in listOf("missing", "file", "dir")) bad()
        val entries = s.getJSONArray("entries").objects()
        if (entries.size > MAX_FILES || (kind == "missing" && entries.isNotEmpty()) || (kind != "missing" && entries.isEmpty())) bad()
        val seen = mutableMapOf<String, String>(); var size = 0L
        entries.forEachIndexed { i, e ->
            val rel = e.getString("path"); val type = e.getString("kind")
            if (type !in listOf("file", "dir") || seen.containsKey(rel)) bad()
            if (i == 0) { if (rel != "" || type != kind) bad() }
            else {
                if (rel.isEmpty() || rel.contains('\u0000') || rel.contains('\\') || rel.contains(':') || rel.startsWith('/') || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) bad()
                if (seen[rel.substringBeforeLast('/', "")] != "dir") bad()
            }
            seen[rel] = type
            if (type == "file") {
                val encoded = e.getString("contentBase64")
                if (encoded.length > MAX_BYTES * 2) bad()
                size += Base64.getDecoder().decode(encoded).size
                if (size > MAX_BYTES) bad()
            }
        }
        if (kind == "file" && entries.size != 1) bad()
        if (version(snapshot(kind, s.getJSONArray("entries"))) != version(s)) bad()
    }
    private fun validateJournalIdentity(file: Path, j: JSONObject) {
        fun bad(): Nothing = fail("CORRUPT_JOURNAL", "Invalid journal: ${file.fileName}")
        if (j.getInt("schemaVersion") != 1) bad()
        if (j.getString("scopeId").isBlank() || j.getString("transactionId").isBlank() || journalPath(file.parent, j.getString("transactionId")) != file) bad()
        val state = j.getString("state")
        if (state !in listOf("PREPARED", "ROLLING_BACK", "RECOVERY_REQUIRED", "COMMITTED", "ROLLED_BACK", "REJECTED")) bad()
        if (j.has("result")) {
            val r = j.getJSONObject("result")
            if (r.getString("transactionId") != j.getString("transactionId") || r.getString("scopeId") != j.getString("scopeId")) bad()
        }
    }

    private fun validateJournal(file: Path, j: JSONObject) {
        validateJournalIdentity(file, j)
        fun bad(): Nothing = fail("CORRUPT_JOURNAL", "Invalid journal: ${file.fileName}")
        val state = j.getString("state")
        val steps = j.getJSONArray("steps").objects()
        if (j.optBoolean("tombstone") || state == "REJECTED") {
            if (steps.isNotEmpty() || !j.has("result")) bad()
            return
        }
        if (j.getLong("sequence") <= 0) bad()
        if (j.getString("mode") !in listOf("execute", "undo", "redo")) bad()
        if (j.getString("mode") != "execute" && j.getString("historyId").isBlank()) bad()
        val op = j.getJSONObject("operation"); val kind = op.getString("kind")
        if (kind !in listOf("write", "mkdir", "delete", "rename")) bad()
        val logical = mutableListOf(path(op.getString("path")))
        if (kind == "rename") logical.add(path(op.getString("target")))
        if (steps.size != logical.size || logical.distinct().size != logical.size) bad()
        val reserved = Regex("\\.mutation-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(stage|backup)")
        val publications = mutableListOf<Path>()
        steps.forEachIndexed { i, step ->
            val p = path(step.getString("path")); val display = path(step.getString("displayPath"))
            if (display != logical[i] || !display.startsWith(p) || file.parent.startsWith(p) || p.startsWith(file.parent)) bad()
            publications.add(p)
            for (key in listOf("stage", "backup")) {
                val r = path(step.getString(key))
                if (r.parent != p.parent || !reserved.matches(r.fileName.toString()) || !r.fileName.toString().endsWith(".$key")) bad()
            }
            for (key in listOf("before", "after")) {
                val s = step.getJSONObject(key); validateSnapshot(s)
                val ls = step.getJSONObject(key + "Logical")
                val rel = p.relativize(display).joinToString("/")
                val entries = JSONArray()
                s.getJSONArray("entries").objects().filter { it.getString("path") == rel || it.getString("path").startsWith("$rel/") || rel.isEmpty() }.forEach { e ->
                    val copy = JSONObject(e.toString()); copy.put("path", if (rel.isEmpty()) e.getString("path") else e.getString("path").removePrefix(rel).removePrefix("/")); entries.put(copy)
                }
                val derived = snapshot(if (entries.length() == 0) "missing" else entries.getJSONObject(0).getString("kind"), entries)
                if (version(derived) != version(ls) || derived.getString("kind") != ls.getString("kind")) bad()
                if (p != display && s.getString("kind") != "missing") {
                    // Implicit-parent trees may contain only the logical subtree and its ancestors.
                    if (s.getJSONArray("entries").objects().any { e -> val r = e.getString("path"); r.isNotEmpty() && r != rel && !rel.startsWith("$r/") && !r.startsWith("$rel/") }) bad()
                }
            }
        }
        if (publications.distinct().size != publications.size || publications.any { a -> publications.any { b -> a != b && a.startsWith(b) } }) bad()
        val parents = j.getJSONArray("parents")
        if ((0 until parents.length()).map { path(parents.getString(it)) }.toSet() != publications.map { it.parent }.toSet()) bad()
    }

    private fun validateResultPaths(result: JSONObject, directory: AuthorizedProjectDirectory) {
        result.optJSONArray("changes")?.objects()?.forEach { change ->
            directory.path(change.getString("path"), checkLinks = false)
            for (field in listOf("from", "to", "publicationPath")) {
                val value = change.optString(field, "")
                if (value.isNotEmpty() && !change.isNull(field)) directory.path(value, checkLinks = false)
            }
        }
        for (paths in listOf(result.optJSONArray("unknownPaths"), result.optJSONObject("error")?.optJSONArray("paths"))) {
            paths?.objects()?.forEach { directory.path(it.getString("path"), checkLinks = false) }
        }
    }

    /** Check containment before validation probes any of the live paths named by a shared record. */
    private fun validateScopedJournal(file: Path, journal: JSONObject, scope: ScopedFileMutationBackend, checkLinks: Boolean = true) {
        if (journal.getString("scopeId") != scope.scopeId) fail("SCOPE_MISMATCH", "Transaction is outside the authorized scope")
        val directory = scope.directory
        val operation = journal.optJSONObject("operation")
        operation?.let { op ->
            directory.path(op.getString("path"), checkLinks = false)
            if (op.has("target")) directory.path(op.getString("target"), checkLinks = false)
        }
        val steps = journal.getJSONArray("steps")
        steps.objects().forEach { step ->
            for (key in listOf("path", "displayPath", "stage", "backup")) directory.path(step.getString(key), checkLinks = false)
        }
        for (key in listOf("parents", "createdParents", "publicationPaths")) {
            if (!journal.has(key)) continue
            val paths = journal.getJSONArray(key)
            for (i in 0 until paths.length()) directory.path(paths.getString(i), allowRoot = key == "parents", checkLinks = checkLinks)
        }
        journal.optJSONObject("result")?.let { answer ->
            // Old local rejections can contain paths in their error text but keep no operation or effects.
            if (operation == null && steps.length() == 0 && answer.optJSONArray("changes")?.length() == 0 &&
                !journal.getString("transactionId").startsWith("external-")) {
                fail("SCOPE_MISMATCH", "Original transaction paths could not be verified")
            }
            validateResultPaths(answer, directory)
        }
        if (checkLinks) validateJournal(file, journal) else validateJournalIdentity(file, journal)
    }

    private fun journalMetadata(file: Path, scope: ScopedFileMutationBackend?): JSONObject {
        hit("journal:read")
        return if (scope == null) read(file) else readMetadata(file)
    }

    private fun readJournal(file: Path, scope: ScopedFileMutationBackend?, checkLinks: Boolean = true): JSONObject =
        journalMetadata(file, scope).also { if (scope != null) validateScopedJournal(file, it, scope, checkLinks) }

    private fun storage(value: String): Path {
        val p = path(value)
        Files.createDirectories(p)
        path(p.toString())
        return p
    }
    private fun journalPath(root: Path, transactionId: String) = root.resolve("tx-${hash(transactionId.toByteArray(Charsets.UTF_8))}.json")
    // Objects are sorted recursively; array order and string bytes remain significant.
    private fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(value.get(it)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is Number -> java.math.BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
        is Boolean -> value.toString()
        else -> JSONObject.quote(value.toString())
    }
    private fun requestDigest(request: JSONObject) = hash(canonical(request).toByteArray(Charsets.UTF_8))

    private fun legacyDeleteDigestMatches(request: JSONObject, digest: String): Boolean {
        if (request.length() != 2 || request.optString("name") != "delete_path") return false
        val args = request.optJSONObject("args") ?: return false
        return listOf("delete_file", "delete_folder").any { name -> requestDigest(obj("name" to name, "args" to args)) == digest }
    }

    private fun externalId(scope: String, request: String) = "external-" + hash(canonical(JSONArray().put(scope).put(request)).toByteArray(Charsets.UTF_8))
    private fun reservationPath(root: Path, tx: String): Path {
        if (!Regex("external-[0-9a-f]{64}").matches(tx)) fail("INVALID_REQUEST", "Invalid external transaction ID")
        return root.resolve("$tx.json")
    }
    private fun reservation(root: Path, tx: String, scope: String): JSONObject {
        val r = read(reservationPath(root, tx))
        if (r.getString("scopeId") != scope || r.getString("transactionId") != tx || externalId(scope, r.getString("requestId")) != tx) fail("SCOPE_MISMATCH", "Reservation identity mismatch")
        return r
    }
    private fun externalError(e: Exception) = obj("error" to obj("code" to (if (e is Failure) e.code else "IO_ERROR"), "message" to e.message)).toString()
    private fun persistExternalTerminal(root: Path, tx: String, scope: String, answer: JSONObject) {
        // These records participate in native replay/query without entering undo history.
        // Publish the authoritative tombstone before the reservation projection.
        persist(journalPath(root, tx), obj("transactionId" to tx, "scopeId" to scope,
            "state" to "REJECTED", "sequence" to nextSequence(root), "steps" to JSONArray(),
            "tombstone" to true, "result" to answer))
        hit("external:terminal")
    }

    /** A reservation without a journal is terminal on retry: preparation never runs twice.
     * Pending journals remain recoverable using recover; begin never re-publishes them. */
    fun beginExternal(token: String, storageDir: String, scopeId: String, requestId: String, requestJson: String): String =
        beginExternal(token, storageDir, scopeId, requestId, requestJson, null)

    @Synchronized internal fun beginExternal(token: String, storageDir: String, scopeId: String, requestId: String, requestJson: String, boundary: ScopedFileMutationBackend?): String = try {
        own(token)
        boundary?.checkBinding(storageDir, scopeId, write = true)
        boundary?.directory?.requireActive()
        if (scopeId.isBlank() || requestId.isBlank()) fail("INVALID_REQUEST", "Scope and request ID are required")
        val request = JSONObject(requestJson)
        val digest = requestDigest(request)
        val root = storage(storageDir); val tx = externalId(scopeId, requestId); val rp = reservationPath(root, tx)
        if (Files.exists(rp)) {
            val r = reservation(root, tx, scopeId)
            val previous = r.getString("requestHash")
            if (previous != digest && !legacyDeleteDigestMatches(request, previous)) fail("REQUEST_ID_REUSED", "Request ID was reserved for different content")
            val jp = journalPath(root, tx)
            val answer = if (Files.exists(jp)) existing(root, jp, scopeId, boundary) else r.optJSONObject("result") ?: result(tx, scopeId, "rejected", "REJECTED", Failure("INTERRUPTED", "Reserved request interrupted before publication; use a new request ID"))
            boundary?.let { validateResultPaths(answer, it.directory) }
            // Pending recovery observations must not become permanent terminal answers.
            if (!Files.exists(jp)) {
                persistExternalTerminal(root, tx, scopeId, answer)
                r.put("result", answer); persist(rp, r)
            }
            obj("transactionId" to tx, "result" to answer).toString()
        } else {
            persist(rp, obj("transactionId" to tx, "scopeId" to scopeId, "requestId" to requestId, "requestHash" to digest, "ownerToken" to token))
            hit("external:reserved")
            obj("transactionId" to tx).toString()
        }
    } catch (e: Exception) { externalError(e) }

    /** resultJson must contain scopeId and transactionId. Native journal facts always win. */
    fun finishExternal(token: String, storageDir: String, requestId: String, resultJson: String): String =
        finishExternal(token, storageDir, requestId, resultJson, null)

    @Synchronized internal fun finishExternal(token: String, storageDir: String, requestId: String, resultJson: String, boundary: ScopedFileMutationBackend?): String = try {
        own(token)
        val supplied = JSONObject(resultJson); val scope = supplied.getString("scopeId")
        boundary?.checkBinding(storageDir, scope, write = true)
        val tx = externalId(scope, requestId); val root = storage(storageDir)
        if (supplied.getString("transactionId") != tx) fail("SCOPE_MISMATCH", "Result does not belong to reservation")
        val r = reservation(root, tx, scope); val jp = journalPath(root, tx)
        if (boundary != null && r.getString("ownerToken") != token) fail("INTERRUPTED", "Reservation belongs to an interrupted invocation")
        val answer = if (Files.exists(jp)) existing(root, jp, scope, boundary, settling = true) else r.optJSONObject("result") ?: run {
            if (r.getString("ownerToken") != token) fail("INTERRUPTED", "Reservation belongs to an interrupted invocation")
            if (supplied.optString("commitState") !in listOf("REJECTED", "UNCHANGED") || supplied.optString("outcome") !in listOf("rejected", "unchanged") || supplied.optJSONArray("changes")?.length() != 0 || supplied.optBoolean("recoveryRequired")) fail("INVALID_RESULT", "A result without a journal cannot claim publication")
            supplied
        }
        boundary?.let { validateResultPaths(answer, it.directory) }
        if (!Files.exists(jp)) persistExternalTerminal(root, tx, scope, answer)
        r.put("result", answer); persist(reservationPath(root, tx), r)
        hit("external:finished")
        answer.toString()
    } catch (e: Exception) { externalError(e) }

    private fun externalGuard(root: Path, tx: String, scope: String, token: String, boundary: ScopedFileMutationBackend?): JSONObject? {
        if (!tx.startsWith("external-")) return null
        val r = reservation(root, tx, scope)
        r.optJSONObject("result")?.let { answer ->
            boundary?.let { validateResultPaths(answer, it.directory) }
            return answer
        }
        if (r.getString("ownerToken") != token) fail("INTERRUPTED", "Retry via beginExternal before executing")
        return null
    }
    private fun journalPaths(root: Path): List<Path> =
        Files.newDirectoryStream(root, "tx-*.json").use { it.toList() }
    private fun terminal(state: String) = state == "COMMITTED" || state == "ROLLED_BACK" || state == "REJECTED"
    private fun nextSequence(root: Path): Long {
        val p = root.resolve("sequence.json")
        val previous = if (attributes(p) == null) 0L else read(p).getLong("value")
        val next = Math.addExact(previous, 1L)
        persist(p, obj("value" to next))
        return next
    }
    private fun blocked(root: Path, scope: String, boundary: ScopedFileMutationBackend? = null) = journalPaths(root).any {
        val j = journalMetadata(it, boundary)
        val state = j.getString("state")
        val missingResult = !j.has("result")
        // A committed transaction awaiting the history projection blocks the whole storage.
        (state == "COMMITTED" && missingResult) || (j.getString("scopeId") == scope && (!terminal(state) || missingResult))
    }
    private fun result(tx: String, scope: String, outcome: String, state: String, error: Exception? = null) = obj(
        "transactionId" to tx, "scopeId" to scope, "outcome" to outcome, "commitState" to state,
        "changes" to JSONArray(), "history" to obj("recorded" to false, "persisted" to false),
        "durability" to obj("journal" to false, "directorySynced" to false, "atomic" to false),
        "warnings" to JSONArray()
    ).apply { if (error != null) put("error", obj("code" to (if (error is Failure) error.code else "IO_ERROR"), "message" to (error.message ?: error.javaClass.simpleName))) }

    /** Partial outcomes describe only effects verified at return time, including external edits.
     * They are observations, never a claim that every requested publication committed. */
    private fun actualEffects(j: JSONObject, r: JSONObject, boundary: ScopedFileMutationBackend? = null): JSONObject {
        if (boundary != null && !boundary.directory.isCurrentDirectory()) return r.put("recoveryRequired", true)
        val changes = JSONArray(); val unknown = JSONArray()
        val op = j.optJSONObject("operation")
        j.getJSONArray("steps").objects().forEach { step ->
            val displayPath = step.getString("displayPath")
            try {
                boundary?.directory?.requireCurrentDirectory()
                val before = step.getJSONObject("beforeLogical")
                val actual = snap(path(displayPath))
                if (version(before) != version(actual)) changes.put(obj(
                    "kind" to op?.optString("kind"), "path" to displayPath,
                    "from" to op?.optString("path"), "to" to op?.optString("target"),
                    "beforeVersion" to version(before), "afterVersion" to version(actual),
                    "beforeKind" to before.getString("kind"), "afterKind" to actual.getString("kind"),
                    "verified" to true, "publicationPath" to step.getString("path")))
            } catch (e: Exception) {
                unknown.put(obj("path" to displayPath, "code" to (if (e is Failure) e.code else "IO_ERROR"), "message" to e.message))
            }
        }
        r.put("changes", changes).put("recoveryRequired", true).put("unknownPaths", unknown)
        if (unknown.length() > 0) {
            if (!r.has("error")) r.put("error", obj("code" to "UNKNOWN_EFFECTS", "message" to "Some paths could not be observed"))
            r.getJSONObject("error").put("paths", unknown)
        }
        return r
    }

    fun execute(token: String, storageDir: String, requestJson: String): String = execute(token, storageDir, requestJson, null)

    @Synchronized internal fun execute(token: String, storageDir: String, requestJson: String,
        boundary: ScopedFileMutationBackend?, beforeFirstMove: (() -> Unit)? = null): String {
        var tx = ""; var scope = ""
        var admitted = false
        return try {
            own(token)
            val request = JSONObject(requestJson)
            tx = request.getString("transactionId"); scope = request.getString("scopeId")
            require(tx.isNotBlank() && scope.isNotBlank())
            boundary?.checkBinding(storageDir, scope, write = true)
            boundary?.directory?.requireActive()
            admitted = true
            val root = storage(storageDir)
            val jp = journalPath(root, tx)
            if (Files.exists(jp)) return existing(root, jp, scope, boundary).toString()
            externalGuard(root, tx, scope, token, boundary)?.let { return it.toString() }
            if (blocked(root, scope, boundary)) fail("RECOVERY_REQUIRED", "Recover this scope before another operation")
            val op = request.getJSONObject("operation")
            fun checked(value: String) = boundary?.directory?.path(value) ?: path(value)
            val source = checked(op.getString("path"))
            val kind = op.getString("kind")
            val target = if (kind == "rename" || (boundary != null && op.has("target"))) checked(op.getString("target")) else null
            val paths = if (kind == "rename") listOf(source, checkNotNull(target)) else listOf(source)
            if (paths.distinct().size != paths.size || (paths.size == 2 && (paths[0].startsWith(paths[1]) || paths[1].startsWith(paths[0])))) fail("INVALID_PATH", "Overlapping rename paths")
            paths.forEach { p ->
                if (root.startsWith(p) || p.startsWith(root)) fail("INVALID_PATH", "Mutation overlaps transaction storage")
                var ancestor = p.parent
                while (attributes(ancestor) == null) ancestor = ancestor.parent ?: fail("INVALID_PATH", "No existing ancestor")
                if (!Files.isDirectory(ancestor, NOFOLLOW_LINKS)) fail("NOT_DIRECTORY", "Parent is not a directory: $ancestor")
            }
            val expected = request.getJSONArray("expected").objects().associate { checked(it.getString("path")).toString() to it.getString("version") }
            boundary?.directory?.requireActive()
            val before = paths.map(::snap)
            paths.forEachIndexed { i, p -> if (expected[p.toString()] != version(before[i])) fail("CONFLICT", "Missing or stale expected version: $p") }
            val after = when (kind) {
                "write" -> {
                    if (before[0].getString("kind") == "dir") fail("IS_DIRECTORY", "Cannot write over a directory")
                    val bytes = if (op.has("contentBase64")) Base64.getDecoder().decode(op.getString("contentBase64")) else op.getString("content").toByteArray(Charsets.UTF_8)
                    if (bytes.size > MAX_BYTES) fail("SNAPSHOT_LIMIT", "Content exceeds 1.5 MiB")
                    listOf(snapshot("file", JSONArray().put(obj("path" to "", "kind" to "file", "contentBase64" to Base64.getEncoder().encodeToString(bytes)))))
                }
                "mkdir" -> {
                    if (before[0].getString("kind") != "missing") fail("TARGET_EXISTS", "Target exists")
                    listOf(snapshot("dir", JSONArray().put(obj("path" to "", "kind" to "dir"))))
                }
                "delete" -> listOf(missing())
                "rename" -> {
                    if (before[0].getString("kind") == "missing") fail("SOURCE_MISSING", "Source missing")
                    if (before[1].getString("kind") != "missing") fail("TARGET_EXISTS", "Rename target exists")
                    listOf(missing(), before[0])
                }
                else -> fail("INVALID_OPERATION", "Unknown operation: $kind")
            }
            if (before.indices.all { version(before[it]) == version(after[it]) }) {
                boundary?.directory?.requireActive()
                val r = result(tx, scope, "unchanged", "UNCHANGED")
                persist(jp, obj("transactionId" to tx, "scopeId" to scope, "state" to "REJECTED", "steps" to JSONArray(), "result" to r))
                return r.toString()
            }
            transact(root, tx, scope, op, paths, before, after, "execute", "", boundary = boundary,
                beforeFirstMove = beforeFirstMove).toString()
        } catch (e: Exception) {
            var r = result(tx, scope, "rejected", "REJECTED", e)
            if ((boundary == null || admitted) && token.isNotEmpty() && token == owner && tx.isNotEmpty() && scope.isNotEmpty()) {
                try {
                    val root = storage(storageDir); val jp = journalPath(root, tx)
                    if (Files.exists(jp)) {
                        val j = readJournal(jp, boundary, checkLinks = boundary?.directory?.isCurrentDirectory() ?: true)
                        if (j.getString("scopeId") == scope) r = j.optJSONObject("result") ?: actualEffects(j, result(tx, scope, "partial", j.getString("state"), e), boundary)
                    } else {
                        if (tx.startsWith("external-")) reservation(root, tx, scope)
                        persist(jp, obj("transactionId" to tx, "scopeId" to scope, "state" to "REJECTED", "steps" to JSONArray(), "result" to r))
                    }
                } catch (_: Exception) { r.getJSONArray("warnings").put("Result could not be persisted") }
            }
            r.toString()
        }
    }

    private fun materialize(p: Path, s: JSONObject) {
        if (s.getString("kind") == "missing") return
        s.getJSONArray("entries").objects().forEach { e ->
            val rel = e.getString("path")
            val dest = if (rel.isEmpty()) p else p.resolve(rel).normalize()
            if (!dest.startsWith(p)) fail("CORRUPT_JOURNAL", "Invalid manifest path")
            if (e.getString("kind") == "dir") Files.createDirectory(dest)
            else writeFile(dest, Base64.getDecoder().decode(e.getString("contentBase64")))
        }
        if (s.getString("kind") == "dir") Files.walk(p).use { stream -> stream.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.forEach { syncDir(it) } }
    }
    private fun erase(p: Path) {
        if (!Files.exists(p, NOFOLLOW_LINKS)) return
        if (Files.isDirectory(p, NOFOLLOW_LINKS)) Files.newDirectoryStream(p).use { it.forEach(::erase) }
        Files.delete(p)
    }
    private fun transact(root: Path, tx: String, scope: String, op: JSONObject, paths: List<Path>, before: List<JSONObject>, after: List<JSONObject>, mode: String, historyId: String,
        logical: List<JSONObject>? = null, boundary: ScopedFileMutationBackend? = null,
        beforeFirstMove: (() -> Unit)? = null): JSONObject {
        val directory = boundary?.directory
        directory?.requireActive()
        val steps = JSONArray()
        val createdParents = JSONArray()
        paths.forEachIndexed { i, original ->
            var p = original
            var desired = after[i]
            if (before[i].getString("kind") == "missing" && desired.getString("kind") != "missing") {
                while (attributes(p.parent) == null) p = p.parent
                if (p != original) {
                    val entries = JSONArray()
                    val relative = p.relativize(original).joinToString("/")
                    var prefix = ""
                    entries.put(obj("path" to prefix, "kind" to "dir")); createdParents.put(p.toString())
                    val parts = relative.split('/')
                    for (part in parts.dropLast(1)) {
                        prefix = if (prefix.isEmpty()) part else "$prefix/$part"
                        entries.put(obj("path" to prefix, "kind" to "dir")); createdParents.put(p.resolve(prefix).toString())
                    }
                    desired.getJSONArray("entries").objects().forEach { e ->
                        val copy = JSONObject(e.toString())
                        copy.put("path", relative + if (e.getString("path").isEmpty()) "" else "/" + e.getString("path"))
                        entries.put(copy)
                    }
                    if (entries.length() > MAX_FILES) fail("SNAPSHOT_LIMIT", "Implicit parents exceed snapshot budget")
                    desired = snapshot("dir", entries)
                }
            }
            val display = logical?.get(i)
            steps.put(obj("path" to p.toString(), "before" to before[i], "after" to desired,
                "displayPath" to (display?.getString("displayPath") ?: original.toString()),
                "beforeLogical" to summary(display?.getJSONObject("beforeLogical") ?: before[i]),
                "afterLogical" to summary(display?.getJSONObject("afterLogical") ?: after[i]),
                "backup" to p.parent.resolve(".mutation-${id()}.backup").toString(), "stage" to p.parent.resolve(".mutation-${id()}.stage").toString()))
        }
        val publicationPaths = steps.objects().map {
            val value = it.getString("path")
            directory?.path(value) ?: path(value)
        }
        if (publicationPaths.any { a -> publicationPaths.any { b -> a != b && a.startsWith(b) } }) fail("INVALID_PATH", "Implicit parents overlap another mutation path")
        val parents = JSONArray(publicationPaths.map { it.parent.toString() }.distinct())
        val operation = obj("kind" to op.getString("kind"), "path" to op.getString("path"))
        if (op.has("target")) operation.put("target", op.getString("target"))
        val j = obj("schemaVersion" to 1, "transactionId" to tx, "scopeId" to scope, "state" to "PREPARED", "operation" to operation,
            "sequence" to nextSequence(root),
            "steps" to steps, "parents" to parents, "createdParents" to createdParents, "mode" to mode, "historyId" to historyId, "directorySynced" to false)
        val jp = journalPath(root, tx)
        directory?.requireActive()
        if (boundary != null) validateScopedJournal(jp, j, boundary)
        j.put("directorySynced", persist(jp, j))
        hit("prepared") // Error (rather than Exception) models process death in tests.
        var attempted = 0
        fun checkBeforePublication() {
            if (attempted > 0) directory?.requireCurrentDirectory() else directory?.requireActive()
        }
        try {
            // Validate the complete read set again immediately before the first publication.
            checkBeforePublication()
            steps.objects().forEach { checkVersion(path(it.getString("path")), it.getJSONObject("before")) }
            steps.objects().forEachIndexed { index, step ->
                checkBeforePublication()
                publish(step, index, directory, beforeMove = {
                    checkBeforePublication()
                    if (attempted == 0) beforeFirstMove?.invoke()
                    attempted = index + 1
                })
            }
            j.put("state", "COMMITTED")
            persist(jp, j)
            hit("committed")
            return finish(root, jp, j, boundary)
        } catch (e: Exception) {
            if (directory != null && attempted == 0 && !directory.isActive()) {
                val r = result(tx, scope, "rejected", "REJECTED", Failure("SCOPE_REVOKED", "Project authorization revoked"))
                if (directory.isCurrentDirectory()) runCatching { cleanup(j) }.onFailure {
                    r.getJSONArray("warnings").put("Unpublished staging could not be cleaned up")
                }
                persist(jp, obj("transactionId" to tx, "scopeId" to scope, "state" to "REJECTED", "steps" to JSONArray(), "result" to r))
                return r
            }
            // A durable COMMITTED marker must never be compensated due to projection failure.
            if (j.getString("state") == "COMMITTED") {
                j.put("state", "COMMITTED")
                return actualEffects(j, result(tx, scope, "partial", "COMMITTED", e).put("warnings", JSONArray().put("Recovery must finish history/result projection")), boundary)
            }
            return compensate(root, jp, j, e, boundary, attempted)
        }
    }
    private fun checkVersion(p: Path, expected: JSONObject) {
        if (version(snap(p)) != version(expected)) fail("CONFLICT", "Version changed: $p")
    }
    private fun publish(step: JSONObject, index: Int, directory: AuthorizedProjectDirectory? = null, beforeMove: (() -> Unit)? = null) {
        val p = path(step.getString("path")); val stage = path(step.getString("stage")); val backup = path(step.getString("backup"))
        val before = step.getJSONObject("before"); val after = step.getJSONObject("after")
        materialize(stage, after)
        hit("staged:$index")
        directory?.requireCurrentDirectory()
        checkVersion(p, before)
        beforeMove?.invoke()
        // Files get one atomic replacement. Directory/removal publication uses an atomic move
        // into a reserved backup; a replacement directory may briefly be absent.
        if (before.getString("kind") == "file" && after.getString("kind") == "file") {
            Files.move(stage, p, ATOMIC_MOVE, REPLACE_EXISTING)
        } else {
            if (before.getString("kind") != "missing") Files.move(p, backup, ATOMIC_MOVE)
            hit("removed:$index")
            directory?.requireCurrentDirectory()
            if (after.getString("kind") != "missing") Files.move(stage, p, ATOMIC_MOVE)
        }
        syncDir(p.parent)
        hit("published:$index")
        directory?.requireCurrentDirectory()
        checkVersion(p, after)
    }

    private fun compensate(root: Path, jp: Path, j: JSONObject, cause: Exception,
        boundary: ScopedFileMutationBackend? = null, attempted: Int = Int.MAX_VALUE): JSONObject {
        var complete = true
        j.put("state", "ROLLING_BACK")
        persist(jp, j)
        // A competing writer may create the destination with exactly our intended
        // bytes before the rename. Never compensate a move we did not attempt.
        j.getJSONArray("steps").objects().take(attempted).asReversed().forEach { step ->
            try {
                boundary?.directory?.requireCurrentDirectory()
                val p = path(step.getString("path")); val before = step.getJSONObject("before"); val after = step.getJSONObject("after")
                val current = snap(p)
                if (version(current) != version(before)) {
                    val backup = path(step.getString("backup"))
                    val ownGap = current.getString("kind") == "missing" && Files.exists(backup, NOFOLLOW_LINKS) && version(snap(backup)) == version(before)
                    if (version(current) != version(after) && !ownGap) fail("EXTERNAL_CHANGE", "Cannot compensate externally modified path: $p")
                    val restoration = obj("path" to p.toString(), "before" to current, "after" to before,
                        "stage" to step.getString("stage"), "backup" to step.getString("backup"))
                    // Reuse the journal's reserved names so a second crash is also recognizable.
                    erase(path(step.getString("stage")))
                    if (Files.exists(backup, NOFOLLOW_LINKS)) {
                        if (version(snap(backup)) != version(before)) fail("EXTERNAL_CHANGE", "Backup changed")
                        if (current.getString("kind") != "missing") {
                            checkVersion(p, current)
                            boundary?.directory?.requireCurrentDirectory()
                            Files.move(p, path(step.getString("stage")), ATOMIC_MOVE)
                        }
                        boundary?.directory?.requireCurrentDirectory()
                        Files.move(backup, p, ATOMIC_MOVE)
                    } else publish(restoration, -1, boundary?.directory)
                }
            } catch (_: Exception) { complete = false }
        }
        j.put("state", if (complete) "ROLLED_BACK" else "RECOVERY_REQUIRED")
        val r = result(j.getString("transactionId"), j.getString("scopeId"), if (complete) "rolled_back" else "partial", j.getString("state"), cause)
        if (!complete) actualEffects(j, r, boundary)
        r.getJSONObject("durability").put("journal", true)
        j.put("result", r)
        try {
            persist(jp, j)
            if (complete) {
                if (boundary?.directory?.isCurrentDirectory() != false) cleanup(j)
                collectGarbage(root, boundary)
            }
        } catch (_: Exception) { r.getJSONArray("warnings").put("Recovery metadata or cleanup requires retry") }
        return r
    }
    private fun cleanup(j: JSONObject) {
        j.getJSONArray("steps").objects().forEach { step ->
            listOf("stage", "backup").forEach { key ->
                val p = path(step.getString(key))
                if (Files.exists(p, NOFOLLOW_LINKS)) {
                    val v = version(snap(p))
                    if (v == version(step.getJSONObject("before")) || v == version(step.getJSONObject("after"))) erase(p)
                }
            }
        }
    }
    private fun index(root: Path): JSONObject {
        val p = root.resolve("history.json")
        return if (Files.exists(p)) read(p) else obj("undo" to JSONArray(), "redo" to JSONArray(), "applied" to JSONArray())
    }
    private fun finish(root: Path, jp: Path, j: JSONObject, boundary: ScopedFileMutationBackend? = null): JSONObject {
        if (j.has("result")) {
            if (boundary?.directory?.isCurrentDirectory() != false) cleanup(j)
            return j.getJSONObject("result")
        }
        val tx = j.getString("transactionId")
        val idx = index(root)
        val applied = idx.getJSONArray("applied")
        val mode = j.getString("mode")
        if ((0 until applied.length()).none { applied.getString(it) == tx }) {
            if (mode == "execute") {
                idx.getJSONArray("undo").put(tx); idx.put("redo", JSONArray())
            } else {
                val from = idx.getJSONArray(mode)
                val expected = j.getString("historyId")
                if (from.length() == 0 || from.getString(from.length() - 1) != expected) fail("HISTORY_CONFLICT", "History head changed")
                from.remove(from.length() - 1)
                idx.getJSONArray(if (mode == "undo") "redo" else "undo").put(expected)
            }
            applied.put(tx)
            // Recovery journals are intentionally independent of this bounded user history.
            for (direction in listOf("undo", "redo")) {
                val stack = idx.getJSONArray(direction)
                var size = (0 until stack.length()).sumOf { Files.size(journalPath(root, stack.getString(it))) }
                while (stack.length() > 10 || size > 4L * 1024 * 1024) {
                    size -= Files.size(journalPath(root, stack.getString(0))); stack.remove(0)
                }
            }
            persist(root.resolve("history.json"), idx)
        }
        hit("history")
        val r = result(tx, j.getString("scopeId"), "committed", "COMMITTED")
        j.getJSONArray("steps").objects().forEach { step ->
            r.getJSONArray("changes").put(obj("kind" to j.getJSONObject("operation").getString("kind"), "path" to step.getString("displayPath"),
                "from" to j.getJSONObject("operation").optString("path"), "to" to j.getJSONObject("operation").optString("target"),
                "beforeVersion" to version(step.getJSONObject("beforeLogical")), "afterVersion" to version(step.getJSONObject("afterLogical")),
                "beforeKind" to step.getJSONObject("beforeLogical").getString("kind"), "afterKind" to step.getJSONObject("afterLogical").getString("kind")))
        }
        r.put("history", obj("recorded" to true, "persisted" to true))
        val synced = boundary?.directory?.isCurrentDirectory() != false &&
            j.getJSONArray("parents").let { a -> (0 until a.length()).map { syncDir(path(a.getString(it))) }.all { it } }
        r.put("durability", obj("journal" to true, "directorySynced" to (synced && j.optBoolean("directorySynced")), "atomic" to (j.getJSONArray("steps").length() == 1)))
        if (!synced || !j.optBoolean("directorySynced")) r.getJSONArray("warnings").put("Directory fsync unavailable or unconfirmed")
        j.put("result", r)
        persist(jp, j)
        if (boundary?.directory?.isCurrentDirectory() != false) cleanup(j)
        collectGarbage(root, boundary)
        return r
    }
    private fun collectGarbage(root: Path, boundary: ScopedFileMutationBackend? = null) {
        val idx = index(root)
        val references = mutableSetOf<String>()
        for (direction in listOf("undo", "redo")) {
            val stack = idx.getJSONArray(direction)
            for (i in 0 until stack.length()) references.add(stack.getString(i))
        }
        val records = journalPaths(root).map { it to journalMetadata(it, boundary) }.sortedBy { (_, j) -> j.optLong("sequence", 0) }
        records.forEach { (_, j) ->
            if (!j.has("result") || !terminal(j.getString("state"))) {
                references.add(j.getString("transactionId"))
                if (j.optString("historyId").isNotEmpty()) references.add(j.getString("historyId"))
            }
        }
        records.forEach { (p, j) ->
            if (!j.optBoolean("tombstone") && j.has("result") && j.getString("transactionId") !in references) {
                // The index is shared; a scoped transaction must not clean up another operation's files.
                if (boundary != null && (!boundary.directory.isCurrentDirectory() ||
                    !runCatching { validateScopedJournal(p, j, boundary) }.isSuccess)) return@forEach
                cleanup(j)
                val tombstone = obj("transactionId" to j.getString("transactionId"), "scopeId" to j.getString("scopeId"),
                    "state" to j.getString("state"), "sequence" to j.optLong("sequence"), "steps" to JSONArray(),
                    "tombstone" to true, "result" to j.getJSONObject("result"))
                j.optJSONObject("operation")?.let { tombstone.put("operation", it) }
                val steps = j.getJSONArray("steps").objects()
                if (steps.isNotEmpty()) tombstone.put("publicationPaths", JSONArray(steps.map { it.getString("path") }))
                persist(p, tombstone)
            }
        }
        // A persisted result is itself the permanent projection/dedup marker. Only the
        // crash window between index publication and result publication needs applied IDs.
        val applied = idx.getJSONArray("applied")
        val pending = records.filter { (_, j) -> !j.has("result") }.map { it.second.getString("transactionId") }.toSet()
        idx.put("applied", JSONArray((0 until applied.length()).map { applied.getString(it) }.filter { it in pending }))
        persist(root.resolve("history.json"), idx)
    }
    private fun existing(root: Path, jp: Path, scope: String, boundary: ScopedFileMutationBackend? = null, settling: Boolean = false): JSONObject {
        if (!settling) boundary?.directory?.requireActive()
        val canInspectProject = boundary?.directory?.isCurrentDirectory() != false
        val j = readJournal(jp, boundary, checkLinks = !settling || boundary == null)
        if (j.getString("scopeId") != scope) fail("TRANSACTION_ID_REUSED", "Transaction belongs to another scope")
        val tx = j.getString("transactionId")
        if (boundary != null) {
            j.optJSONObject("result")?.let { return it }
            if (!canInspectProject) return result(tx, scope, "partial", j.getString("state"), Failure("SCOPE_REVOKED", "Authorized project directory changed"))
                .put("recoveryRequired", true)
            if (settling) validateJournal(jp, j)
        }
        return when (j.getString("state")) {
            "COMMITTED" -> finish(root, jp, j, boundary)
            "ROLLED_BACK", "REJECTED" -> j.getJSONObject("result")
            else -> actualEffects(j, result(tx, scope, "partial", "RECOVERY_REQUIRED", Failure("RECOVERY_REQUIRED", "Run recovery")), boundary)
        }
    }
    fun peek(storageDir: String, direction: String): String = peek(storageDir, direction, null)

    @Synchronized internal fun peek(storageDir: String, direction: String, boundary: ScopedFileMutationBackend?): String {
        require(direction == "undo" || direction == "redo")
        boundary?.checkBinding(storageDir, boundary.scopeId)
        boundary?.directory?.requireActive()
        val root = if (boundary == null) storage(storageDir) else path(storageDir)
        val stack = index(root).getJSONArray(direction)
        if (stack.length() == 0) return "null"
        val tx = stack.getString(stack.length() - 1)
        val j = readHistoryHead(root, tx, boundary)
        boundary?.directory?.requireActive()
        return obj("id" to tx, "operation" to j.getJSONObject("operation"), "scopeId" to j.getString("scopeId")).toString()
    }

    private fun readHistoryHead(root: Path, tx: String, boundary: ScopedFileMutationBackend?): JSONObject {
        val journal = readJournal(journalPath(root, tx), boundary)
        if (boundary != null && (journal.optBoolean("tombstone") || journal.getString("state") != "COMMITTED" || !journal.has("result"))) {
            fail("RECOVERY_REQUIRED", "History head cannot be applied")
        }
        return journal
    }
    @Synchronized fun history(token: String, storageDir: String, scopeId: String, direction: String, expectedId: String): String {
        return historyWithId(token, storageDir, scopeId, direction, expectedId, id())
    }
    fun historyExternal(token: String, storageDir: String, scopeId: String, direction: String, expectedId: String, transactionId: String): String =
        historyExternal(token, storageDir, scopeId, direction, expectedId, transactionId, null)

    @Synchronized internal fun historyExternal(token: String, storageDir: String, scopeId: String, direction: String, expectedId: String, transactionId: String,
        boundary: ScopedFileMutationBackend?): String {
        return historyWithId(token, storageDir, scopeId, direction, expectedId, transactionId, true, boundary)
    }
    private fun historyWithId(token: String, storageDir: String, scopeId: String, direction: String, expectedId: String, tx: String,
        external: Boolean = false, boundary: ScopedFileMutationBackend? = null): String {
        var admitted = false
        return try {
            own(token)
            require(direction == "undo" || direction == "redo")
            boundary?.checkBinding(storageDir, scopeId, write = true)
            boundary?.directory?.requireActive()
            admitted = true
            val root = storage(storageDir)
            if (external) {
                reservation(root, tx, scopeId)
                val jp = journalPath(root, tx)
                if (Files.exists(jp)) return existing(root, jp, scopeId, boundary).toString()
                externalGuard(root, tx, scopeId, token, boundary)?.let { return it.toString() }
            }
            if (blocked(root, scopeId, boundary)) fail("RECOVERY_REQUIRED", "Run recovery first")
            val stack = index(root).getJSONArray(direction)
            if (stack.length() == 0 || stack.getString(stack.length() - 1) != expectedId) fail("HISTORY_CONFLICT", "History head changed")
            val original = readHistoryHead(root, expectedId, boundary)
            if (original.getString("scopeId") != scopeId) fail("SCOPE_MISMATCH", "History belongs to another scope")
            val steps = original.getJSONArray("steps").objects()
            val before = steps.map { it.getJSONObject(if (direction == "undo") "after" else "before") }
            val after = steps.map { it.getJSONObject(if (direction == "undo") "before" else "after") }
            val paths = steps.map { path(it.getString("path")) }
            boundary?.directory?.requireActive()
            paths.forEachIndexed { i, p -> checkVersion(p, before[i]) }
            val logical = steps.map { step -> obj("displayPath" to step.getString("displayPath"),
                "beforeLogical" to step.getJSONObject(if (direction == "undo") "afterLogical" else "beforeLogical"),
                "afterLogical" to step.getJSONObject(if (direction == "undo") "beforeLogical" else "afterLogical")) }
            transact(root, tx, scopeId, original.getJSONObject("operation"), paths, before, after, direction, expectedId, logical, boundary).toString()
        } catch (e: Exception) {
            var r = result(tx, scopeId, "rejected", "REJECTED", e)
            try {
                if ((boundary == null || admitted) && token.isNotEmpty() && token == owner) {
                    val jp = journalPath(storage(storageDir), tx)
                    if (Files.exists(jp)) {
                        val j = readJournal(jp, boundary, checkLinks = boundary?.directory?.isCurrentDirectory() ?: true)
                        if (j.getString("scopeId") == scopeId) r = j.optJSONObject("result") ?: actualEffects(j, result(tx, scopeId, "partial", j.getString("state"), e), boundary)
                    } else if (external) {
                        reservation(jp.parent, tx, scopeId)
                        persist(jp, obj("transactionId" to tx, "scopeId" to scopeId, "state" to "REJECTED", "steps" to JSONArray(), "result" to r))
                    }
                }
            } catch (_: Exception) { }
            r.toString()
        }
    }
    fun recover(token: String, storageDir: String, scopeId: String): String = recover(token, storageDir, scopeId, null)

    @Synchronized internal fun recover(token: String, storageDir: String, scopeId: String, boundary: ScopedFileMutationBackend?, pendingOnly: Boolean = false): String {
        val reports = JSONArray()
        return try {
            own(token)
            boundary?.checkBinding(storageDir, scopeId, write = true)
            boundary?.directory?.requireActive()
            val root = storage(storageDir)
            // Check the shared ledger fresh under this request's token. On the healthy path there
            // are no publications to recover; normal writes and explicit recovery still compact it.
            if (pendingOnly && !blocked(root, scopeId, boundary)) {
                boundary?.directory?.requireActive()
                return obj("scopeId" to scopeId, "recovered" to true, "results" to reports).toString()
            }
            val ordered = journalPaths(root).mapNotNull { jp ->
                val j = journalMetadata(jp, boundary)
                if (j.getString("scopeId") != scopeId || (boundary != null && terminal(j.getString("state")) && j.has("result"))) null
                else jp to j.optLong("sequence", 0)
            }.sortedBy { it.second }
            ordered.forEach { (jp, _) ->
                boundary?.directory?.requireActive()
                val j = journalMetadata(jp, boundary)
                if (j.getString("scopeId") != scopeId) return@forEach
                if (boundary != null) validateScopedJournal(jp, j, boundary)
                val state = j.getString("state")
                when (state) {
                    "COMMITTED" -> if (!j.has("result")) reports.put(finish(root, jp, j, boundary))
                    "ROLLED_BACK", "REJECTED" -> cleanup(j)
                    else -> {
                        val allAfter = j.getJSONArray("steps").objects().all { version(snap(path(it.getString("path")))) == version(it.getJSONObject("after")) }
                        boundary?.directory?.requireActive()
                        if (allAfter && state == "PREPARED") {
                            j.put("state", "COMMITTED"); persist(jp, j); reports.put(finish(root, jp, j, boundary))
                        } else reports.put(compensate(root, jp, j, Failure("INTERRUPTED", "Interrupted transaction"), boundary))
                    }
                }
            }
            if (!pendingOnly) collectGarbage(root, boundary)
            obj("scopeId" to scopeId, "recovered" to !blocked(root, scopeId, boundary), "results" to reports).toString()
        } catch (e: Exception) { obj("scopeId" to scopeId, "recovered" to false, "results" to reports, "error" to obj("code" to (if (e is Failure) e.code else "IO_ERROR"), "message" to e.message)).toString() }
    }
    fun getResult(storageDir: String, transactionId: String): String = getResult(storageDir, transactionId, null)

    @Synchronized internal fun getResult(storageDir: String, transactionId: String, boundary: ScopedFileMutationBackend?): String {
        boundary?.checkBinding(storageDir, boundary.scopeId)
        boundary?.directory?.requireActive()
        val root = if (boundary == null) storage(storageDir) else path(storageDir)
        val j = findJournal(root, transactionId, boundary) ?: return "null"
        val answer = j.optJSONObject("result") ?: actualEffects(j, result(transactionId, j.getString("scopeId"), "partial", j.getString("state")), boundary)
        boundary?.directory?.requireActive()
        return answer.toString()
    }

    /** Inspect only the existing reservation or journal; never acquire a writer or run recovery. */
    @Synchronized internal fun getResultByRequestId(storageDir: String, requestId: String, boundary: ScopedFileMutationBackend): JSONObject? {
        val scope = boundary.scopeId
        boundary.checkBinding(storageDir, scope)
        boundary.directory.requireActive()
        if (requestId.isBlank()) fail("INVALID_REQUEST", "Request ID is required")
        val root = path(storageDir)
        val tx = externalId(scope, requestId)
        val journal = findJournal(root, tx, boundary)
        val answer = if (journal != null) {
            // A live file may have changed since the request. Report only the journal's recorded state.
            journal.optJSONObject("result") ?: obj("found" to true, "transactionId" to tx, "status" to "result_pending",
                "commitState" to journal.getString("state"), "recoveryRequired" to true)
        } else if (Files.exists(reservationPath(root, tx), NOFOLLOW_LINKS)) {
            val record = reservation(root, tx, scope)
            val status = if (record.getString("ownerToken") == owner) "pending" else "interrupted"
            obj("found" to true, "transactionId" to tx, "status" to status)
        } else null
        boundary.directory.requireActive()
        return answer
    }

    private fun findJournal(root: Path, transactionId: String, boundary: ScopedFileMutationBackend?): JSONObject? {
        val p = journalPath(root, transactionId)
        return if (Files.exists(p)) readJournal(p, boundary) else null
    }

    /** Durable UI replay source, including compacted result tombstones. The Lua service
     * owns acknowledgements; reading this list never acknowledges or mutates a result. */
    fun listResults(storageDir: String, scopeId: String): String = listResults(storageDir, scopeId, null)

    @Synchronized internal fun listResults(storageDir: String, scopeId: String, boundary: ScopedFileMutationBackend?): String {
        boundary?.checkBinding(storageDir, scopeId)
        boundary?.directory?.requireActive()
        val root = if (boundary == null) storage(storageDir) else path(storageDir)
        if (boundary != null && Files.notExists(root, NOFOLLOW_LINKS)) return "[]"
        val results = journalPaths(root).mapNotNull { file ->
            val journal = journalMetadata(file, boundary)
            if (journal.getString("scopeId") != scopeId) return@mapNotNull null
            val answer = journal.optJSONObject("result") ?: return@mapNotNull null
            if (boundary != null && !runCatching { validateScopedJournal(file, journal, boundary) }.isSuccess) return@mapNotNull null
            journal.optLong("sequence", 0) to answer
        }.sortedBy { it.first }
        boundary?.directory?.requireActive()
        return JSONArray(results.map { it.second }).toString()
    }

    /** Imports only validated history data. No operation here publishes into the project. */
    @Synchronized fun importLegacy(token: String, storageDir: String, scopeId: String, legacyJson: String): String {
        val warnings = JSONArray()
        return try {
            own(token)
            if (legacyJson.toByteArray(Charsets.UTF_8).size > 4 * 1024 * 1024) fail("LEGACY_LIMIT", "Legacy source exceeds 4 MiB")
            val root = storage(storageDir)
            val sourceHash = hash(legacyJson.toByteArray(Charsets.UTF_8))
            val migrationId = hash((scopeId + "\n" + sourceHash).toByteArray(Charsets.UTF_8))
            val marker = root.resolve("migration-$migrationId.json")
            if (attributes(marker) != null) return read(marker).toString()
            val idx = index(root)
            if (idx.optString("migrationId") == migrationId) {
                val done = obj("imported" to true, "migratedCount" to (idx.getJSONArray("undo").length() + idx.getJSONArray("redo").length()), "warnings" to JSONArray().put("Legacy text snapshots restore only their stored UTF-8 representation"))
                persist(marker, done)
                return done.toString()
            }
            if (idx.getJSONArray("undo").length() > 0 || idx.getJSONArray("redo").length() > 0 || blocked(root, scopeId)) fail("HISTORY_EXISTS", "Existing native history is preserved; legacy source must remain isolated")
            if (journalPaths(root).any { read(it).optString("legacyImport") != migrationId }) fail("HISTORY_EXISTS", "Native records already exist; legacy source must remain isolated")
            val source = JSONObject(legacyJson)
            val scope = path(scopeId)
            fun scoped(value: String): Path {
                val p = path(value)
                if (!p.startsWith(scope) || p == scope || root.startsWith(p) || p.startsWith(root)) fail("LEGACY_SCOPE", "Legacy path is outside scope: $p")
                return p
            }
            var textWarning = false
            fun convert(old: JSONObject, expected: Path): JSONObject {
                if (scoped(old.getString("path")) != expected) fail("LEGACY_PATH", "Snapshot path does not match operation")
                val kind = old.getString("kind")
                if (kind == "missing") return missing()
                val entries = mutableMapOf<String, JSONObject>()
                fun file(e: JSONObject, relative: String) {
                    if (e.getString("kind") != "file") fail("LEGACY_SCHEMA", "Directory files must be regular files")
                    val content = e.getString("content")
                    val bytes = when (e.optString("encoding")) {
                        "base64" -> {
                            if (content.length % 4 != 0 || !Regex("[A-Za-z0-9+/]*={0,2}").matches(content)) fail("LEGACY_ENCODING", "Invalid base64")
                            Base64.getDecoder().decode(content).also { if (Base64.getEncoder().encodeToString(it) != content) fail("LEGACY_ENCODING", "Non-canonical base64") }
                        }
                        "" -> { textWarning = true; content.toByteArray(Charsets.UTF_8) }
                        else -> fail("LEGACY_ENCODING", "Unsupported legacy encoding")
                    }
                    if (entries.containsKey(relative)) fail("LEGACY_PATH", "Duplicate manifest entry")
                    entries[relative] = obj("path" to relative, "kind" to "file", "contentBase64" to Base64.getEncoder().encodeToString(bytes))
                }
                if (kind == "file") file(old, "")
                else if (kind == "dir") {
                    entries[""] = obj("path" to "", "kind" to "dir")
                    fun relative(value: String): String {
                        val child = scoped(value)
                        if (child == expected || !child.startsWith(expected)) fail("LEGACY_PATH", "Manifest child outside root")
                        return expected.relativize(child).joinToString("/")
                    }
                    val dirs = old.getJSONArray("dirs")
                    for (i in 0 until dirs.length()) {
                        val rel = relative(dirs.getString(i))
                        if (entries.containsKey(rel)) fail("LEGACY_PATH", "Duplicate directory")
                        entries[rel] = obj("path" to rel, "kind" to "dir")
                    }
                    old.getJSONArray("files").objects().forEach { file(it, relative(it.getString("path"))) }
                    for (rel in entries.keys.toList()) {
                        var parent = rel.substringBeforeLast('/', "")
                        while (parent.isNotEmpty()) {
                            val existing = entries[parent]
                            if (existing != null && existing.getString("kind") != "dir") fail("LEGACY_PATH", "File used as parent")
                            entries.putIfAbsent(parent, obj("path" to parent, "kind" to "dir"))
                            parent = parent.substringBeforeLast('/', "")
                        }
                    }
                } else fail("LEGACY_SCHEMA", "Unsupported snapshot kind")
                // Match snap's depth-first lexical traversal, rather than dirs-first ordering.
                val ordered = JSONArray()
                fun visit(rel: String) {
                    val e = entries.getValue(rel); ordered.put(e)
                    if (e.getString("kind") == "dir") entries.keys.filter { it.isNotEmpty() && it.substringBeforeLast('/', "") == rel }.sorted().forEach(::visit)
                }
                visit("")
                return snapshot(kind, ordered).also(::validateSnapshot)
            }
            val projection = obj("undo" to JSONArray(), "redo" to JSONArray(), "applied" to JSONArray(), "migrationId" to migrationId)
            val records = mutableListOf<Pair<Path, JSONObject>>()
            var count = 0
            for (direction in listOf("undo", "redo")) {
                val oldStack = source.getJSONArray(direction)
                if (oldStack.length() > 10) fail("LEGACY_LIMIT", "Legacy stack exceeds 10 entries")
                oldStack.objects().forEachIndexed { index, old ->
                    if (old.getString("scope") != scopeId) fail("LEGACY_SCOPE", "Legacy scope mismatch; source remains isolated")
                    old.getString("id")
                    val args = old.getJSONObject("args")
                    val kind = when (old.getString("name")) {
                        "create_file", "write_file", "edit_file", "patch_file", "replace_in_file", "apply_patch", "append_file" -> "write"
                        "create_directory", "create_dir", "mkdir" -> "mkdir"
                        "delete_file", "delete_directory" -> "delete"
                        "rename_file" -> "rename"
                        else -> fail("LEGACY_OPERATION", "Unsupported legacy operation")
                    }
                    val paths = mutableListOf(scoped(args.getString("path")))
                    if (kind == "rename") paths.add(scoped(args.getString("new_path")))
                    val before = old.getJSONArray("before"); val after = old.getJSONArray("after")
                    if (before.length() != paths.size || after.length() != paths.size) fail("LEGACY_SCHEMA", "Snapshot count mismatch")
                    val steps = JSONArray()
                    paths.forEachIndexed { n, p ->
                        val b = convert(before.getJSONObject(n), p); val a = convert(after.getJSONObject(n), p)
                        steps.put(obj("path" to p.toString(), "displayPath" to p.toString(), "before" to b, "after" to a,
                            "beforeLogical" to summary(b), "afterLogical" to summary(a),
                            "stage" to p.parent.resolve(".mutation-${id()}.stage").toString(), "backup" to p.parent.resolve(".mutation-${id()}.backup").toString()))
                    }
                    for (side in listOf("before", "after")) {
                        val entries = steps.objects().flatMap { it.getJSONObject(side).getJSONArray("entries").objects() }
                        if (entries.size > MAX_FILES || entries.sumOf { if (it.getString("kind") == "file") Base64.getDecoder().decode(it.getString("contentBase64")).size.toLong() else 0L } > MAX_BYTES) fail("LEGACY_LIMIT", "Transaction snapshot exceeds budget")
                    }
                    val b = steps.getJSONObject(0).getJSONObject("before")
                    val a = steps.getJSONObject(0).getJSONObject("after")
                    when (kind) {
                        "write" -> if (a.getString("kind") != "file" || b.getString("kind") == "dir") fail("LEGACY_SCHEMA", "Invalid write snapshots")
                        "mkdir" -> if (a.getString("kind") != "dir" || b.getString("kind") != "missing") fail("LEGACY_SCHEMA", "Invalid mkdir snapshots")
                        "delete" -> if (a.getString("kind") != "missing") fail("LEGACY_SCHEMA", "Invalid delete snapshots")
                        "rename" -> if (a.getString("kind") != "missing" || b.getString("kind") == "missing" || steps.getJSONObject(1).getJSONObject("before").getString("kind") != "missing" || version(steps.getJSONObject(1).getJSONObject("after")) != version(b)) fail("LEGACY_SCHEMA", "Invalid rename snapshots")
                    }
                    val tx = "legacy-$migrationId-$direction-$index"
                    val op = obj("kind" to kind, "path" to paths[0].toString())
                    if (paths.size == 2) op.put("target", paths[1].toString())
                    val r = result(tx, scopeId, "unchanged", "COMMITTED").put("legacyImported", true)
                    r.put("history", obj("recorded" to true, "persisted" to true))
                    val j = obj("schemaVersion" to 1, "transactionId" to tx, "scopeId" to scopeId, "state" to "COMMITTED", "sequence" to nextSequence(root),
                        "operation" to op, "steps" to steps, "parents" to JSONArray(paths.map { it.parent.toString() }.distinct()),
                        "mode" to "execute", "historyId" to "", "result" to r, "directorySynced" to false, "legacyImport" to migrationId)
                    val jp = journalPath(root, tx)
                    validateJournal(jp, j)
                    records.add(jp to j)
                    projection.getJSONArray(direction).put(tx); count++
                }
            }
            if (records.sumOf { it.second.toString().toByteArray(Charsets.UTF_8).size.toLong() } > 4L * 1024 * 1024) fail("LEGACY_LIMIT", "Converted history exceeds 4 MiB")
            if (textWarning) warnings.put("Legacy text snapshots restore only stored UTF-8 text; previously damaged original bytes cannot be recovered")
            // All validation completes before any imported journal is published. On a crash,
            // deterministic IDs allow retry; the single atomic index is the activation point.
            records.forEach { (p, j) -> persist(p, j) }
            hit("legacy-journals")
            persist(root.resolve("history.json"), projection)
            hit("legacy-projection")
            val done = obj("imported" to true, "migratedCount" to count, "warnings" to warnings)
            persist(marker, done)
            done.toString()
        } catch (e: Exception) {
            obj("imported" to false, "migratedCount" to 0, "warnings" to warnings,
                "error" to obj("code" to (if (e is Failure) e.code else "LEGACY_INVALID"), "message" to e.message)).toString()
        }
    }
    fun editorSaveLimitBytes(): Int = MAX_BYTES

    fun saveText(token: String, path: String, text: String, expectedVersion: String): String {
        val local = if (token.isEmpty()) tryAcquire("editor") else token
        var published = false
        var beforeSnapshot: JSONObject? = null
        var directory: AuthorizedProjectDirectory? = null
        return try {
            directory = synchronized(ownership) {
                own(local)
                ownerDirectory
            }
            // An inbound prepare uses the transaction token to save a dirty buffer.
            // It must follow the same directory authorization as the tool itself.
            directory?.requireActive()
            val p = directory?.path(path) ?: path(path)
            val before = snap(p)
            beforeSnapshot = before
            if (before.getString("kind") == "dir") fail("IS_DIRECTORY", "Cannot save over directory")
            if (version(before) != expectedVersion) fail("CONFLICT", "Editor version changed")
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_BYTES) fail("SNAPSHOT_LIMIT", "Content exceeds 1.5 MiB")
            val written = snapshot("file", JSONArray().put(obj("path" to "", "kind" to "file", "contentBase64" to Base64.getEncoder().encodeToString(bytes))))
            val temp = Files.createTempFile(p.parent, ".save-", ".tmp")
            var synced = false
            try {
                FileChannel.open(temp, WRITE, TRUNCATE_EXISTING).use { c ->
                    val b = ByteBuffer.wrap(bytes); while (b.hasRemaining()) c.write(b); c.force(true)
                }
                hit("save-staged")
                fun publish() {
                    directory?.requireActive()
                    checkVersion(p, before)
                    directory?.requireActive()
                    Files.move(temp, p, ATOMIC_MOVE, REPLACE_EXISTING)
                    published = true
                    synced = syncDir(p.parent)
                    hit("save-published")
                    directory?.requireCurrentDirectory()
                    checkVersion(p, written)
                }
                if (p.fileName.toString() == "init.lua") {
                    InitConfigLock.withLock(p, ::publish)
                } else {
                    publish()
                }
            } finally { if (directory?.isCurrentDirectory() != false) Files.deleteIfExists(temp) }
            result("", "", "committed", "COMMITTED").apply {
                put("version", version(written))
                put("durability", obj("journal" to false, "directorySynced" to synced, "atomic" to true))
                getJSONArray("changes").put(obj("kind" to "write", "path" to p.toString(), "beforeVersion" to expectedVersion, "afterVersion" to version(written), "beforeKind" to before.getString("kind"), "afterKind" to "file"))
            }.toString()
        } catch (e: Exception) {
            val error = if (e is InitConfigBusyException) Failure("BUSY", e.message.orEmpty()) else e
            val r = result("", "", if (published) "partial" else "rejected", if (published) "COMMITTED" else "REJECTED", error)
            if (published) {
                try {
                    directory?.requireCurrentDirectory()
                    val p = path(path); val actual = snap(p)
                    r.put("observedVersion", version(actual))
                    r.getJSONArray("changes").put(obj("kind" to "write", "path" to p.toString(), "beforeVersion" to expectedVersion,
                        "afterVersion" to version(actual), "beforeKind" to beforeSnapshot?.getString("kind"), "afterKind" to actual.getString("kind"), "verified" to true))
                } catch (unknown: Exception) {
                    r.put("unknownPaths", JSONArray().put(obj("path" to path, "code" to "UNKNOWN_EFFECTS", "message" to unknown.message)))
                }
            }
            r.toString()
        }
        finally { if (token.isEmpty()) release(local) }
    }
}
