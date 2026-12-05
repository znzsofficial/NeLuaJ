package org.luaj.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.BlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat
import androidx.core.graphics.drawable.DrawableCompat
import coil3.asDrawable
import coil3.executeBlocking
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import com.androlua.LuaContext
import com.androlua.LuaLayout
import com.nekolaska.ktx.ifNotNil
import com.nekolaska.ktx.toLuaValue
import org.luaj.Globals
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.OneArgFunction
import org.luaj.lib.TwoArgFunction
import org.luaj.lib.jse.CoerceJavaToLua
import java.io.File
import java.util.Locale

inline fun File.ifExists(block: File.() -> Unit) {
    if (exists()) block()
}

class res(private val context: LuaContext) : TwoArgFunction() {

    private var cachedLanguage: String? = null

    private fun getLanguagePath(globals: Globals, paths: ResourcePaths): String {
        cachedLanguage?.let { return it }

        val currentLocale = Locale.getDefault()
        val lang = currentLocale.language
        val country = currentLocale.country

        // 1. 尝试的具体标签 (zh-rCN)
        if (country.isNotEmpty()) {
            val specificTag = "$lang-r$country"
            if (File(paths.resolve("res/string", "$specificTag.lua")).exists()) {
                return specificTag.also { cachedLanguage = it }
            }
        }

        // 2. 尝试纯语言标签 (zh)
        if (File(paths.resolve("res/string", "$lang.lua")).exists()) {
            return lang.also { cachedLanguage = it }
        }

        // 3. 读取 default.lua
        val defaultPath = paths.resolve("res/string", "default.lua")
        if (File(defaultPath).exists()) {
            val defValue = globals.loadfile(defaultPath).call()
            if (defValue.isstring()) {
                return defValue.tojstring().also { cachedLanguage = it }
            }
        }

        return "en".also { cachedLanguage = it } // 终极兜底
    }

    override fun call(modName: LuaValue, env: LuaValue): LuaValue {
        val resTable = createTable(env.checkglobals(), ResourcePaths(context))
        env["res"] = resTable
        if (!env["package"].isnil()) env["package"]["loaded"]["res"] = resTable
        return NIL
    }

    private fun createTable(globals: Globals, paths: ResourcePaths): LuaTable {
        val language = getLanguagePath(globals, paths)

        val resTable = (paths.projectRoot?.let(::ProjectResources) ?: LuaTable()).also {
            it["string"] = string(paths, globals, language)
            it["drawable"] = drawable(context, paths, globals)
            it["bitmap"] = bitmap(context, paths, globals)
            it["layout"] = layout(paths, globals)
            it["view"] = view(context, paths, globals)
            it["font"] = font(paths)
            it["raw"] = raw(paths)
            it["language"] = valueOf(language)
            it["plurals"] = plurals(paths, globals, language)
        }
        if (context is Activity) {
            val configuration = context.resources.configuration
            resTable["dimen"] = dimen(paths, globals, configuration)
            resTable["color"] = color(paths, globals, configuration)
        }
        return resTable
    }

    private class ResourcePaths(
        private val context: LuaContext,
        val projectRoot: File? = null,
    ) {
        fun resolve(directory: String): String =
            if (projectRoot == null) context.getLuaPath(directory)
            else File(projectRoot, directory).absolutePath

        fun resolve(directory: String, name: String): String =
            if (projectRoot == null) context.getLuaPath(directory, name)
            else File(File(projectRoot, directory), name).absolutePath
    }

    private class ProjectResources(val root: File) : LuaTable()

    private class dimen(
        private val paths: ResourcePaths,
        private val globals: Globals,
        private val configuration: Configuration,
    ) : LuaValue() {
        private var dimenTable: LuaTable = LuaTable()
        private var loaded = false
        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        @SuppressLint("SwitchIntDef")
        override fun checktable(): LuaTable {
            var path = paths.resolve("res/dimen", "init.lua")
            if (File(path).exists()) globals.loadfile(path, dimenTable).call()
            when (configuration.orientation) {
                Configuration.ORIENTATION_PORTRAIT -> {
                    path = paths.resolve("res/dimen", "port.lua")
                    if (File(path).exists()) globals.loadfile(path, dimenTable).call()
                }

                Configuration.ORIENTATION_LANDSCAPE -> {
                    path = paths.resolve("res/dimen", "land.lua")
                    if (File(path).exists()) globals.loadfile(path, dimenTable).call()
                }

                Configuration.ORIENTATION_UNDEFINED -> {
                    path = paths.resolve("res/dimen", "undefined.lua")
                    if (File(path).exists()) globals.loadfile(path, dimenTable).call()
                }
            }
            loaded = true
            return dimenTable
        }

        override fun get(key: String): LuaValue {
            if (loaded) return dimenTable[key]
            return checktable()[key]
        }
    }

