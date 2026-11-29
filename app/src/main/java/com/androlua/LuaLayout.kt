package com.androlua

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.InputFilter
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.AdapterView
import android.widget.Checkable
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.ListView
import androidx.core.view.ViewCompat
import com.androlua.adapter.ArrayListAdapter
import com.androlua.adapter.LuaAdapter
import com.androlua.layout.LayoutEnums
import com.androlua.layout.LayoutParamsApplier
import com.androlua.layout.LayoutReflection
import com.androlua.layout.LayoutSrcLoader
import com.androlua.layout.LayoutTextSupport
import com.androlua.layout.LayoutTint
import com.androlua.layout.LayoutValueParser
import com.androlua.layout.LayoutViewFactory
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.nekolaska.ktx.asString
import com.nekolaska.ktx.firstArg
import com.nekolaska.ktx.isNotNil
import com.nekolaska.ktx.require
import com.nekolaska.ktx.secondArg
import com.nekolaska.ktx.toLuaInstance
import com.nekolaska.ktx.toLuaValue
import github.daisukiKaffuChino.LuaPagerAdapter
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.LuaValue.NIL
import org.luaj.Varargs
import org.luaj.lib.VarArgFunction
import org.luaj.lib.jse.CoerceLuaToJava
import java.util.Locale
import androidx.core.graphics.drawable.toDrawable

fun LuaValue.toView(): View = this.touserdata(View::class.java)

/**
 * 表驱动布局加载器。实现拆在 [com.androlua.layout]：
 * - [LayoutEnums] / [LayoutValueParser] / [LayoutViewFactory]
 * - [LayoutParamsApplier] layout_* · margin · padding · 嵌套 LP 类
 * - [LayoutSrcLoader] src / @drawable
 * - [LayoutTint] / [LayoutTextSupport] / [LayoutReflection]
 */
class LuaLayout(private val initialContext: Context) {
    private companion object {
        val scaleTypes = ScaleType.entries
    }

    private val dm = initialContext.resources.displayMetrics
    private val ids = HashMap<String, Int>()
    private val luaValueContext: LuaValue = initialContext.toLuaInstance()
    private val luaContext = luaValueContext.touserdata(LuaContext::class.java)

    private val values = LayoutValueParser(initialContext, luaContext, dm)
    private val viewFactory = LayoutViewFactory(initialContext, luaContext, luaValueContext)
    private val paramsApplier = LayoutParamsApplier(luaContext, values, ids)
    private val srcLoader = LayoutSrcLoader(initialContext, luaContext)

    // Scoped to an explicit editor load, including its recursively loaded children/pages.
    // Ordinary load() calls have no decorations and keep their existing behaviour.
    private var decorationHooks: LuaTable? = null

    /**
     * User-invoked layout editors may decorate views without reimplementing inflation.
     * onCreated(view, layout) runs before attributes; onLoaded(view, layout) runs after
     * LayoutParams/padding. Both receive the exact table passed to the production loader.
     * layoutParamsFactory(paramsClass, layout) may return a constructor callable for
     * unusual editor containers (e.g. AbsoluteLayout's four-argument LayoutParams),
     * or nil to retain the production constructor. Attribute application is unchanged.
     * Hooks are restored even on failure or a nested decorated load. This is not a sandbox.
     */
    @JvmOverloads
    fun loadDecorated(
        layout: LuaValue,
        env: LuaTable,
        hooks: LuaTable,
        params: LuaValue = ViewGroup.LayoutParams::class.java.toLuaValue(),
    ): LuaValue {
        val previous = decorationHooks
        decorationHooks = hooks
        try {
            return load(layout, env, params)
        } finally {
            decorationHooks = previous
        }
    }

    private fun decorate(name: String, view: LuaValue, layout: LuaValue) {
        val callback = decorationHooks?.get(name) ?: return
        if (!callback.isnil()) callback.call(view, layout)
    }

