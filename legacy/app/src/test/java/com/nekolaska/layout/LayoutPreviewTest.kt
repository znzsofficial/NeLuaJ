package com.nekolaska.layout

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.AbsoluteLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.RecyclerView
import com.androlua.LuaContext
import com.androlua.LuaLayout
import com.androlua.adapter.LuaRecyclerAdapter
import com.nekolaska.ktx.toLuaInstance
import com.nekolaska.ktx.toLuaValue
import org.junit.Assert.*
import org.junit.Test
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.Varargs
import org.luaj.lib.OneArgFunction
import org.luaj.lib.ThreeArgFunction
import org.luaj.lib.TwoArgFunction
import org.luaj.lib.VarArgFunction
import org.luaj.lib.jse.JsePlatform
import java.lang.reflect.Proxy

/**
 * Executes the real production loader, parser, params applier and hook traversal.
 * Android's local-test stubs cannot initialize Coil or prove visuals: allocate the
 * loader shell without its Android/Coil constructor and install its real components.
 * Views record platform writes; no production inflation/attribute method is mocked.
 */
class LayoutPreviewTest {
    class RecordingGroup(context: Context) : ViewGroup(context) {
        val added = mutableListOf<View>()
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {}
        override fun addView(child: View) { added += child }
        override fun setLayoutParams(params: LayoutParams) {}
    }

