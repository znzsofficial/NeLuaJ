package org.luaj.android

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.View
import android.widget.ImageView
import com.androlua.LuaContext
import com.androlua.LuaLayout
import com.nekolaska.ktx.toLuaInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.Globals
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.OneArgFunction
import org.luaj.lib.jse.JsePlatform
import java.io.File
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import java.util.Locale

class ProjectResourcesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun projectFactoryUsesTheActivityStateWithoutReplacingInstalledResources() {
        val globals = JsePlatform.standardGlobals()
        val ide = temporary.newFolder("ide")
        val project = temporary.newFolder("project")
        ide.resource("raw/message.txt", "IDE message")
        project.resource("raw/message.txt", "Project message")
        project.resource("layout/card.lua", "return {text = previewLabel}")
        project.resource("layout/widget.lua", "return {previewWidget}")
        project.resource("drawable/icon.lua", "return previewLabel")
        project.resource("font/example.ttf", "")

        var hostPathReads = 0
        val activity = activity(globals) { path ->
            hostPathReads++
            ide.resolve(path).absolutePath
        }
        val widget = View(activity)
        globals.set("previewLabel", "From the host Lua state")
        globals.set("previewWidget", object : OneArgFunction() {
            override fun call(context: LuaValue): LuaValue {
                assertSame(activity, context.touserdata())
                return widget.toLuaInstance()
            }
        })

        assertSame(LuaValue.NIL, res(activity).call(LuaValue.valueOf("res"), globals))
        val installed = globals["res"]
        assertSame(installed, globals["package"]["loaded"]["res"])
        val message = LuaValue.valueOf("message")
        assertEquals("IDE message", installed["raw"].call(message).tojstring())
        val installedPathReads = hostPathReads

        val preview = globals.load(
            "local host, root = ...; return luajava.bindClass('org.luaj.android.res').forProject(host, root)"
        ).call(activity.toLuaInstance(), LuaValue.valueOf(project.absolutePath)).checktable()