    val id: Map<String, Int> get() = ids
    val view: Map<String, LuaValue>
        field = HashMap<String, LuaValue>()

    fun type(): Int = LuaValue.TUSERDATA
    fun typename(): String = "LuaLayout"
    fun get(key: LuaValue): LuaValue? = view[key.asString()]
    fun get(key: String): LuaValue? = view[key]

    private fun getOrGenerateId(idString: String): Int =
        ids.getOrPut(idString) { View.generateViewId() }

    private fun processLuaPages(viewsTable: LuaTable, env: LuaTable): List<View> {
        val viewList = mutableListOf<View>()
        for (i in 1..viewsTable.length()) {
            val v = viewsTable[i]
            val page = when {
                v.isuserdata() -> v.toView()
                v.istable() -> load(v.checktable(), env).toView()
                v.isstring() -> load(luaContext.luaState.require(v), env).toView()
                else -> throw LuaError(
                    "Unsupported type for Lua pages: ${v.typename()}. Expected userdata, table, or string."
                )
            }
            viewList.add(page)
        }
        return viewList
    }

    @JvmOverloads
    fun load(
        layout: LuaValue,
        env: LuaTable = LuaTable(),
        params: LuaValue = ViewGroup.LayoutParams::class.java.toLuaValue()
    ): LuaValue {
        var lp = params
        val viewClass = layout[1]
        if (viewClass.isnil()) {
            val idHint = layout["id"].let {
                if (it.isstring()) " (id=\"${it.asString()}\")" else ""
            }
            throw LuaError(
                "loadlayout error: 布局表的第一个值必须是 View 类或构造函数$idHint。\n" +
                    "请检查是否遗漏了 import 语句，或者类名拼写是否正确。\n" +
                    "布局表内容: ${layout.checktable().dump()}"
            )
        }
        val view = viewFactory.create(viewClass, layout)
        decorate("onCreated", view, layout)
        val nativeView: View? = try {
            view.touserdata(View::class.java)
        } catch (_: Exception) {
            null
        }
        var childLayoutParamsClass: LuaValue? = null
        decorationHooks?.get("layoutParamsFactory")?.let { callback ->
            if (!callback.isnil()) {
                val factory = callback.call(lp, layout)
                if (!factory.isnil()) lp = factory
            }
        }
        lp = paramsApplier.create(lp)
        // 首遍收集 margin/padding 原值，结束时一次应用（不再二次 layout["…"]）
        val box = LayoutParamsApplier.Box()
        try {
            var key = NIL
            var next: Varargs
            while (!layout.next(key).also { next = it }.firstArg().isnil()) {
                try {
                    key = next.firstArg()
                    if (key.isint()) {
                        if (key.toint() > 1) {
                            // A callable factory can return a native ViewGroup even when
                            // layout[1] is not a Java class. Its actual class owns child params.
                            val childParams = childLayoutParamsClass ?: LayoutParamsApplier
                                .resolveNestedLayoutParamsLua(viewClass, nativeView)
                                .also { childLayoutParamsClass = it }
                            addChild(view, nativeView, viewClass, next.secondArg(), env, childParams)
                        }
                    } else if (key.isstring()) {
                        val keyString = key.asString()
                        val value = next.secondArg()
                        when {
                            box.accept(keyString, value) -> Unit
                            keyString.startsWith("layout_") -> paramsApplier.applyLayoutParam(keyString, value, lp)
                            else -> applyAttribute(keyString, value, view, nativeView, env, key)
                        }
                    }
                } catch (e: LuaError) {
                    reportAttrError(layout, viewClass, next, e)
                } catch (e: Exception) {
                    reportAttrError(layout, viewClass, next, e)
                }
            }

            if (box.hasMargin) {
                try {
                    paramsApplier.applyMargins(box, lp)
                } catch (e: Exception) {
                    luaContext.sendError("loadlayout margin 解析错误 ${layoutIdTag(layout)}", e)
                }
            }

            assignLayoutParams(view, nativeView, lp)
            if (box.hasPadding) {
                try {
                    paramsApplier.applyPadding(box, nativeView ?: view.toView())
                } catch (e: Exception) {
                    luaContext.sendError("loadlayout padding 解析错误 ${layoutIdTag(layout)}", e)
                }
            }
        } catch (e: Exception) {
            luaContext.sendError("loadlayout 布局错误 ${layoutIdTag(layout)}", e)
        }
        decorate("onLoaded", view, layout)
        return view
    }

