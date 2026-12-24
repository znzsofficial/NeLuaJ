package com.nekolaska.apk

import android.content.Context
import com.nekolaska.ktx.io.mkdirsIfNotExists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/** Coordinates APKEditor state and owns all temporary build directories. */
internal object BuildWorkspace {
    val mutex = Mutex()
    private val active = mutableSetOf<File>()

    fun create(context: Context): File = synchronized(active) {
        val root = root(context).mkdirsIfNotExists()
        Files.createTempDirectory(root.toPath(), "build-").toFile().also { active.add(it) }
    }

    fun release(workspace: File): Boolean {
        try {
            return workspace.deleteRecursively()
        } finally {
            synchronized(active) { active.remove(workspace) }
        }
    }

    private fun root(context: Context): File = context.cacheDir.resolve("apk_builds")

    fun decompileCache(cacheRoot: File): File =
        cacheRoot.resolve("apk_decompile_cache")

    fun decompileCacheMarker(cacheRoot: File): File =
        cacheRoot.resolve("apk_decompile_cache.marker")

    suspend fun clearCaches(context: Context): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val cacheCleared = listOf(
                context.cacheDir.resolve("apk"),
                context.cacheDir.resolve("apk_editor"),
                decompileCache(context.cacheDir),
                decompileCacheMarker(context.cacheDir)
            ).all { !it.exists() || it.deleteRecursively() }
            val workspacesCleared = synchronized(active) {
                val builds = root(context)
                if (active.isEmpty()) {
                    !builds.exists() || builds.deleteRecursively()
                } else {
                    builds.listFiles()?.filterNot(active::contains)?.all(File::deleteRecursively) == true
                }
            }
            cacheCleared && workspacesCleared
        }
    }
}