        assertEquals("Project message", preview["raw"].call(message).tojstring())
        assertEquals(project.resolve("res/raw/message.txt"), preview["raw"][message].touserdata())
        assertEquals("From the host Lua state", preview["layout"]["card"]["text"].tojstring())
        assertSame(widget, preview["view"]["widget"].touserdata())
        assertEquals("From the host Lua state", preview["drawable"]["icon"].tojstring())
        assertEquals("From the host Lua state", preview["bitmap"]["icon"].tojstring())
        assertEquals("example.ttf", preview["font"].checktable()[1].tojstring())
        assertSame(installed, globals["res"])
        assertSame(installed, globals["package"]["loaded"]["res"])
        assertEquals(installedPathReads, hostPathReads)
    }

    @Test
    fun projectViewResolvesNamedSrcAndRelativeBackgroundFromItsOwnRoot() {
        val globals = JsePlatform.standardGlobals()
        val project = temporary.newFolder("images")
        val activity = activity(globals)
        val imageView = ImageFixture(activity)
        val icon = CopyableDrawable("icon")
        val backdrop = ColorDrawable(2)
        globals.set("projectIcon", icon.toLuaInstance())
        globals.set("projectBackdrop", backdrop.toLuaInstance())
        globals.set("imageView", object : OneArgFunction() {
            override fun call(arg: LuaValue): LuaValue = imageView.toLuaInstance()
        })
        project.resource("drawable/icon.lua", "return projectIcon")
        project.resource("drawable/backdrop.lua", "return projectBackdrop")
        project.resource("drawable/vector.svg", "<svg xmlns='http://www.w3.org/2000/svg'/>")
        project.resource("layout/image.lua", "return {imageView, src='@drawable/icon', background='res/drawable/backdrop.lua'}")

        val resources = res.forProject(activity, project.absolutePath)

        val direct = resources["drawable"]["icon"].touserdata() as CopyableDrawable
        assertEquals("icon", direct.label)
        val namedLookups = listOf("resources.test:drawable/icon", "resources.test:drawable/ic_icon")
        assertEquals(namedLookups, activity.identifierLookups)
        activity.identifierLookups.clear()
        assertSame(imageView, resources["view"]["image"].touserdata())
        val inflated = imageView.recordedImage as CopyableDrawable
        assertEquals("icon", inflated.label)
        assertNotSame(icon, inflated)
        assertNotSame(direct, inflated)
        assertSame(backdrop, imageView.recordedBackground)
        assertEquals(namedLookups, activity.identifierLookups)
        project.resource("drawable/vector.lua", "return projectIcon")
        assertEquals(project.resolve("res/drawable/vector.svg"), res.findDrawableFile(project.resolve("res/drawable/vector").path))
        assertEquals(project.resolve("res/drawable/vector.lua"), res.findDrawableFile(project.resolve("res/drawable/vector.lua").path))
    }

    @Test
    fun sharedDrawableUsesAnIndependentInstanceInTheNextPreview() {
        val globals = JsePlatform.standardGlobals()
        val activity = activity(globals)
        val source = CopyableDrawable()

        fun inflate(previous: IdentityHashMap<Drawable, Boolean>?): Pair<Drawable?, IdentityHashMap<Drawable, Boolean>> {
            val view = ImageFixture(activity)
            val references = IdentityHashMap<Drawable, Boolean>()
            val hooks = LuaTable().apply {
                set("drawableReferences", references.toLuaInstance())
                if (previous != null) set("previousDrawableReferences", previous.toLuaInstance())
            }
            val layout = LuaTable().apply {
                set(1, object : OneArgFunction() {
                    override fun call(arg: LuaValue) = view.toLuaInstance()
                })
                set("src", source.toLuaInstance())
            }
            LuaLayout(activity).loadDecorated(layout, LuaTable(), hooks)
            return view.recordedImage to references
        }

        val (first, references) = inflate(null)
        val (second, secondReferences) = inflate(references)

        assertSame(source, first)
        assertNotSame(source, second)
        assertSame(second, secondReferences.keys.single())
        assertSame(source, references.keys.single())
    }

    @Test
    fun projectDrawableLookupsCopySharedScriptResults() {
        val globals = JsePlatform.standardGlobals()
        val project = temporary.newFolder("drawables")
        val source = CopyableDrawable()
        globals.set("sharedIcon", source.toLuaInstance())
        project.resource("drawable/icon.lua", "return sharedIcon")

        val drawables = res.forProject(activity(globals), project.absolutePath)["drawable"]
        val name = LuaValue.valueOf("icon")
        val tint = LuaValue.valueOf(0xff112233.toInt())
        val seen = IdentityHashMap<Drawable, Boolean>()
        seen[source] = true
        var callbackDrawable: Drawable? = null
        val callback = object : OneArgFunction() {
            override fun call(arg: LuaValue): LuaValue {
                callbackDrawable = arg.touserdata() as Drawable
                return LuaValue.NIL
            }
        }

        repeat(2) {
            callbackDrawable = null
            val processed = drawables.call(name, callback)
            assertSame(processed.touserdata(), callbackDrawable)
            for (value in listOf(drawables["icon"], drawables.call(name), drawables.call(name, tint), processed)) {
                val instance = value.touserdata() as Drawable
                assertSame("Expected a fresh Drawable for each lookup", null, seen.put(instance, true))
            }
        }

        val singleton = object : ColorDrawable(0) {
            override fun getConstantState(): ConstantState? = null
        }
        globals.set("singleIcon", singleton.toLuaInstance())
        project.resource("drawable/single.lua", "return singleIcon")
        assertSame(singleton, drawables["single"].touserdata())
        assertThrows(LuaError::class.java) { drawables["single"] }
    }

    @Test
    fun projectLanguageAndPluralsUseRegionalThenLanguageThenDefaultFallbacks() {
        val globals = JsePlatform.standardGlobals()
        val project = temporary.newFolder("localized")
        val activity = activity(globals)
        project.resource("string/init.lua", "shared = 'base'; label = 'init'")
        project.resource("string/default.lua", "return 'fr'")
        project.resource("plurals/init.lua", "common = {other = '%d common'}; items = {other = '%d init items'}")
        for (tag in listOf("zh-rTW", "zh-rHK", "zh", "fr", "en")) {
            val languageOnly = if (tag == "zh") "; languageOnly = true" else ""
            project.resource("string/$tag.lua", "label = '$tag'$languageOnly")
            project.resource("plurals/$tag.lua", "items = {one = '%d item $tag', other = '%d items $tag'}")
        }
        project.resource("plurals/zh-rCN.lua", "items = {one = '%d item zh-rCN'}")

        val previousLocale = Locale.getDefault()
        try {
            val locales = listOf(
                Locale.TAIWAN to "zh-rTW",
                Locale("zh", "HK") to "zh-rHK",
                Locale.CHINA to "zh",
                Locale.GERMAN to "fr",
            )
            Locale.setDefault(Locale.TAIWAN)
            val preview = res.forProject(activity, project.absolutePath)
            val strings = preview["string"]
            val plurals = preview["plurals"]
            val rawLanguage = globals.load("local resources = ...; return rawget(resources, 'language')")
            for ((locale, tag) in locales) {
                Locale.setDefault(locale)
                assertEquals(tag, strings["label"].tojstring())
                assertEquals("base", strings["shared"].tojstring())
                assertEquals(tag != "zh", strings["languageOnly"].isnil())
                assertEquals("1 item $tag", plurals["items"].call(LuaValue.ONE).tojstring())
                assertEquals("3 common", plurals["common"].call(LuaValue.valueOf(3)).tojstring())
                assertEquals(tag, preview["language"].tojstring())
            }
            Locale.setDefault(Locale.CHINA)
            assertEquals("zh", rawLanguage.call(preview).tojstring())
            Locale.setDefault(Locale.TAIWAN)
            assertEquals("1 item zh-rTW", plurals["items"].call(LuaValue.ONE).tojstring())

            val englishOnly = temporary.newFolder("english-only")
            englishOnly.resource("string/en.lua", "label = 'en'")
            Locale.setDefault(Locale.GERMAN)
            val englishPreview = res.forProject(activity, englishOnly.absolutePath)
            assertEquals("en", englishPreview["language"].tojstring())
            assertEquals("en", englishPreview["string"]["label"].tojstring())
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun projectColorsAndDimensionsFollowTheActivityConfiguration() {
        val project = temporary.newFolder("configured")
        val activity = activity(JsePlatform.standardGlobals())
        // Table identities reveal a script reload even when the scalar values stay the same.
        project.resource("color/init.lua", "base = 1; accent = 2; initToken = {}")
        project.resource("color/day.lua", "accent = 3; dayOnly = {}")
        project.resource("color/night.lua", "accent = 4")
        project.resource("dimen/init.lua", "base = 10; width = 20; initToken = {}")
        project.resource("dimen/port.lua", "width = 30; portraitOnly = {}")
        project.resource("dimen/land.lua", "unpublished = {}; missing()")

        val configuration = activity.resourceConfiguration
        configuration.uiMode = Configuration.UI_MODE_NIGHT_NO
        configuration.orientation = Configuration.ORIENTATION_PORTRAIT
        val preview = res.forProject(activity, project.absolutePath)
        val colors = preview["color"]
        val dimensions = preview["dimen"]
        val dayInit = colors["initToken"].checktable()
        val dayOnly = colors["dayOnly"].checktable()
        val portraitInit = dimensions["initToken"].checktable()
        val portraitOnly = dimensions["portraitOnly"].checktable()
        assertEquals(1, colors["base"].toint())
        assertEquals(3, colors["accent"].toint())
        assertEquals(10, dimensions["base"].toint())
        assertEquals(30, dimensions["width"].toint())
        assertSame(portraitInit, dimensions.checktable()["initToken"])
        assertSame(portraitOnly, dimensions.checktable()["portraitOnly"])

        val landscape = Configuration().apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            uiMode = Configuration.UI_MODE_NIGHT_NO
        }
        activity.resourceConfiguration = landscape
        assertThrows(LuaError::class.java) { dimensions["width"] }
        project.resource("dimen/land.lua", "width = 40; landscapeOnly = {}")
        val landscapeInit = dimensions["initToken"].checktable()
        val landscapeOnly = dimensions["landscapeOnly"].checktable()
        assertEquals(10, dimensions["base"].toint())
        assertEquals(40, dimensions["width"].toint())
        assertSame(LuaValue.NIL, dimensions["unpublished"])
        assertSame(LuaValue.NIL, dimensions["portraitOnly"])
        assertSame(dayInit, colors["initToken"])
        assertSame(dayOnly, colors.checktable()["dayOnly"])

        landscape.uiMode = Configuration.UI_MODE_NIGHT_YES
        assertEquals(1, colors["base"].toint())
        assertEquals(4, colors["accent"].toint())
        assertSame(LuaValue.NIL, colors["dayOnly"])
        assertSame(landscapeInit, dimensions["initToken"])
        assertSame(landscapeOnly, dimensions.checktable()["landscapeOnly"])
    }

    private fun File.resource(path: String, content: String) {
        val file = resolve("res/$path")
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(content)
    }

    private class ImageFixture(context: Context) : ImageView(context) {
        var recordedImage: Drawable? = null
        var recordedBackground: Drawable? = null
        override fun setImageDrawable(drawable: Drawable?) { recordedImage = drawable }
        override fun setBackground(background: Drawable?) { recordedBackground = background }
    }

    private class CopyableDrawable(val label: String = "") : ColorDrawable(0) {
        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable() = CopyableDrawable(label)
            override fun newDrawable(res: Resources?) = newDrawable()
            override fun getChangingConfigurations() = 0
        }
        override fun mutate(): Drawable = this
    }

    private fun activity(
        globals: Globals,
        luaPath: (String) -> String = { error("Project lookup asked the host for '$it'") },
    ): ResourceActivity {
        val delegate = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LuaContext::class.java)) { _, method, args ->
            when (method.name) {
                "getLuaState" -> globals
                "getLuaPath" -> luaPath(args.orEmpty().joinToString("/"))
                "sendError" -> throw AssertionError(args[0].toString(), args[1] as Throwable)
                else -> error("Unexpected LuaContext.${method.name}")
            }
        } as LuaContext
        return ResourceActivity(delegate)
    }

    @Suppress("DEPRECATION")
    private class ResourceActivity(delegate: LuaContext) : Activity(), LuaContext by delegate {
        var resourceConfiguration = Configuration()
        val identifierLookups = mutableListOf<String>()
        private val fixtureResources = object : Resources(null, null, null) {
            override fun getConfiguration() = resourceConfiguration
            override fun getDisplayMetrics() = DisplayMetrics()
            override fun getIdentifier(name: String, defType: String?, defPackage: String?): Int {
                if (defType == "drawable") identifierLookups.add("$defPackage:$defType/$name")
                return 0
            }
        }

        override fun getResources(): Resources = fixtureResources
        override fun getContext(): Context = this
        override fun getPackageName(): String = "resources.test"
    }
}