    private fun layoutIdTag(layout: LuaValue): String {
        val id = layout["id"]
        return if (id.isstring()) "[${id.asString()}]" else ""
    }

    /** 将 Lua LayoutParams userdata 直接挂到 View，失败再走桥 */
    private fun assignLayoutParams(view: LuaValue, host: View?, lp: LuaValue) {
        if (host != null) {
            val raw = try {
                lp.touserdata()
            } catch (_: Exception) {
                null
            }
            if (raw is ViewGroup.LayoutParams) {
                host.layoutParams = raw
                return
            }
        }
        view["LayoutParams"] = lp
    }

    private fun reportAttrError(
        layout: LuaValue,
        viewClass: LuaValue,
        next: Varargs,
        e: Exception
    ) {
        val viewId = layout["id"].let {
            if (it.isstring()) it.asString() else viewClass.toString()
        }
        val root = e as? Throwable ?: return
        val cause = root.cause
        val detail = buildString {
            append(root.message ?: root.javaClass.simpleName)
            if (cause != null && cause !== root) {
                append(" | cause: ")
                append(cause.message ?: cause.javaClass.simpleName)
            }
        }
        luaContext.sendError(
            "loadlayout 属性错误 [$viewId] ${next.firstArg()}=${next.secondArg()}: $detail",
            e
        )
    }

    private fun addChild(
        parent: LuaValue,
        parentView: View?,
        parentClass: LuaValue,
        childRaw: LuaValue,
        env: LuaTable,
        layoutParamsClass: LuaValue,
    ) {
        var child = childRaw
        if (child.isnil()) return
        if (child.isstring()) {
            child = runCatching { luaContext.luaState.require(child) }.getOrElse {
                throw LuaError("无法 require 子布局: ${childRaw.asString()} — ${it.message}")
            }
        }
        val parentJavaClass = parentView?.javaClass ?: parentClass.touserdata(Class::class.java)
        if (parentJavaClass != null && AdapterView::class.java.isAssignableFrom(parentJavaClass)) {
            if (!child.istable()) {
                throw LuaError("AdapterView 子项需要布局表，实际为 ${child.typename()}")
            }
            parent.jset("adapter", LuaAdapter(luaContext, child.checktable()))
            return
        }
        if (!child.istable() && !child.isuserdata()) {
            throw LuaError(
                "子节点需要布局表 / View userdata / 布局路径字符串，实际为 ${child.typename()}"
            )
        }
        val childView = if (child.isuserdata()) {
            child
        } else {
            if (layoutParamsClass.isnil()) load(child, env) else load(child, env, layoutParamsClass)
        }
        // ViewGroup 热路径：直接 addView，少一次 parent["addView"] 桥查找
        if (parentView is ViewGroup) {
            val childHost = try {
                childView.toView()
            } catch (_: Exception) {
                null
            }
            if (childHost != null) {
                parentView.addView(childHost)
                return
            }
        }
        val addView = parent["addView"]
        if (addView.isnil()) {
            throw LuaError(
                "父控件无法 addView（${parentClass} 可能不是 ViewGroup）"
            )
        }
        addView.call(childView)
    }

