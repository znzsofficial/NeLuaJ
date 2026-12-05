package com.androlua.layout

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import coil3.ImageLoader
import coil3.asDrawable
import coil3.executeBlocking
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.target.ImageViewTarget
import com.androlua.LuaContext
import github.znzsofficial.neluaj.R
import org.luaj.LuaError
import org.luaj.LuaValue
import org.luaj.android.res
import java.io.File

/**
 * `src` and project-scoped `background`: share drawable discovery with [res].
 * Project files resolve before publishing the preview; remote requests stay asynchronous.
 */
internal class LayoutSrcLoader(
    private val context: Context,
    private val luaContext: LuaContext,
    private val projectRoot: File?,
    private val drawableForView: (Drawable) -> Drawable,
) {
    private val imageLoader: ImageLoader by lazy(LazyThreadSafetyMode.NONE) { context.imageLoader }
    private val fileCache = HashMap<String, File?>(16)

    fun apply(rawValue: LuaValue, hostView: View, viewLua: LuaValue, background: Boolean = false) {
        when {
            rawValue.isuserdata(Bitmap::class.java) -> {
                val bitmap = rawValue.touserdata(Bitmap::class.java) as Bitmap
                if (background) hostView.background = BitmapDrawable(context.resources, bitmap)
                else viewLua.jset("ImageBitmap", bitmap)
            }
            rawValue.isuserdata(Drawable::class.java) -> {
                val drawable = rawValue.touserdata(Drawable::class.java) as Drawable
                applyDrawable(hostView, viewLua, drawableForView(drawable), background)
            }
            rawValue.isstring() || rawValue.isnumber() -> {
                val raw = rawValue.tojstring()?.trim().orEmpty()
                if (raw.isEmpty()) return
                when {
                    isDrawableResourceRef(raw) -> applyDrawableRef(raw, hostView, viewLua, background)
                    projectRoot == null || uriScheme.containsMatchIn(raw) -> enqueue(raw, hostView, viewLua, background)
                    else -> {
                        val path = File(raw)
                        val file = if (path.isAbsolute) path else File(projectRoot, raw)
                        if (!file.isFile) throw LuaError("未找到图片 '$raw'")
                        applyFile(file, hostView, viewLua, background)
                    }
                }
            }
            else -> throw LuaError(
                "src 需要 Bitmap / Drawable / 路径 / URL / @drawable/name，实际为 ${rawValue.typename()}"
            )
        }
    }

    private fun isDrawableResourceRef(raw: String): Boolean =
        raw.startsWith("@drawable/") ||
            raw.startsWith("@android:drawable/") ||
            raw.startsWith("drawable/")

    private fun resourceName(raw: String): Pair<String, Boolean> = when {
        raw.startsWith("@android:drawable/") ->
            raw.removePrefix("@android:drawable/") to true
        raw.startsWith("@drawable/") ->
            raw.removePrefix("@drawable/") to false
        raw.startsWith("drawable/") ->
            raw.removePrefix("drawable/") to false
        else -> raw to false
    }

    private fun applyDrawableRef(raw: String, hostView: View, viewLua: LuaValue, background: Boolean) {
        val (name, framework) = resourceName(raw)
        if (name.isNotBlank()) {
            res.loadAndroidDrawable(context, name, framework)?.let {
                applyDrawable(hostView, viewLua, it, background)
                return
            }
            if (!framework) {
                findProjectFile(name)?.let {
                    if (applyFile(it, hostView, viewLua, background)) return
                }
            }
        }
        val key = if (background) "background" else "src"
        throw LuaError(
            if (framework) "$key 未找到 android drawable「$raw」"
            else "$key 未找到 drawable「$raw」（已查 R.drawable / 工程 res/drawable）"
        )
    }

    private fun projectBase(name: String): String? = try {
        projectRoot?.resolve("res/drawable/$name")?.absolutePath
            ?: luaContext.getLuaPath("res/drawable", name)
    } catch (_: Exception) {
        null
    }

    private fun findProjectFile(name: String): File? {
        if (fileCache.containsKey(name)) return fileCache[name]
        val file = projectBase(name)?.let { res.findDrawableFile(it) }
        if (projectRoot != null || (file != null && file.extension != "lua")) fileCache[name] = file
        return file
    }

    private fun applyFile(file: File, hostView: View, viewLua: LuaValue, background: Boolean): Boolean {
        val drawable = when {
            file.extension.equals("lua", ignoreCase = true) -> {
                if (projectRoot == null) runCatching { loadProjectLua(file) }.getOrNull() ?: return false
                else loadProjectLua(file) ?: throw LuaError("图片脚本 '${file.name}' 未返回 Drawable 或 Bitmap")
            }
            projectRoot == null -> {
                enqueue(file, hostView, viewLua, background)
                return true
            }
            else -> imageLoader.executeBlocking(ImageRequest.Builder(context).data(file).build())
                .image?.asDrawable(context.resources) ?: throw LuaError("无法解码图片 '${file.name}'")
        }
        applyDrawable(hostView, viewLua, drawableForView(drawable), background)
        return true
    }

    private fun loadProjectLua(file: File): Drawable? {
        val globals = luaContext.luaState
        val v = globals.loadfile(file.absolutePath, globals).call()
        return when {
            v.isnil() -> null
            v.isuserdata(Drawable::class.java) ->
                v.touserdata(Drawable::class.java) as Drawable
            v.isuserdata(Bitmap::class.java) ->
                BitmapDrawable(
                    context.resources,
                    v.touserdata(Bitmap::class.java) as Bitmap
                )
            else -> null
        }
    }

    private fun enqueue(data: Any, hostView: View, viewLua: LuaValue, background: Boolean) {
        if (background) {
            imageLoader.enqueue(
                ImageRequest.Builder(context).data(data)
                    .target { hostView.background = it.asDrawable(context.resources) }
                    .build()
            )
            return
        }
        if (hostView is ImageView) {
            imageLoader.enqueue(
                ImageRequest.Builder(context)
                    .data(data)
                    .target(ImageViewTarget(hostView))
                    .build()
            )
            return
        }
        (hostView.getTag(R.id.tag_layout_src_disposable) as? Disposable)?.dispose()
        var currentDisposable: Disposable? = null
        val disposable = imageLoader.enqueue(
            ImageRequest.Builder(context)
                .data(data)
                .target { image ->
                    if (hostView.getTag(R.id.tag_layout_src_disposable) !== currentDisposable) return@target
                    val d = image.asDrawable(context.resources)
                    val apply = Runnable {
                        if (hostView.getTag(R.id.tag_layout_src_disposable) === currentDisposable) {
                            viewLua.jset("ImageDrawable", d)
                        }
                    }
                    if (hostView.isAttachedToWindow) apply.run()
                    else hostView.post(apply)
                }
                .build()
        )
        currentDisposable = disposable
        hostView.setTag(R.id.tag_layout_src_disposable, disposable)
    }

    private fun applyDrawable(hostView: View, viewLua: LuaValue, d: Drawable, background: Boolean) {
        when {
            background -> hostView.background = d
            hostView is ImageView -> hostView.setImageDrawable(d)
            else -> viewLua.jset("ImageDrawable", d)
        }
    }

    companion object {
        private val uriScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    }
}