    private class color(
        private val paths: ResourcePaths,
        private val globals: Globals,
        private val configuration: Configuration
    ) : LuaValue() {
        private var colorTable = LuaTable()
        private var loaded = false
        private val isDarkMode: Boolean
            get() = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun checktable(): LuaTable {
            var path = paths.resolve("res/color", "init.lua")
            if (File(path).exists()) globals.loadfile(path, colorTable).call()
            path = if (isDarkMode) {
                paths.resolve("res/color", "night.lua")
            } else {
                paths.resolve("res/color", "day.lua")
            }
            if (File(path).exists()) globals.loadfile(path, colorTable).call()
            loaded = true
            return colorTable
        }

        override fun get(key: String): LuaValue {
            if (loaded) return colorTable[key]
            return checktable()[key]
        }
    }

    private class string(
        private val paths: ResourcePaths,
        private val globals: Globals,
        val language: String
    ) : LuaValue() {
        private var stringTable = LuaTable()
        private var loaded = false

        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun checktable(): LuaTable {
            if (loaded) return stringTable

            // 1. 加载通用的 init.lua
            val initPath = paths.resolve("res/string", "init.lua")
            File(initPath).ifExists {
                globals.loadfile(this.path, stringTable).call()
            }

            // 2. 使用计算好的 language 标签加载对应的语言文件
            val langPath = paths.resolve("res/string", "$language.lua")
            File(langPath).ifExists {
                globals.loadfile(this.path, stringTable).call()
            }

            loaded = true
            return stringTable
        }

        override fun get(key: String): LuaValue {
            if (loaded) return stringTable[key]
            return checktable()[key]
        }
    }

    private class plurals(
        private val paths: ResourcePaths,
        private val globals: Globals,
        private val language: String
    ) : LuaValue() { // 修改为继承 LuaValue 以支持属性访问
        private var pluralsTable = LuaTable()
        private var loaded = false

        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun get(key: LuaValue): LuaValue {
            val keyStr = key.tojstring()
            if (!loaded) checktable()
            
            val item = pluralsTable[keyStr]
            if (item.istable()) {
                return object : OneArgFunction() {
                    override fun call(quantity: LuaValue): LuaValue {
                        val pluralTable = item.checktable()
                        val q = quantity.toint()
                        val rawTemplate = selectPlural(pluralTable, q)
                        
                        // 处理 %d 替换逻辑
                        if (rawTemplate.isstring()) {
                            val templateStr = rawTemplate.tojstring()
                            if (templateStr.contains("%d")) {
                                return valueOf(templateStr.replace("%d", q.toString()))
                            }
                            return rawTemplate
                        }
                        return rawTemplate
                    }
                }
            }
            return NIL
        }

        private fun selectPlural(pluralTable: LuaTable, quantity: Int): LuaValue {
            return if (language.startsWith("ru")) {
                selectRussianPlural(pluralTable, quantity)
            } else {
                when (quantity) {
                    0 -> pluralTable["zero"].ifNil { pluralTable["other"] }
                    1 -> pluralTable["one"].ifNil { pluralTable["other"] }
                    2 -> pluralTable["two"].ifNil { pluralTable["other"] }
                    else -> pluralTable["other"]
                }
            }
        }

        private fun selectRussianPlural(pluralTable: LuaTable, quantity: Int): LuaValue {
            val n = kotlin.math.abs(quantity)
            val mod10 = n % 10
            val mod100 = n % 100
            return when {
                mod10 == 1 && mod100 != 11 -> pluralTable["one"].ifNil { pluralTable["other"] }
                mod10 in 2..4 && mod100 !in 12..14 -> pluralTable["few"].ifNil { pluralTable["other"] }
                mod10 == 0 || mod10 in 5..9 || mod100 in 11..14 -> pluralTable["many"].ifNil { pluralTable["other"] }
                else -> pluralTable["other"]
            }
        }

        private fun LuaValue.ifNil(block: () -> LuaValue): LuaValue {
            return if (this.isnil()) block() else this
        }

        override fun checktable(): LuaTable {
            if (loaded) return pluralsTable

            // 1. 加载通用的 init.lua
            val path = paths.resolve("res/plurals", "init.lua")
            File(path).ifExists {
                globals.loadfile(path, pluralsTable).call()
            }

            // 2. 使用计算好的 language 标签加载对应的语言文件
            val langPath = paths.resolve("res/plurals", "$language.lua")
            File(langPath).ifExists {
                globals.loadfile(this.path, pluralsTable).call()
            }

            loaded = true
            return pluralsTable
        }
    }

