package com.nekolaska.ktx.io

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.atomic.AtomicBoolean

internal class InitConfigBusyException : IOException("Another operation is saving project settings")

/** Shared by the IDE and Builder. Keep the lock inode stable when replacing init.lua. */
internal object InitConfigLock {
    const val FILE_NAME = ".neluaj-init.lock"
    private val publishing = AtomicBoolean()

    fun <T> withLock(target: Path, publish: () -> T): T {
        // On some systems a second channel's close can release this process's lock.
        if (!publishing.compareAndSet(false, true)) throw InitConfigBusyException()
        try {
            val lockPath = target.parent.toRealPath().resolve(FILE_NAME)
            return FileChannel.open(lockPath, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                val lock = try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                } ?: throw InitConfigBusyException()
                lock.use { publish() }
            }
        } finally {
            publishing.set(false)
        }
    }
}
