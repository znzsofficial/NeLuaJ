package org.luaj.android

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.graphics.BlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.androlua.LuaContext
import com.androlua.LuaLayout
import com.nekolaska.ktx.toLuaValue
import org.luaj.Globals
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.TwoArgFunction
import java.io.File
import java.util.Locale

class res(private val context: LuaContext) : TwoArgFunction() {
    override fun call(modName: LuaValue, env: LuaValue): LuaValue {
        val resources = createTable(env.checkglobals(), ResourcePaths(context))
        env["res"] = resources
        if (!env["package"].isnil()) env["package"]["loaded"]["res"] = resources
        return NIL
    }

    private fun createTable(globals: Globals, paths: ResourcePaths): LuaTable {
        val activity = context as? Activity
        val language = ResourceLanguage(paths, globals) {
            activity?.resources?.configuration?.locales?.get(0) ?: Locale.getDefault()
        }
        val layouts = LayoutResources(paths) { paths.loadLayout(globals, it) }
        return ResourceTable(paths.projectRoot, language).apply {
            set("string", ResourceOverlay(paths, globals, "res/string", language::current))
            set("plurals", ResourcePlurals(paths, globals, language))
            set("drawable", DrawableResources(context, paths, globals))
            set("bitmap", BitmapResources(context, paths, globals))
            set("layout", layouts)
            set("view", LayoutResources(paths) { name ->
                LuaLayout(context as Context, paths.projectRoot?.absolutePath).load(layouts[name], globals)
            })
            set("font", FontResources(paths))
            set("raw", RawResources(paths))
            if (activity != null) {
                set("dimen", ResourceOverlay(paths, globals, "res/dimen") {
                    when (activity.resources.configuration.orientation) {
                        Configuration.ORIENTATION_PORTRAIT -> "port"
                        Configuration.ORIENTATION_LANDSCAPE -> "land"
                        Configuration.ORIENTATION_UNDEFINED -> "undefined"
                        else -> null
                    }
                })
                set("color", ResourceOverlay(paths, globals, "res/color") {
                    val mode = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                    if (mode == Configuration.UI_MODE_NIGHT_YES) "night" else "day"
                })
            }
        }
    }

    companion object {
        /** Builds project resources in the host's Lua state. The caller publishes the returned table. */
        @JvmStatic
        fun forProject(context: LuaContext, projectRoot: String): LuaTable =
            res(context).createTable(context.luaState, ResourcePaths(context, File(projectRoot).absoluteFile))

        internal fun projectRoot(resources: LuaValue): File? = (resources as? ResourceTable)?.projectRoot

        val imageExtensions: List<String> get() = ResourceDrawables.imageExtensions

        /** Used by the legacy editor to discover project files without reusing the runtime loader. */
        @JvmStatic
        fun findDrawableFile(basePath: String): File? = ResourceDrawables.findFile(File(basePath))
    }

    private class DrawableResources(
        private val luaContext: LuaContext,
        private val paths: ResourcePaths,
        private val globals: Globals,
    ) : TwoArgFunction() {
        override fun type(): Int = TTABLE
        override fun typename(): String = "table"
        override fun get(key: LuaValue): LuaValue = get(key.tojstring())

        override fun get(key: String): LuaValue {
            val context = luaContext.context
            return when (val source = ResourceDrawables.resolve(context, key) { paths.drawable(key) }) {
                is ResourceDrawables.Source.Packaged -> source.drawable.toLuaValue()
                is ResourceDrawables.Source.Local -> loadLocal(context, source.file)
                null -> NIL
            }
        }

        private fun loadLocal(context: Context, file: File): LuaValue {
            if (ResourceDrawables.isScript(file)) {
                val value = ResourceDrawables.loadScript(globals, file)
                val prototype = value.touserdata() as? Drawable ?: return value
                val instance = ResourceDrawables.scriptInstance(context, file, prototype)
                return if (instance === prototype) value else instance.toLuaValue()
            }
            val drawable = ResourceDrawables.decodeDrawable(context, file) ?: return NIL
            return drawable.toLuaValue()
        }

        override fun call(name: LuaValue, tintOrCallback: LuaValue): LuaValue {
            if (name.isnil()) return NIL
            val value = get(name)
            if (value.isnil()) return NIL
            if (tintOrCallback.isfunction()) {
                tintOrCallback.call(value)
            } else if (tintOrCallback.isint()) {
                val color = tintOrCallback.toint()
                val drawable = value.touserdata() as? Drawable
                if (drawable != null) {
                    val wrapped = DrawableCompat.wrap(drawable.mutate())
                    DrawableCompat.setTint(wrapped, color)
                    return wrapped.toLuaValue()
                }
                value["setColorFilter"].jcall(
                    BlendModeColorFilterCompat.createBlendModeColorFilterCompat(color, BlendModeCompat.SRC_ATOP)
                )
            }
            return value
        }
    }

    private class BitmapResources(
        private val context: LuaContext,
        private val paths: ResourcePaths,
        private val globals: Globals,
    ) : ResourceLookupTable() {
        private val cache = HashMap<String, LuaValue>()

        override fun get(key: String): LuaValue {
            cache[key]?.let { return it }
            val file = paths.drawable(key) ?: return NIL
            val value = if (ResourceDrawables.isScript(file)) {
                ResourceDrawables.loadScript(globals, file)
            } else {
                ResourceDrawables.decodeBitmap(context.context, file).toLuaValue()
            }
            if (!value.isnil()) cache[key] = value
            return value
        }
    }

    private class LayoutResources(private val paths: ResourcePaths, private val load: (String) -> LuaValue) :
        ResourceLookupTable() {
        override fun checktable(): LuaTable = paths.list("res/layout")
        override fun get(key: String): LuaValue = load(key)
    }

    private class FontResources(private val paths: ResourcePaths) : ResourceLookupTable() {
        private val cache = HashMap<String, LuaValue>()

        override fun checktable(): LuaTable = paths.list("res/font")

        override fun get(key: String): LuaValue {
            cache[key]?.let { return it }
            val ttf = paths.file("res/font", "$key.ttf")
            val file = if (ttf.isFile) ttf else paths.file("res/font", "$key.otf")
            if (!file.isFile) return NIL
            return try {
                Typeface.createFromFile(file).toLuaValue().also { cache[key] = it }
            } catch (e: Exception) {
                throw LuaError("Failed to load font '${file.absolutePath}': ${e.message}")
            }
        }
    }

    private class RawResources(private val paths: ResourcePaths) : TwoArgFunction() {
        private val cache = HashMap<String, LuaValue>()

        override fun type(): Int = TTABLE
        override fun typename(): String = "table"
        override fun get(key: LuaValue): LuaValue = get(key.tojstring())
        override fun checktable(): LuaTable = paths.list("res/raw")

        override fun get(key: String): LuaValue {
            cache[key]?.let { return it }
            val file = paths.directory("res/raw").listFiles()
                ?.firstOrNull { it.isFile && it.nameWithoutExtension == key } ?: return NIL
            return file.toLuaValue().also { cache[key] = it }
        }

        override fun call(key: LuaValue, charset: LuaValue): LuaValue {
            val value = get(key)
            if (value.isnil()) return NIL
            val file = value.touserdata(File::class.java)
            val encoding = if (charset.isnil()) Charsets.UTF_8 else charset(charset.tojstring())
            return valueOf(file.readText(encoding))
        }
    }
}
