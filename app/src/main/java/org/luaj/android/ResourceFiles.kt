package org.luaj.android

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import coil3.asDrawable
import coil3.executeBlocking
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import com.androlua.LuaContext
import org.luaj.Globals
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.Locale

internal class ResourcePaths(private val context: LuaContext, val projectRoot: File? = null) {
    fun directory(path: String): File = projectRoot?.let { File(it, path) } ?: File(context.getLuaPath(path))

    fun file(directory: String, name: String): File = projectRoot?.let { File(File(it, directory), name) }
        ?: File(context.getLuaPath(directory, name))

    fun list(path: String): LuaTable = LuaTable().apply {
        directory(path).list()?.forEachIndexed { index, name -> set(index + 1, name) }
    }

    fun drawable(name: String): File? = ResourceDrawables.findFile(file("res/drawable", name))

    fun loadLayout(globals: Globals, name: String): LuaValue =
        globals.loadfile(file("res/layout", "$name.lua").absolutePath, globals).call()
}

/** Shared discovery; callers decide whether to inflate, decode or enqueue the chosen resource. */
internal object ResourceDrawables {
    private val issuedScripts = IssuedDrawables()

    sealed interface Source {
        data class Packaged(val drawable: Drawable) : Source
        data class Local(val file: File) : Source
    }

    val imageExtensions = listOf("png", "jpg", "gif", "webp", "jpeg", "svg", "bmp", "heif", "heic", "avif")

    fun isScript(file: File): Boolean = file.extension.equals("lua", ignoreCase = true)

    fun findFile(base: File): File? {
        if ((base.extension.lowercase(Locale.ROOT) in imageExtensions || isScript(base)) && base.isFile) {
            return base
        }
        for (extension in imageExtensions) {
            val candidate = File("$base.$extension")
            if (candidate.isFile) return candidate
        }
        return File("$base.lua").takeIf { it.isFile }
    }

    fun resolve(context: Context, name: String, framework: Boolean = false, findLocal: () -> File?): Source? {
        if (name.isBlank()) return null
        val packageName = if (framework) "android" else context.packageName
        val candidates = if (framework) listOf(name) else listOf(name, "ic_$name")
        for (candidate in candidates) {
            val id = context.resources.getIdentifier(candidate, "drawable", packageName)
            if (id != 0) {
                val drawable = ContextCompat.getDrawable(context, id)
                if (drawable != null) return Source.Packaged(drawable.mutate())
            }
        }
        return if (framework) null else findLocal()?.let { Source.Local(it) }
    }

    fun loadScript(globals: Globals, file: File): LuaValue = globals.loadfile(file.absolutePath, globals).call()

    fun scriptInstance(context: Context, file: File, prototype: Drawable): Drawable {
        val instance = copy(context, prototype) ?: prototype
        if (instance.callback != null || !issuedScripts.add(instance)) {
            throw LuaError("Drawable '${file.absolutePath}' must return a fresh or copyable instance")
        }
        return instance
    }

    private fun copy(context: Context, drawable: Drawable): Drawable? {
        val copy = drawable.constantState?.newDrawable(context.resources) ?: return null
        if (copy === drawable || copy.callback != null) return null
        val instance = copy.mutate()
        if (instance === drawable || instance.callback != null) return null
        val bounds: Rect? = drawable.bounds
        if (bounds != null) instance.setBounds(bounds)
        instance.setLevel(drawable.level)
        val state: IntArray? = drawable.state
        if (state != null) instance.setState(state)
        instance.alpha = drawable.alpha
        drawable.colorFilter?.let { instance.colorFilter = it }
        return instance
    }

    fun decodeDrawable(context: Context, file: File): Drawable? = decode(context, file)?.asDrawable(context.resources)

    fun decodeBitmap(context: Context, file: File) = decode(context, file)?.toBitmap()

    private fun decode(context: Context, file: File) = context.imageLoader.executeBlocking(
        ImageRequest.Builder(context).data(file).build()
    ).image
}

/** Tracks issued objects without retaining them or depending on a custom Drawable's equals(). */
private class IssuedDrawables {
    private val expired = ReferenceQueue<Drawable>()
    private val instances = HashSet<Reference>()

    @Synchronized
    fun add(drawable: Drawable): Boolean {
        while (true) {
            val reference = expired.poll() as? Reference ?: break
            instances.remove(reference)
        }
        return instances.add(Reference(drawable, expired))
    }

    private class Reference(drawable: Drawable, queue: ReferenceQueue<Drawable>) : WeakReference<Drawable>(drawable, queue) {
        private val identity = System.identityHashCode(drawable)

        override fun hashCode(): Int = identity

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            val drawable = get() ?: return false
            return other is Reference && drawable === other.get()
        }
    }
}