    private fun applyAttribute(
        keyString: String,
        rawValue: LuaValue,
        view: LuaValue,
        nativeView: View?,
        env: LuaTable,
        key: LuaValue
    ) {
        fun requireView(): View = nativeView ?: view.toView()
        var tValue = rawValue

        when (keyString) {
            "style", "styleAttr", "styleRes", "theme" -> return

            "id" -> {
                val name = tValue.asString().trim()
                if (name.isEmpty()) throw LuaError("id 不能为空字符串")
                val viewId = getOrGenerateId(name)
                // 直设 View id，避免 view["id"]= 桥
                try {
                    requireView().id = viewId
                } catch (_: Exception) {
                    view["id"] = viewId
                }
                this.view[name] = view
                env[tValue] = view
                return
            }

            "text" -> {
                val host = requireView()
                val s = if (tValue.isstring() || tValue.isnumber()) {
                    tValue.asString()
                } else {
                    tValue.tostring().asString()
                }
                val tv = LayoutTextSupport.resolve(host)
                if (tv != null) {
                    tv.text = s
                } else if (!LayoutReflection.trySetJavaValue(host, "text", s)) {
                    view["text"] = tValue.tostring()
                }
                return
            }

            "textSize" -> {
                val size = values.toTextSizePx(tValue)
                LayoutTextSupport.setTextSizePx(requireView(), size)
                return
            }

            "textStyle" -> {
                val style = when (tValue.asString().lowercase(Locale.ROOT)) {
                    "bold" -> Typeface.BOLD
                    "normal" -> Typeface.NORMAL
                    "italic" -> Typeface.ITALIC
                    "italic|bold", "bold|italic", "bold_italic", "bolditalic" ->
                        Typeface.BOLD_ITALIC
                    else -> throw LuaError(
                        "Unsupported textStyle: ${tValue.asString()}（可用: normal/bold/italic/bold|italic）"
                    )
                }
                LayoutTextSupport.setTypeface(requireView(), Typeface.defaultFromStyle(style))
                return
            }

            "scaleType" -> {
                val scale = tValue.touserdata(ScaleType::class.java) ?: run {
                    val raw = tValue.asString().trim()
                    val alias = raw.lowercase(Locale.ROOT).replace('-', '_')
                    val idx = LayoutEnums.scaleType[raw] ?: LayoutEnums.scaleType[alias]
                        ?: throw LuaError(
                            "不支持的 scaleType: $raw（可用: matrix/fitXY/fitStart/fitCenter/fitEnd/center/centerCrop/centerInside）"
                        )
                    scaleTypes.getOrNull(idx) ?: throw LuaError("scaleType 内部下标越界: $idx")
                }
                val host = requireView()
                if (host is ImageView) {
                    host.scaleType = scale
                } else {
                    throw LuaError(
                        "scaleType 仅适用于 ImageView，实际为 ${host.javaClass.simpleName}"
                    )
                }
                return
            }

            "ellipsize" -> {
                val at = tValue.touserdata(TextUtils.TruncateAt::class.java) ?: run {
                    val name = tValue.asString().uppercase(Locale.ROOT)
                    runCatching { TextUtils.TruncateAt.valueOf(name) }.getOrElse {
                        throw LuaError(
                            "不支持的 ellipsize: ${tValue.asString()}（可用: START/END/MIDDLE/MARQUEE）"
                        )
                    }
                }
                LayoutTextSupport.setEllipsize(requireView(), at)
                return
            }

            "url" -> if (nativeView is WebView && !LayoutReflection.canSetJavaProperty(nativeView.javaClass, keyString)) {
                nativeView.loadUrl(tValue.checkjstring())
                return
            }

            "hint" -> {
                val host = requireView()
                val s = if (tValue.isstring() || tValue.isnumber()) {
                    tValue.asString()
                } else {
                    tValue.tostring().asString()
                }
                // TextInputLayout：只设外层浮动 hint，勿落到内部 EditText（否则双 Hint）
                runCatching {
                    LayoutTextSupport.setHint(host, s)
                }.onFailure {
                    if (!LayoutReflection.trySetJavaValue(host, "hint", s)) {
                        view["hint"] = tValue.tostring()
                    }
                }
                return
            }

            "enabled" -> {
                requireView().isEnabled = values.toBoolean(tValue)
                return
            }
            "selected" -> {
                requireView().isSelected = values.toBoolean(tValue)
                return
            }
            "clickable" -> {
                requireView().isClickable = values.toBoolean(tValue)
                return
            }
            "focusable" -> {
                requireView().isFocusable = values.toBoolean(tValue)
                return
            }
            "alpha" -> {
                val a = when {
                    tValue.isnumber() -> tValue.todouble().toFloat()
                    tValue.isstring() -> tValue.asString().toFloatOrNull()
                        ?: throw LuaError("无法解析 alpha: ${tValue.asString()}")
                    else -> throw LuaError("alpha 需要 number")
                }
                requireView().alpha = a
                return
            }

            "textColor", "TextColor" -> {
                LayoutTextSupport.setTextColor(requireView(), values.toColorIntValue(tValue))
                return
            }

            "hintTextColor", "HintTextColor", "textColorHint", "TextColorHint" -> {
                LayoutTextSupport.setHintTextColor(
                    requireView(), values.toColorIntValue(tValue)
                )
                return
            }

            "BackgroundColor", "backgroundColor" -> {
                requireView().setBackgroundColor(values.toColorIntValue(tValue))
                return
            }

            "BackgroundTintList", "backgroundTintList", "backgroundTint" -> {
                val csl = values.toColorStateList(tValue)
                when (val v = requireView()) {
                    is MaterialButton -> v.backgroundTintList = csl
                    else -> ViewCompat.setBackgroundTintList(v, csl)
                }
                return
            }

            // MaterialButton / FAB 等：int / "#AARRGGBB" / ?attr / ColorStateList → ColorStateList
            // 切勿走默认 Java setter：setIconTint 要 ColorStateList，int 会 IllegalArgumentException
            "iconTint", "IconTint", "iconTintList", "IconTintList" -> {
                val host = requireView()
                val csl = try {
                    values.toColorStateList(tValue)
                } catch (e: LuaError) {
                    throw LuaError(
                        "iconTint 颜色无效（${host.javaClass.simpleName}）: ${e.message}"
                    )
                }
                if (!LayoutTint.applyIconTint(host, csl)) {
                    throw LuaError(
                        "iconTint 无法应用到 ${host.javaClass.simpleName}：" +
                            "需要 MaterialButton / FAB / Chip / ImageView / TextInputLayout 或带 setIconTint(ColorStateList) 的控件"
                    )
                }
                return
            }

            "TintColor", "tintColor" -> {
                LayoutTint.apply(requireView(), values.toColorStateList(tValue))
                return
            }

            "dividerHeight", "DividerHeight" -> {
                val px = values.toLayoutSize(tValue)
                val v = requireView()
                if (v is ListView) {
                    v.dividerHeight = px
                } else {
                    throw LuaError(
                        "dividerHeight 仅适用于 ListView，实际为 ${v.javaClass.simpleName}（RecyclerView 请删除该属性）"
                    )
                }
                return
            }

            "strokeColor", "StrokeColor" -> {
                // CardView: setStrokeColor(int)；MaterialButton/Chip: ColorStateList
                val csl = values.toColorStateList(tValue)
                val color = csl.defaultColor
                when (val v = requireView()) {
                    is MaterialCardView -> {
                        // API 有 int 与 ColorStateList 重载；int 兼容更广
                        v.strokeColor = color
                    }
                    is MaterialButton -> v.strokeColor = csl
                    is Chip -> v.chipStrokeColor = csl
                    else -> {
                        val mCsl = LayoutReflection.cachedMethod(
                            LayoutReflection.colorStateListSetterCache(), v.javaClass,
                            "setStrokeColor", ColorStateList::class.java
                        )
                        if (mCsl != null) {
                            mCsl.invoke(v, csl)
                        } else {
                            val mInt = LayoutReflection.cachedMethod(
                                LayoutReflection.intSetterCache(), v.javaClass, "setStrokeColor",
                                Int::class.javaPrimitiveType!!
                            )
                            if (mInt != null) {
                                mInt.invoke(v, color)
                            } else {
                                throw LuaError(
                                    "strokeColor 需要 MaterialCardView / MaterialButton / Chip，实际为 ${v.javaClass.simpleName}"
                                )
                            }
                        }
                    }
                }
                return
            }

            "strokeWidth", "StrokeWidth" -> {
                val px = values.toDimensionPx(tValue)
                val pxInt = px.toInt()
                when (val v = requireView()) {
                    is MaterialCardView -> v.strokeWidth = pxInt
                    is MaterialButton -> v.strokeWidth = pxInt
                    is Chip -> v.chipStrokeWidth = px
                    else -> {
                        val m = LayoutReflection.cachedMethod(
                            LayoutReflection.intSetterCache(), v.javaClass, "setStrokeWidth",
                            Int::class.javaPrimitiveType!!
                        )
                        if (m != null) {
                            m.invoke(v, pxInt)
                        } else if (!LayoutReflection.invokeFloatSetter(v, "setStrokeWidth", px)) {
                            throw LuaError(
                                "strokeWidth 需要 MaterialCardView / MaterialButton / Chip，实际为 ${v.javaClass.simpleName}"
                            )
                        }
                    }
                }
                return
            }

            "items" -> {
                val adapter = view["adapter"]
                if (adapter.isNotNil()) {
                    adapter["addAll"].call(tValue)
                } else {
                    view["setAdapter"].jcall(
                        ArrayListAdapter(
                            initialContext,
                            android.R.layout.simple_list_item_1,
                            CoerceLuaToJava.arrayCoerce(tValue, String::class.java) as Array<*>
                        )
                    )
                }
                return
            }

            "minHeight" -> {
                requireView().minimumHeight = values.toDimensionPx(tValue).toInt()
                return
            }
            "minWidth" -> {
                requireView().minimumWidth = values.toDimensionPx(tValue).toInt()
                return
            }

            "pages" -> {
                val viewList = processLuaPages(tValue.checktable(), env)
                val pagerAdapter = LuaPagerAdapter()
                pagerAdapter.setData(viewList)
                view["setAdapter"].jcall(pagerAdapter)
                return
            }

            "pagesWithTitle" -> {
                val table = tValue.checktable()
                val viewList = processLuaPages(table[1].checktable(), env)
                val titlesTable = table[2].checktable()
                val titleList = mutableListOf<String>()
                for (i in 1..titlesTable.length()) {
                    titleList.add(titlesTable[i].asString())
                }
                val pagerAdapter = LuaPagerAdapter()
                pagerAdapter.setData(viewList, titleList)
                view["setAdapter"].jcall(pagerAdapter)
                return
            }

            "src" -> {
                srcLoader.apply(tValue, requireView(), view)
                return
            }

            "background" -> {
                when {
                    tValue.isuserdata(Drawable::class.java) ->
                        view.jset("background", tValue.touserdata(Drawable::class.java))
                    tValue.isuserdata(Bitmap::class.java) -> {
                        val bmp = tValue.touserdata(Bitmap::class.java) as Bitmap
                        view.jset(
                            "background",
                            bmp.toDrawable(initialContext.resources)
                        )
                    }
                    tValue.isnumber() ->
                        view.jset("backgroundColor", tValue.toint())
                    tValue.isstring() -> {
                        val str = tValue.asString().trim()
                        when {
                            str.isEmpty() -> { /* ignore */ }
                            str.startsWith("#") || str.startsWith("?") ->
                                requireView().setBackgroundColor(values.toColorIntValue(tValue))
                            else -> view.jset(
                                "background",
                                LuaBitmapDrawable(luaContext, str)
                            )
                        }
                    }
                    else -> throw LuaError(
                        "background 需要 Drawable / Bitmap / 颜色 / 路径字符串，实际为 ${tValue.typename()}"
                    )
                }
                return
            }

            "visibility" -> {
                val v = when {
                    tValue.isnumber() -> tValue.toint()
                    tValue.isboolean() -> if (tValue.toboolean()) View.VISIBLE else View.GONE
                    tValue.isstring() -> values.toIntValue(tValue, "visibility")
                    else -> throw LuaError(
                        "visibility 需要 \"visible\"/\"invisible\"/\"gone\"、int 或 boolean"
                    )
                }
                requireView().visibility = v
                return
            }

            "singleLine" -> {
                LayoutTextSupport.setSingleLine(requireView(), values.toBoolean(tValue))
                return
            }
            "maxLines" -> {
                LayoutTextSupport.setMaxLines(requireView(), values.toIntValue(tValue))
                return
            }
            "maxLength" -> {
                val n = values.toIntValue(tValue)
                if (n < 0) throw LuaError("maxLength 不能为负")
                val host = requireView()
                val tv = LayoutTextSupport.resolve(host)
                if (tv != null) {
                    val filters = tv.filters?.filterNot { it is InputFilter.LengthFilter }
                        ?.toMutableList() ?: mutableListOf()
                    filters.add(InputFilter.LengthFilter(n))
                    tv.filters = filters.toTypedArray()
                } else if (!LayoutReflection.invokeIntSetter(host, "setMaxLength", n)) {
                    throw LuaError(
                        "maxLength 仅适用于 TextView / MaterialTextField，实际为 ${host.javaClass.simpleName}"
                    )
                }
                return
            }
            "inputType" -> {
                LayoutTextSupport.setInputType(
                    requireView(), values.toIntValue(tValue, "inputType")
                )
                return
            }
            "imeOptions" -> {
                LayoutTextSupport.setImeOptions(
                    requireView(), values.toIntValue(tValue, "imeOptions")
                )
                return
            }
            "lineSpacingMultiplier" -> {
                val mult = when {
                    tValue.isnumber() -> tValue.todouble().toFloat()
                    tValue.isstring() -> tValue.asString().toFloatOrNull()
                        ?: throw LuaError("无法解析 lineSpacingMultiplier: ${tValue.asString()}")
                    else -> throw LuaError("lineSpacingMultiplier 需要 number")
                }
                LayoutTextSupport.setLineSpacingMultiplier(requireView(), mult)
                return
            }
            "lineSpacingExtra" -> {
                LayoutTextSupport.setLineSpacingExtra(
                    requireView(), values.toDimensionPx(tValue)
                )
                return
            }
            "elevation" -> {
                requireView().elevation = values.toDimensionPx(tValue)
                return
            }
            "CardBackgroundColor", "cardBackgroundColor" -> {
                val color = values.toColorIntValue(tValue)
                val v = requireView()
                if (v is MaterialCardView) v.setCardBackgroundColor(color)
                else v.setBackgroundColor(color)
                return
            }
            "cardElevation", "CardElevation" -> {
                val px = values.toDimensionPx(tValue)
                val v = requireView()
                if (v is MaterialCardView) v.cardElevation = px else v.elevation = px
                return
            }
            "gravity" -> {
                val g = values.toIntValue(tValue, "gravity")
                val v = requireView()
                if (LayoutReflection.invokeIntSetter(v, "setGravity", g)) return
                // TextInputLayout 等：落到内部 EditText
                val tv = LayoutTextSupport.resolve(v)
                if (tv != null && LayoutReflection.invokeIntSetter(tv, "setGravity", g)) return
                throw LuaError(
                    "gravity 需要 setGravity(int)（如 TextView、LinearLayout），实际为 ${v.javaClass.simpleName}"
                )
            }
            "radius", "cornerRadius" -> {
                val px = values.toDimensionPx(tValue)
                val v = requireView()
                if (v is MaterialCardView) {
                    v.radius = px
                } else if (v is MaterialButton) {
                    v.cornerRadius = px.toInt()
                } else if (!LayoutReflection.invokeFloatSetter(v, "setRadius", px)) {
                    throw LuaError(
                        "radius/cornerRadius 需要 MaterialCardView / MaterialButton 或 setRadius(float)，实际为 ${v.javaClass.simpleName}"
                    )
                }
                return
            }
            "Checked", "checked" -> {
                val on = values.toBoolean(tValue)
                when (val v = requireView()) {
                    is Checkable -> v.isChecked = on
                    else -> {
                        if (!LayoutReflection.invokeBooleanSetter(v, "setChecked", on)) {
                            throw LuaError(
                                "Checked 需要实现 Checkable 或提供 setChecked(boolean)，实际为 ${v.javaClass.simpleName}"
                            )
                        }
                    }
                }
                return
            }
            "checkable", "Checkable" -> {
                val on = values.toBoolean(tValue)
                when (val v = requireView()) {
                    is Chip -> v.isCheckable = on
                    is MaterialCardView -> v.isCheckable = on
                    is MaterialButton -> v.isCheckable = on
                    else -> {
                        if (!LayoutReflection.invokeBooleanSetter(v, "setCheckable", on)) {
                            throw LuaError(
                                "checkable 需要 setCheckable(boolean)，实际为 ${v.javaClass.simpleName}"
                            )
                        }
                    }
                }
                return
            }

            else -> if (keyString.startsWith("on")) {
                if (tValue.isstring()) {
                    val finalVal = tValue
                    tValue = object : VarArgFunction() {
                        override fun invoke(args: Varargs): Varargs {
                            return env[finalVal].invoke(args)
                        }
                    }
                }
                view[key] = tValue
                return
            }
        }

        if (nativeView != null) {
            if (applyWritableJavaProperty(nativeView, keyString, key, tValue, view)) return
            // TextInputLayout / MaterialTextField：外层无 setter 时回退内部 EditText
            val inner = LayoutTextSupport.resolve(nativeView)
            if (inner != null && inner !== nativeView &&
                applyWritableJavaProperty(inner, keyString, key, tValue)
            ) return
            val setterHint = LayoutReflection.setterName(keyString)
            throw LuaError(
                "不支持的属性 '$keyString'（${nativeView.javaClass.simpleName} 无 $setterHint / field）"
            )
        }
        if (tValue.type() == LuaValue.TSTRING) {
            tValue = values.toValue(tValue.asString(), keyString).toLuaValue()
        }
        view[key] = tValue
    }