    class RecordingView(context: Context) : View(context) {
        var recordedAlpha = 1f
        var recordedEnabled = true
        var recordedPadding = listOf(0, 0, 0, 0)
        var recordedParams: ViewGroup.LayoutParams? = null
        var recordedDirection = View.LAYOUT_DIRECTION_LTR
        var recordedDescription: CharSequence? = null
        var recordedTooltip: CharSequence? = null
        override fun setAlpha(alpha: Float) { recordedAlpha = alpha }
        override fun setEnabled(enabled: Boolean) { recordedEnabled = enabled }
        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
            recordedPadding = listOf(left, top, right, bottom)
        }
        override fun setLayoutParams(params: ViewGroup.LayoutParams) { recordedParams = params }
        override fun setLayoutDirection(layoutDirection: Int) { recordedDirection = layoutDirection }
        override fun setContentDescription(contentDescription: CharSequence?) { recordedDescription = contentDescription }
        override fun setTooltipText(tooltipText: CharSequence?) { recordedTooltip = tooltipText }
    }

    class RecordingEditText(context: Context) : EditText(context) {
        var recordedCompoundDrawablePadding = -1
        var recordedEllipsize: TextUtils.TruncateAt? = null
        override fun setCompoundDrawablePadding(padding: Int) {
            recordedCompoundDrawablePadding = padding
        }
        override fun setEllipsize(where: TextUtils.TruncateAt?) { recordedEllipsize = where }
    }

    class RecordingLinearLayout(context: Context) : LinearLayout(context) {
        val added = mutableListOf<View>()
        override fun addView(child: View) { added += child }
        override fun setLayoutParams(params: ViewGroup.LayoutParams) {}
    }

    class RecordingRelativeParams : RelativeLayout.LayoutParams(-2, -2) {
        val recordedRules = mutableSetOf<Int>()
        override fun addRule(verb: Int) { recordedRules += verb }
        override fun removeRule(verb: Int) { recordedRules -= verb }
    }

    class RecordingImageView(context: Context) : ImageView(context) {
        var recordedScaleType: ScaleType? = null
        override fun setScaleType(scaleType: ScaleType?) { recordedScaleType = scaleType }
    }

    class RecordingWebView(context: Context) : WebView(context) {
        var recordedUrl: String? = null
        override fun loadUrl(url: String) { recordedUrl = url }
    }

    class TextField(context: Context, private val editor: EditText) : View(context) {
        fun getEditText(): EditText = editor
    }

    private val unsafeClass = Class.forName("sun.misc.Unsafe")
    private val unsafe = unsafeClass.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null)
    }

    private fun setField(target: Any, name: String, value: Any) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun fixture(
        context: Context = ContextWrapper(null), width: () -> Int = { 100 },
    ): Triple<LuaLayout, Context, MutableList<String>> {
        val errors = mutableListOf<String>()
        val globals = JsePlatform.standardGlobals()
        val luaContext = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LuaContext::class.java)) { _, method, args ->
            when (method.name) {
                "sendError", "sendMsg" -> { errors += args?.firstOrNull().toString(); null }
                "getLuaState" -> globals
                "getWidth" -> width()
                "getHeight" -> 100
                "toString" -> "LayoutPreviewTest context"
                else -> null
            }
        } as LuaContext
        val metrics = DisplayMetrics().apply { density = 2f; scaledDensity = 2f }
        val ids = hashMapOf<String, Int>()
        val values = LayoutValueParser(context, luaContext, metrics)
        val loader = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, LuaLayout::class.java) as LuaLayout
        setField(loader, "initialContext", context)
        setField(loader, "luaContext", luaContext)
        setField(loader, "dm", metrics)
        setField(loader, "ids", ids)
        setField(loader, "view", hashMapOf<String, LuaValue>())
        setField(loader, "values", values)
        setField(loader, "viewFactory", LayoutViewFactory(context, luaContext, context.toLuaInstance()))
        setField(loader, "paramsApplier", LayoutParamsApplier(luaContext, values, ids))
        return Triple(loader, context, errors)
    }

    private fun paramsFactory() = object : TwoArgFunction() {
        override fun call(width: LuaValue, height: LuaValue): LuaValue =
            ViewGroup.LayoutParams(width.toint(), height.toint()).toLuaInstance()
    }

    private fun layoutFor(host: View) = LuaTable().apply {
        set(1, object : OneArgFunction() {
            override fun call(arg: LuaValue) = host.toLuaInstance()
        })
    }

    @Test fun viewDirectionAndMarginsUseTheirOwnTargetsAndParseOnce() {
        var widthReads = 0
        val (loader, context, errors) = fixture {
            widthReads++
            100
        }
        val parent = RecordingLinearLayout(context)
        val child = RecordingView(context)
        val layout = layoutFor(parent).apply {
            set(2, layoutFor(child).apply {
                set("layoutDirection", "rtl")
                set("layout_weight", 1.5)
                set("layout_marginBottom", "8%w")
            })
        }

        loader.load(layout, LuaTable(), paramsFactory())

        val childParams = child.recordedParams as LinearLayout.LayoutParams
        assertEquals(listOf(child), parent.added)
        assertEquals(View.LAYOUT_DIRECTION_RTL, child.recordedDirection)
        assertEquals(1.5f, childParams.weight)
        assertEquals(8, childParams.bottomMargin)
        assertEquals(1, widthReads)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun resolvesBuiltInAbsolutePositionsAndCoordinatorAnchorGravity() {
        val (loader, context, errors) = fixture()
        val absolute = RecordingView(context)
        val positioned = layoutFor(absolute).apply {
            set("layout_x", 28)
            set("layout_y", 40)
        }
        loader.load(positioned, LuaTable(), AbsoluteLayout.LayoutParams::class.java.toLuaValue())
        val position = absolute.recordedParams as AbsoluteLayout.LayoutParams
        assertEquals(28, position.x)
        assertEquals(40, position.y)

        val coordinator = RecordingView(context)
        val anchored = layoutFor(coordinator).apply { set("layout_anchorGravity", "bottom|end") }
        loader.load(anchored, LuaTable(), CoordinatorLayout.LayoutParams::class.java.toLuaValue())
        val anchor = coordinator.recordedParams as CoordinatorLayout.LayoutParams
        assertEquals(Gravity.BOTTOM or Gravity.END, anchor.anchorGravity)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun enumUserdataAndWebViewUrlUseTheNativeSetters() {
        val (loader, context, errors) = fixture()
        val image = RecordingImageView(context)
        val editor = RecordingEditText(context)
        val web = RecordingWebView(context)

        loader.load(layoutFor(image).apply { set("scaleType", ImageView.ScaleType.CENTER_CROP.toLuaValue()) }, LuaTable(), paramsFactory())
        loader.load(layoutFor(editor).apply { set("ellipsize", TextUtils.TruncateAt.END.toLuaValue()) }, LuaTable(), paramsFactory())
        loader.load(layoutFor(web).apply { set("url", "about:blank") }, LuaTable(), paramsFactory())

        assertSame(ImageView.ScaleType.CENTER_CROP, image.recordedScaleType)
        assertSame(TextUtils.TruncateAt.END, editor.recordedEllipsize)
        assertEquals("about:blank", web.recordedUrl)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun accessibilityTextBypassesLayoutValueParsing() {
        val (loader, context, errors) = fixture()
        val host = RecordingView(context)
        loader.load(layoutFor(host).apply {
            set("contentDescription", "debug | release")
            set("tooltipText", "Progress 100%")
        }, LuaTable(), paramsFactory())
        assertEquals("debug | release", host.recordedDescription)
        assertEquals("Progress 100%", host.recordedTooltip)

        val label: CharSequence = StringBuilder("Styled label")
        loader.load(layoutFor(host).apply {
            set("ContentDescription", label.toLuaInstance())
            set("TooltipText", "?attr/colorPrimary")
        }, LuaTable(), paramsFactory())
        assertSame(label, host.recordedDescription)
        assertEquals("?attr/colorPrimary", host.recordedTooltip)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun drawerChildGravityUsesNativeLayoutParams() {
        val (loader, context, errors) = fixture()
        val drawer = DrawerLayout.LayoutParams(280, -1)
        val factory = object : TwoArgFunction() {
            override fun call(width: LuaValue, height: LuaValue) = drawer.toLuaInstance()
        }
        loader.load(layoutFor(RecordingView(context)).apply { set("layout_gravity", "start") }, LuaTable(), factory)
        assertEquals(Gravity.START, drawer.gravity)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun strictDecorationRejectsAnInvalidPropertyOnlyWithinThatPreview() {
        val (loader, context, errors) = fixture()
        val layout = layoutFor(RecordingView(context)).apply { set("alpha", "invalid-alpha") }
        val hooks = LuaTable().apply { set("strict", LuaValue.TRUE) }

        val error = runCatching { loader.loadDecorated(layout, LuaTable(), hooks, paramsFactory()) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("alpha"))
        assertTrue(errors.isEmpty())

        loader.load(layout, LuaTable(), paramsFactory())
        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("alpha"))
    }

    @Test fun tolerantDecorationReportsEveryInvalidDimensionWithoutApplyingAnInvalidGroup() {
        val (loader, context, errors) = fixture()

        fun invalidBox(host: RecordingView, alpha: String) = layoutFor(host).apply {
            set("alpha", alpha)
            set("layout_marginEnd", "invalid-margin")
            set("paddingLeft", "invalid-padding")
            set("paddingRight", "invalid-right-padding")
            set("paddingTop", 9)
        }

        fun collect(alpha: String): Map<String, String> {
            val host = RecordingView(context)
            val child = invalidBox(host, alpha)
            val parent = layoutFor(RecordingGroup(context)).apply { set(2, child) }
            val diagnostics = mutableMapOf<String, String>()
            val hooks = LuaTable().apply {
                set("onDiagnostic", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        assertSame(child, args.arg1())
                        assertEquals("error", args.arg(4).tojstring())
                        val key = args.arg(2).tojstring()
                        assertNull(diagnostics.put(key, args.arg(3).tojstring()))
                        return LuaValue.NIL
                    }
                })
            }
            loader.loadDecorated(parent, LuaTable(), hooks, paramsFactory())
            assertEquals(0, host.recordedPadding[1])
            return diagnostics
        }

        val baseline = collect("invalid-alpha")
        assertEquals(setOf("alpha", "layout_marginEnd", "paddingLeft", "paddingRight"), baseline.keys)
        assertEquals(baseline - "alpha", collect("0.25"))
        assertTrue(errors.toString(), errors.isEmpty())

        val host = RecordingView(context)
        loader.load(invalidBox(host, "0.25"), LuaTable(), paramsFactory())
        assertEquals(0, host.recordedPadding[1])
        assertTrue(errors.any { it.contains("padding") })
    }

    @Test fun falseRelativeRuleClearsPresetRuleInProductionInflation() {
        val (loader, context, errors) = fixture()
        val params = RecordingRelativeParams().apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
            addRule(RelativeLayout.CENTER_IN_PARENT)
        }
        val factory = object : TwoArgFunction() {
            override fun call(width: LuaValue, height: LuaValue) = params.toLuaInstance()
        }
        val layout = layoutFor(RecordingView(context)).apply {
            set("layout_alignParentTop", LuaValue.FALSE)
            set("layout_centerInParent", "false")
            set("layout_centerVertical", LuaValue.TRUE)
        }

        loader.load(layout, LuaTable(), factory)

        assertEquals(setOf(RelativeLayout.CENTER_VERTICAL), params.recordedRules)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun resolvingAFrameworkStyleAttributeUsesTheAndroidPackage() {
        val frameworkAttr = 0x01010000
        val appAttr = 0x7f010000
        val resources = object : Resources(null, null, null) {
            override fun getIdentifier(name: String, defType: String?, defPackage: String?): Int {
                assertEquals("textViewStyle", name)
                assertEquals("attr", defType)
                return if (defPackage == "android") frameworkAttr else appAttr
            }
        }
        val context = object : ContextWrapper(null) {
            override fun getResources() = resources
            override fun getPackageName() = "fixture.package"
        }
        val (loader, _, errors) = fixture(context)
        val host = RecordingView(context)
        val styleIds = mutableListOf<Int>()
        val layout = LuaTable().apply {
            set(1, object : ThreeArgFunction() {
                override fun call(ctx: LuaValue, attrs: LuaValue, style: LuaValue): LuaValue {
                    assertTrue(attrs.isnil())
                    styleIds += style.toint()
                    return host.toLuaInstance()
                }
            })
        }
        for (ref in listOf("?android:attr/textViewStyle", "?attr/textViewStyle")) {
            layout.set("style", ref)
            loader.load(layout, LuaTable(), paramsFactory())
        }
        assertEquals(listOf(frameworkAttr, appAttr), styleIds)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun reflectedPropertyFallbackWritesToInnerEditorAndParsesDimensionOnce() {
        var widthReads = 0
        val (loader, context, errors) = fixture {
            widthReads++
            100
        }
        val editor = RecordingEditText(context)
        val host = TextField(context, editor).toLuaInstance()
        val layout = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue): LuaValue = host
            })
            // Percentage dimensions parse as Float; this int-only setter needs the JavaInstance bridge.
            set("compoundDrawablePadding", "8%w")
        }

        loader.load(layout, LuaTable(), paramsFactory())

        assertTrue(errors.toString(), errors.isEmpty())
        assertEquals(8, editor.recordedCompoundDrawablePadding)
        assertEquals(1, widthReads)
        assertTrue(host["compoundDrawablePadding"].isnil())
    }

    @Test fun recyclerAdapterInflatesRootMarginsWithRecyclerParams() {
        val (loader, context, errors) = fixture()
        val host = RecordingView(context)
        val layout = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue) = host.toLuaInstance()
            })
            set("layout_width", -1)
            set("layout_height", -2)
            // Pixel values isolate parent-param/margin behavior: Android's local
            // TypedValue.applyDimension stub cannot verify dp conversion.
            set("layout_marginBottom", 12)
            set("layout_marginLeft", 20)
        }
        // Only bypass the Android/Coil constructor; execute the real adapter's
        // onCreateViewHolder -> LuaLayout -> margin applier, not a source regex.
        val adapter = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, LuaRecyclerAdapter::class.java) as LuaRecyclerAdapter
        setField(adapter, "mLayout", layout)
        setField(adapter, "loadlayout", loader)
        val holder = adapter.onCreateViewHolder(RecordingGroup(context), 0)
        assertSame(host, holder.itemView)
        val params = host.recordedParams as RecyclerView.LayoutParams
        assertEquals(-1, params.width)
        assertEquals(-2, params.height)
        assertEquals(12, params.bottomMargin)
        assertEquals(20, params.leftMargin)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun productionAttributesIdsAndDecorationOrderAreActuallyExecuted() {
        val (loader, context, errors) = fixture()
        val host = RecordingView(context)
        val source = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue): LuaValue = host.toLuaInstance()
            })
            set("id", "title")
            set("alpha", "0.25")
            set("enabled", "false")
            set("padding", 7)
            set("layout_width", 123)
        }
        val env = LuaTable()
        val seen = mutableListOf<String>()
        val hooks = LuaTable().apply {
            set("onCreated", object : TwoArgFunction() {
                override fun call(view: LuaValue, layout: LuaValue): LuaValue {
                    assertSame(source, layout)
                    assertEquals(1f, host.recordedAlpha)
                    seen += "created"
                    return LuaValue.NIL
                }
            })
            set("onLoaded", object : TwoArgFunction() {
                override fun call(view: LuaValue, layout: LuaValue): LuaValue {
                    assertSame(source, layout)
                    assertSame(host, env["title"].touserdata())
                    assertEquals(0.25f, host.recordedAlpha)
                    assertFalse(host.recordedEnabled)
                    assertEquals(listOf(7, 7, 7, 7), host.recordedPadding)
                    assertEquals(123, host.recordedParams!!.width)
                    seen += "loaded"
                    return LuaValue.NIL
                }
            })
        }
        assertSame(host, loader.loadDecorated(source, env, hooks, paramsFactory()).touserdata())
        assertEquals(listOf("created", "loaded"), seen)
        assertTrue(errors.toString(), errors.isEmpty())
        assertSame(host, loader.get("title")!!.touserdata())
        assertTrue(loader.id.containsKey("title"))
        // Ordinary loads must not retain editor callbacks from a prior generation.
        loader.load(source, env, paramsFactory())
        assertEquals(listOf("created", "loaded"), seen)
    }

    @Test fun hookFailureRestoresScopeAndCustomParamsStillUseProductionAttributes() {
        val (loader, context, errors) = fixture()
        val host = RecordingView(context)
        val layout = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue) = host.toLuaInstance()
            })
            set("layout_height", 87)
        }
        val hooks = LuaTable().apply {
            set("onCreated", object : TwoArgFunction() {
                override fun call(view: LuaValue, layout: LuaValue): LuaValue = error("decoration failed")
            })
        }
        assertTrue(runCatching { loader.loadDecorated(layout, LuaTable(), hooks, paramsFactory()) }.isFailure)
        loader.load(layout, LuaTable(), paramsFactory())
        assertEquals(87, host.recordedParams!!.height)
        var customFactoryCalled = false
        hooks.set("onCreated", LuaValue.NIL)
        hooks.set("layoutParamsFactory", object : TwoArgFunction() {
            override fun call(paramsClass: LuaValue, source: LuaValue): LuaValue {
                assertSame(layout, source)
                customFactoryCalled = true
                return paramsFactory()
            }
        })
        loader.loadDecorated(layout, LuaTable(), hooks, LuaValue.NIL)
        assertTrue(customFactoryCalled)
        assertEquals(87, host.recordedParams!!.height)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun recursiveChildrenUseSameProductionLoaderAndDecorationScope() {
        val (loader, context, errors) = fixture()
        val parent = RecordingGroup(context)
        val child = RecordingView(context)
        val childLayout = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue) = child.toLuaInstance()
            })
            set("id", "child")
            set("alpha", 0.5)
            set("layout_height", 56)
        }
        val parentLayout = LuaTable().apply {
            set(1, object : OneArgFunction() {
                override fun call(arg: LuaValue) = parent.toLuaInstance()
            })
            set(2, childLayout)
        }
        val visited = mutableListOf<LuaValue>()
        val hooks = LuaTable().apply {
            set("onLoaded", object : TwoArgFunction() {
                override fun call(view: LuaValue, layout: LuaValue): LuaValue {
                    visited += layout
                    return LuaValue.NIL
                }
            })
        }
        val env = LuaTable()
        loader.loadDecorated(parentLayout, env, hooks, paramsFactory())
        assertEquals(listOf(childLayout, parentLayout), visited)
        assertEquals(listOf(child), parent.added)
        assertSame(child, env["child"].touserdata())
        assertEquals(0.5f, child.recordedAlpha)
        assertEquals(56, child.recordedParams!!.height)
        assertTrue(errors.toString(), errors.isEmpty())
    }
}
