package com.nekolaska.mcp.server

import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.ScopedFileMutationBackend
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID

/** One explicitly authorized project per activation. Navigation is not authorization. */
class McpProjectRegistry private constructor(private val directory: AuthorizedProjectDirectory, val writable: Boolean) {
    constructor(projectRoot: String, writable: Boolean) : this(AuthorizedProjectDirectory(projectRoot), writable)

    val handle: String = UUID.randomUUID().toString()
    val projectRoot: String get() = directory.scopeId

    fun isActive(): Boolean = directory.isActive()
    fun revoke() = directory.revoke()

    fun renewAuthorization(): McpProjectRegistry? = directory.renew()?.let { McpProjectRegistry(it, writable) }

    fun fileBackend(storageDir: String): ScopedFileMutationBackend = ScopedFileMutationBackend(directory, storageDir, writable)

    internal fun requireActive() = directory.requireActive()

    fun authorize(value: String, write: Boolean = false) {
        requireActive()
        check(value == handle) { "Invalid projectHandle" }
        check(!write || writable) { "Project is read-only" }
    }

    fun resolve(relative: String, allowRoot: Boolean = false): Path {
        requireActive()
        require(relative.length <= 4096 && !relative.contains('\\') && !relative.contains('\u0000')) { "Invalid relative path" }
        val input = Paths.get(relative)
        require(!input.isAbsolute && input.none { it.toString() == ".." || it.toString().contains(':') }) { "Project-relative path required" }
        return directory.path(directory.root.resolve(input).toString(), allowRoot)
    }

    fun relative(path: Path): String = directory.root.relativize(path).joinToString("/")
}