    /**
     * 通用属性优先调用缓存 setter，必要时用同一目标的 JavaInstance 处理重载或字段。
     */
    private fun applyWritableJavaProperty(
        host: View,
        keyString: String,
        key: LuaValue,
        value: LuaValue,
        luaTarget: LuaValue? = null,
    ): Boolean {
        if (!LayoutReflection.canSetJavaProperty(host.javaClass, keyString)) return false

        var bridgeValue = value
        when {
            value.isboolean() -> {
                if (LayoutReflection.trySetJavaValue(host, keyString, value.toboolean())) return true
            }
            value.isnumber() -> {
                val setter = LayoutReflection.setterName(keyString)
                val number = value.todouble()
                val integer = number.toInt()
                if (integer.toDouble() == number && LayoutReflection.invokeIntSetter(host, setter, integer)) return true
                if (LayoutReflection.invokeFloatSetter(host, setter, number.toFloat())) return true
                // 数字字符串保留 int/float 快路径，桥接仍按布局规则转换。
                if (value.type() == LuaValue.TSTRING) {
                    bridgeValue = values.toValue(value.asString(), keyString).toLuaValue()
                }
            }
            value.isstring() -> {
                val parsed = values.toValue(value.asString(), keyString)
                if (LayoutReflection.trySetJavaValue(host, keyString, parsed)) return true
                bridgeValue = parsed.toLuaValue()
            }
            value.isuserdata() -> {
                if (LayoutReflection.trySetJavaValue(host, keyString, value.touserdata())) return true
            }
        }
        (luaTarget ?: host.toLuaInstance())[key] = bridgeValue
        return true
    }
}