    companion object {
        /** Builds project resources in the host's Lua state. The caller publishes the returned table. */
        @JvmStatic
        fun forProject(context: LuaContext, projectRoot: String): LuaTable {
            val paths = ResourcePaths(context, File(projectRoot).absoluteFile)
            return res(context).createTable(context.luaState, paths)
        }

        internal fun projectRoot(resources: LuaValue): File? = (resources as? ProjectResources)?.root

        val imageExtensions = listOf(
            "png",
            "jpg",
            "gif",
            "webp",
            "jpeg",
            "svg",
            "bmp",
            "heif",
            "heic",
            "avif"
        )

        /** File lookup shared with loadlayout; callers choose how to load the image. */
        @JvmStatic
        fun findDrawableFile(basePath: String): File? {
            val exact = File(basePath)
            val extension = exact.extension.lowercase(Locale.ROOT)
            if ((extension in imageExtensions || extension == "lua") && exact.isFile) return exact
            for (extension in imageExtensions) {
                val file = File("$basePath.$extension")
                if (file.isFile) return file
            }
            return File("$basePath.lua").takeIf { it.isFile }
        }

        internal fun loadAndroidDrawable(
            ctx: Context,
            name: String,
            framework: Boolean = false,
        ): Drawable? {
            if (framework) {
                val id = ctx.resources.getIdentifier(name, "drawable", "android")
                return if (id != 0) ContextCompat.getDrawable(ctx, id)?.mutate() else null
            }
            // 优先同名 res/drawable/*.xml；其次 ic_ 前缀（矢量工具栏图标）
            val candidates = arrayOf(name, "ic_$name")
            for (n in candidates) {
                val id = ctx.resources.getIdentifier(n, "drawable", ctx.packageName)
                if (id != 0) {
                    return ContextCompat.getDrawable(ctx, id)?.mutate()
                }
            }
            return null
        }

        private fun loadImageValue(
            activity: LuaContext,
            paths: ResourcePaths,
            globals: Globals,
            arg: String,
            isBitmap: Boolean
        ): LuaValue {
            // 优先 Android vector/XML（可 tint）；再 assets 位图
            if (!isBitmap) {
                loadAndroidDrawable(activity.context, arg)?.let { return it.toLuaValue() }
            }
            val file = findDrawableFile(paths.resolve("res/drawable", arg)) ?: return NIL
            if (file.extension == "lua") return globals.loadfile(file.absolutePath, globals).call()
            val context = activity.context
            val image = context.imageLoader.executeBlocking(
                ImageRequest.Builder(context).data(file).build()
            ).image
            return if (isBitmap) {
                image?.toBitmap().toLuaValue()
            } else {
                image?.asDrawable(context.resources).toLuaValue()
            }
        }
    }

    private class drawable(
        private val activity: LuaContext,
        private val paths: ResourcePaths,
        private val globals: Globals,
    ) : TwoArgFunction() {
        private val cache = LuaTable()
        override fun type() = TTABLE
        override fun typename() = "table"
        override fun get(key: LuaValue) = get(key.tojstring())
        override fun get(arg: String): LuaValue {
            val cached = cache.get(arg)
            if (!cached.isnil()) return cached
            val result = loadImageValue(activity, paths, globals, arg, isBitmap = false)
            cache.set(arg, result)
            return result
        }

        override fun call(arg1: LuaValue, arg2: LuaValue): LuaValue {
            if (arg1.isnil()) return NIL
            // 带着色时不走共享 cache，避免污染未着色实例
            val base = if (arg2.isnil()) {
                get(arg1)
            } else {
                loadImageValue(activity, paths, globals, arg1.tojstring(), isBitmap = false)
            }
            if (base.isnil()) return NIL
            arg2.ifNotNil()?.let {
                if (it.isfunction()) {
                    it.call(base)
                } else if (it.isint()) {
                    val raw = base.touserdata()
                    if (raw is Drawable) {
                        val d = DrawableCompat.wrap(raw.mutate())
                        DrawableCompat.setTint(d, it.toint())
                        return d.toLuaValue()
                    }
                    base["setColorFilter"].jcall(
                        BlendModeColorFilterCompat.createBlendModeColorFilterCompat(
                            it.toint(),
                            BlendModeCompat.SRC_ATOP
                        )
                    )
                }
            }
            return base
        }

    }

