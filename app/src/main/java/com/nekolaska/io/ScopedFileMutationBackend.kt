package com.nekolaska.io

import org.json.JSONObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal class FileMutationFailure(val code: String, message: String) : IOException(message)

/** The spelling of scopeId is the journal key. Access is confined to the captured directory. */
internal class AuthorizedProjectDirectory private constructor(val scopeId: String, private val captured: Identity) {
    constructor(scopeId: String) : this(scopeId, capture(scopeId))

    private data class Identity(val root: Path, val key: Any)
    val root: Path get() = captured.root
    @Volatile private var active = true

    fun revoke() { active = false }

    fun isCurrentDirectory(): Boolean {
        val same = try { FileMutationEngine.path(scopeId) == root && identityAt(root) == captured.key }
        catch (_: Exception) { false }
        if (!same) revoke()
        return same
    }

    fun isActive(): Boolean = active && isCurrentDirectory() && active

    fun renew(): AuthorizedProjectDirectory? = if (isActive()) AuthorizedProjectDirectory(scopeId, captured) else null

    fun requireActive() {
        if (!isActive()) throw FileMutationFailure("SCOPE_REVOKED", "Project authorization revoked")
    }

    /** After publication starts, explicit revocation must not interrupt settlement in the same directory. */
    fun requireCurrentDirectory() {
        if (!isCurrentDirectory()) throw FileMutationFailure("SCOPE_REVOKED", "Authorized project directory changed")
    }

    fun path(value: String, allowRoot: Boolean = false, checkLinks: Boolean = true): Path {
        val path = FileMutationEngine.physicalPath(value)
        if (!path.startsWith(root) || (!allowRoot && path == root)) {
            throw FileMutationFailure("SCOPE_MISMATCH", "Path is outside the authorized project")
        }
        if (checkLinks) FileMutationEngine.rejectLinks(path)
        return path
    }

    private companion object {
        fun capture(scopeId: String): Identity {
            val root = FileMutationEngine.path(scopeId)
            return Identity(root, identityAt(root) ?: error("Cannot identify the project directory"))
        }

        fun identityAt(path: Path): Any? {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attrs.isDirectory || attrs.isOther) return null
            attrs.fileKey()?.let { return it }
            // The Windows JVM provider does not always expose the file key.
            if (System.getProperty("os.name", "").startsWith("Windows")) return attrs.creationTime()
            return null
        }
    }
}

/** Fixed storage/scope facade; the public signatures are used by the editor-independent Lua service. */
class ScopedFileMutationBackend internal constructor(
    internal val directory: AuthorizedProjectDirectory,
    private val storageDir: String,
    private val writable: Boolean,
) {
    internal val scopeId: String get() = directory.scopeId

    init {
        val store = FileMutationEngine.physicalPath(storageDir)
        require(!store.startsWith(directory.root) && !directory.root.startsWith(store)) { "Journal storage overlaps the authorized project" }
    }

    internal fun checkBinding(storage: String, scope: String, write: Boolean = false) {
        if (storage != storageDir || scope != scopeId) throw FileMutationFailure("SCOPE_MISMATCH", "Transaction is outside the authorized scope")
        if (write) requireWritable()
    }

    private fun requireWritable() {
        if (!writable) throw FileMutationFailure("READ_ONLY", "Project is read-only")
    }

    fun tryAcquire(requestId: String): String {
        requireWritable()
        if (!directory.isActive()) return ""
        return FileMutationEngine.tryAcquire(requestId, directory)
    }

    fun release(token: String) = FileMutationEngine.release(token)

    fun beginExternal(token: String, storageDir: String, scopeId: String, requestId: String, requestJson: String): String =
        FileMutationEngine.beginExternal(token, storageDir, scopeId, requestId, requestJson, this)

    fun finishExternal(token: String, storageDir: String, requestId: String, resultJson: String): String =
        FileMutationEngine.finishExternal(token, storageDir, requestId, resultJson, this)

    fun peek(storageDir: String, direction: String): String = FileMutationEngine.peek(storageDir, direction, this)

    fun historyExternal(token: String, storageDir: String, scopeId: String, direction: String, expectedId: String, transactionId: String): String =
        FileMutationEngine.historyExternal(token, storageDir, scopeId, direction, expectedId, transactionId, this)

    fun observe(path: String): String = FileMutationEngine.observe(path, directory)

    internal fun inspect(path: Path, maxBytes: Int = FileMutationEngine.MAX_BYTES, allowDirectory: Boolean = true) =
        FileMutationEngine.inspect(path.toString(), directory, maxBytes, allowDirectory)

    fun execute(token: String, storageDir: String, requestJson: String): String = FileMutationEngine.execute(token, storageDir, requestJson, this)

    fun recover(token: String, storageDir: String, scopeId: String): String = FileMutationEngine.recover(token, storageDir, scopeId, this)

    fun recoverPending(token: String, storageDir: String, scopeId: String): String =
        FileMutationEngine.recover(token, storageDir, scopeId, this, pendingOnly = true)

    fun listResults(storageDir: String, scopeId: String): String = FileMutationEngine.listResults(storageDir, scopeId, this)

    fun getResult(storageDir: String, transactionId: String): String = FileMutationEngine.getResult(storageDir, transactionId, this)

    internal fun getResultByRequestId(requestId: String): JSONObject? =
        FileMutationEngine.getResultByRequestId(storageDir, requestId, this)
}
