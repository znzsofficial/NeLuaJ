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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.Globals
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
        val icon = ColorDrawable(1)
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

        assertSame(imageView, resources["view"]["image"].touserdata())
        assertSame(icon, imageView.recordedImage)
        assertSame(backdrop, imageView.recordedBackground)
        assertEquals(project.resolve("res/drawable/vector.svg"), res.findDrawableFile(project.resolve("res/drawable/vector").path))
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
    fun projectLanguageAndPluralsUseRegionalThenLanguageThenDefaultFallbacks() {
        val project = temporary.newFolder("localized")
        val activity = activity(JsePlatform.standardGlobals())
        project.resource("string/init.lua", "shared = 'base'")
        project.resource("string/default.lua", "return 'fr'")
        project.resource("plurals/init.lua", "common = {other = '%d common'}")
        for (tag in listOf("zh-rTW", "zh-rHK", "zh", "fr", "en")) {
            project.resource("string/$tag.lua", "label = '$tag'")
            project.resource("plurals/$tag.lua", "items = {one = '%d item $tag', other = '%d items $tag'}")
        }

        val previousLocale = Locale.getDefault()
        try {
            val locales = listOf(
                Locale.TAIWAN to "zh-rTW",
                Locale("zh", "HK") to "zh-rHK",
                Locale.CHINA to "zh",
                Locale.GERMAN to "fr",
            )
            for ((locale, tag) in locales) {
                Locale.setDefault(locale)
                val preview = res.forProject(activity, project.absolutePath)
                assertEquals(tag, preview["language"].tojstring())
                assertEquals(tag, preview["string"]["label"].tojstring())
                assertEquals("base", preview["string"]["shared"].tojstring())
                assertEquals("1 item $tag", preview["plurals"]["items"].call(LuaValue.ONE).tojstring())
                assertEquals("3 common", preview["plurals"]["common"].call(LuaValue.valueOf(3)).tojstring())
            }
            val englishOnly = temporary.newFolder("english-only")
            englishOnly.resource("string/en.lua", "label = 'en'")
            val preview = res.forProject(activity, englishOnly.absolutePath)
            assertEquals("en", preview["language"].tojstring())
            assertEquals("en", preview["string"]["label"].tojstring())
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun projectColorsAndDimensionsFollowTheActivityConfiguration() {
        val project = temporary.newFolder("configured")
        val activity = activity(JsePlatform.standardGlobals())
        project.resource("color/init.lua", "base = 1; accent = 2")
        project.resource("color/day.lua", "accent = 3")
        project.resource("color/night.lua", "accent = 4")
        project.resource("dimen/init.lua", "base = 10; width = 20")
        project.resource("dimen/port.lua", "width = 30")
        project.resource("dimen/land.lua", "width = 40")

        activity.resourceConfiguration.uiMode = Configuration.UI_MODE_NIGHT_NO
        activity.resourceConfiguration.orientation = Configuration.ORIENTATION_PORTRAIT
        val day = res.forProject(activity, project.absolutePath)
        assertEquals(1, day["color"]["base"].toint())
        assertEquals(3, day["color"]["accent"].toint())
        assertEquals(10, day["dimen"]["base"].toint())
        assertEquals(30, day["dimen"]["width"].toint())

        activity.resourceConfiguration.uiMode = Configuration.UI_MODE_NIGHT_YES
        activity.resourceConfiguration.orientation = Configuration.ORIENTATION_LANDSCAPE
        val night = res.forProject(activity, project.absolutePath)
        assertEquals(4, night["color"]["accent"].toint())
        assertEquals(40, night["dimen"]["width"].toint())
    }

    private fun File.resource(path: String, content: String) {
        val file = resolve("res/$path")
        file.parentFile.mkdirs()
        file.writeText(content)
    }

    private class ImageFixture(context: Context) : ImageView(context) {
        var recordedImage: Drawable? = null
        var recordedBackground: Drawable? = null
        override fun setImageDrawable(drawable: Drawable?) { recordedImage = drawable }
        override fun setBackground(background: Drawable?) { recordedBackground = background }
    }

    private class CopyableDrawable : ColorDrawable(0) {
        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable() = CopyableDrawable()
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
        val resourceConfiguration = Configuration()
        private val fixtureResources = object : Resources(null, null, null) {
            override fun getConfiguration() = resourceConfiguration
            override fun getDisplayMetrics() = DisplayMetrics()
            override fun getIdentifier(name: String, defType: String?, defPackage: String?): Int = 0
        }

        override fun getResources(): Resources = fixtureResources
        override fun getContext(): Context = this
        override fun getPackageName(): String = "resources.test"
    }
}