    private class bitmap(
        private val activity: LuaContext,
        private val paths: ResourcePaths,
        private val globals: Globals,
    ) : LuaValue() {
        private val cache = LuaTable()
        override fun type() = TTABLE
        override fun typename() = "table"
        override fun get(key: LuaValue) = get(key.tojstring())
        override fun get(arg: String): LuaValue {
            val cached = cache.get(arg)
            if (!cached.isnil()) return cached
            val result = loadImageValue(activity, paths, globals, arg, isBitmap = true)
            cache.set(arg, result)
            return result
        }
    }

    private class layout(private val paths: ResourcePaths, private val globals: Globals) :
        LuaValue() {
        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun checktable(): LuaTable {
            val t = LuaTable()
            File(paths.resolve("res/layout")).list()?.forEachIndexed { index, fileName ->
                t[index + 1] = fileName
            }
            return t
        }

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun get(arg: String): LuaValue {
            val p = paths.resolve("res/layout", "$arg.lua")
            return globals.loadfile(p, globals).call()
        }
    }

    private class view(
        private val activity: LuaContext,
        private val paths: ResourcePaths,
        private val globals: Globals,
    ) : LuaValue() {
        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun checktable(): LuaTable {
            val t = LuaTable()
            File(paths.resolve("res/layout")).list()?.forEachIndexed { index, fileName ->
                t[index + 1] = fileName
            }
            return t
        }

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun get(arg: String): LuaValue {
            val p = paths.resolve("res/layout", "$arg.lua")
            return LuaLayout(activity as Context, paths.projectRoot?.absolutePath)
                .load(globals.loadfile(p, globals).call(), globals)
        }
    }

    private class font(private val paths: ResourcePaths) : LuaValue() {
        private val cache = LuaTable()

        override fun type() = TTABLE
        override fun typename() = "table"

        override fun checktable(): LuaTable {
            val t = LuaTable()
            File(paths.resolve("res/font")).list()?.forEachIndexed { index, fileName ->
                t[index + 1] = fileName
            }
            return t
        }

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun get(arg: String): LuaValue {
            // 1. 优先从缓存中获取
            val cached = cache.get(arg)
            if (!cached.isnil()) {
                return cached
            }

            // 2. 缓存未命中，执行加载逻辑
            val result: LuaValue = try {
                val p = paths.resolve("res/font", arg)
                var typeface: Typeface? = null

                // 尝试 .ttf
                val ttfFile = File("$p.ttf")
                if (ttfFile.exists()) {
                    typeface = Typeface.createFromFile(ttfFile)
                }

                // 如果 ttf 不存在，尝试 .otf
                if (typeface == null) {
                    val otfFile = File("$p.otf")
                    if (otfFile.exists()) {
                        typeface = Typeface.createFromFile(otfFile)
                    }
                }

                if (typeface != null) {
                    CoerceJavaToLua.coerce(typeface)
                } else {
                    NIL
                }
            } catch (e: Exception) {
                throw LuaError("Failed to load font '$arg': ${e.message}")
            }

            // 3. 将结果（无论是成功加载的Typeface还是NIL）存入缓存
            cache.set(arg, result)
            return result
        }
    }

    private class raw(private val paths: ResourcePaths) : TwoArgFunction() {
        private val cache = LuaTable()
        override fun type(): Int = TTABLE
        override fun typename(): String = "table"

        override fun get(key: LuaValue): LuaValue {
            return get(key.tojstring())
        }

        override fun get(arg: String): LuaValue {
            // 1. 优先从缓存中获取
            val cached = cache.get(arg)
            if (!cached.isnil()) {
                return cached
            }

            // 2. 缓存未命中，执行查找逻辑
            val rawDir = File(paths.resolve("res/raw"))

            // listFiles() 可能会返回 null
            val files = rawDir.listFiles()
            if (files != null) {
                for (file in files) {
                    // 检查文件名（不含扩展名）是否匹配
                    if (file.isFile && file.nameWithoutExtension == arg) {
                        val result = CoerceJavaToLua.coerce(file)
                        // 存入缓存并返回
                        cache.set(arg, result)
                        return result
                    }
                }
            }

            // 3. 如果找不到，缓存NIL防止下次重复查找
            cache.set(arg, NIL)
            return NIL
        }

        override fun checktable(): LuaTable {
            val t = LuaTable()
            File(paths.resolve("res/raw")).list()?.forEachIndexed { index, fileName ->
                t[index + 1] = fileName
            }
            return t
        }

        override fun call(key: LuaValue, charset: LuaValue): LuaValue {
            val encoding = if (charset.isnil()) "UTF-8"
            else charset.tojstring()
            val luaFile = get(key) // 使用我们增强的 get 方法
            if (luaFile.isnil()) {
                return NIL
            }
            val file = luaFile.touserdata(File::class.java)
            return valueOf(file.readText(charset(encoding)))
        }

    }
}
