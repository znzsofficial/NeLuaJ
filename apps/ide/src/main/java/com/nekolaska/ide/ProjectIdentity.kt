package com.nekolaska.ide

import com.nekolaska.io.AtomicFile
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Private keys are never read from a user project, copied into a ZIP or used to authorize a path. */
internal data class ProjectIdentity(val key: String, val runtime: UUID) {
    init { require(HASH.matches(key)) { "工程标识损坏" } }

    companion object {
        val HASH = Regex("[0-9a-f]{64}")

        // Adopt the two pre-existing namespaces in place, including closed tabs' drafts.
        fun pathKey(root: File) = DeckHistory.digest(FileMutationEngine.path(root.path).toString())
        fun original(root: File) = ProjectIdentity(pathKey(root),
            UUID.nameUUIDFromBytes(root.canonicalPath.toByteArray()))

        fun fresh() = ProjectIdentity(DeckHistory.digest(UUID.randomUUID().toString()), UUID.randomUUID())

        fun stamp(root: File): String {
            val path = FileMutationEngine.path(root.path)
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attributes.isDirectory && !attributes.isOther) { "工程目录已改变" }
            val key = attributes.fileKey() ?: attributes.creationTime()
            return DeckHistory.digest(key.toString())
        }
    }
}

/** One small, bounded pointer per name. A vacated name must never fall back to its old path hash. */
internal class ProjectBindings(private val state: File) {
    private fun pointer(root: File) = state.resolve("bindings/${ProjectIdentity.pathKey(root)}.id")

    fun known(root: File) = !Files.notExists(FileMutationEngine.path(pointer(root).path), NOFOLLOW_LINKS)

    fun resolve(root: File, stamp: String, register: Boolean): ProjectIdentity? {
        val record = read(pointer(root))
        if (record != null && record != VACANT) {
            val fields = record.split('\t')
            require(fields.size == 3 && ProjectIdentity.HASH.matches(fields[0])) { "工程标识损坏，原记录已保留" }
            val identity = ProjectIdentity(fields[1], UUID.fromString(fields[2]))
            if (fields[0] == stamp) return identity
        }
        // An externally replaced directory or a newly created namesake has no claim on private data.
        val identity = when {
            record == null -> ProjectIdentity.original(root)
            register -> ProjectIdentity.fresh()
            else -> return null
        }
        if (register) bind(root, stamp, identity)
        return identity
    }

    fun bind(root: File, stamp: String, id: ProjectIdentity) = write(pointer(root), "$stamp\t${id.key}\t${id.runtime}")
    fun vacate(root: File) = write(pointer(root), VACANT)

    companion object {
        private const val VACANT = "vacant"

        fun read(file: File): String? = try {
            val bytes = FileMutationEngine.readFileBytes(FileMutationEngine.path(file.path), 4096)
            requireNotNull(FileMutationEngine.decodeUtf8(bytes)) { "工程记录编码损坏" }
        } catch (_: NoSuchFileException) { null }

        fun write(file: File, value: String) {
            val bytes = value.toByteArray()
            require(bytes.size <= 4096)
            AtomicFile.replaceBytesOrThrow(FileMutationEngine.path(file.path).toString(), bytes)
        }
    }
}
