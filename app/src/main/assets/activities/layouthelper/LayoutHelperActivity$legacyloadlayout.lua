-- Explicit compatibility entry point. Keep its old constructor order, permissive
-- setters and adapter handling; share the editor-specific work with LuaLayout preview.
local Preview = require "activities.layouthelper.LayoutHelperActivity$preview"
local bindClass = luajava.bindClass
local AdapterView = bindClass "android.widget.AdapterView"
local String = bindClass "java.lang.String"
local TypedValue = bindClass "android.util.TypedValue"
local BitmapDrawable = bindClass "android.graphics.drawable.BitmapDrawable"
local ArrayListAdapter = bindClass "com.androlua.adapter.ArrayListAdapter"
local AbsoluteLayout = bindClass "android.widget.AbsoluteLayout"
local LuaAdapter = bindClass "com.androlua.adapter.LuaAdapter"
local ContextThemeWrapper = bindClass "androidx.appcompat.view.ContextThemeWrapper"
local View = bindClass "android.view.View"
local ViewGroup = bindClass "android.view.ViewGroup"
local NineBitmapDrawable = bindClass "com.androlua.NineBitmapDrawable"
local TruncateAt = bindClass("android.text.TextUtils$TruncateAt")
local Typeface = bindClass "android.graphics.Typeface"
local scaleTypes = bindClass("android.widget.ImageView$ScaleType").values()
local android_R = bindClass("android.R")
local Context = bindClass "android.content.Context"
local DisplayMetrics = bindClass "android.util.DisplayMetrics"

local checkValue

local function themeValue(state, v, context)
    local attrId = state.preview.resourceId(v, "attr", true)
    if not attrId then return nil end
    local outValue = TypedValue()
    if context.getTheme().resolveAttribute(attrId, outValue, true) then return outValue end
end

local function resolveThemeAttributeValue(state, v)
    if not v:find("^%?") then return nil end
    local outValue = themeValue(state, v, state.context)
    if not outValue then return nil end
    if outValue.type == TypedValue.TYPE_DIMENSION then
        return outValue.getDimension(state.metrics)
    elseif outValue.type == TypedValue.TYPE_FLOAT then
        return outValue.getFloat()
    elseif outValue.type >= TypedValue.TYPE_FIRST_INT and outValue.type <= TypedValue.TYPE_LAST_INT then
        return outValue.data
    elseif outValue.type == TypedValue.TYPE_STRING and outValue.string then
        return checkValue(state, tostring(outValue.string))
    elseif outValue.resourceId and outValue.resourceId ~= 0 then
        return outValue.resourceId
    end

    return outValue.data
end

local function safeCall(target, method, ...)
    local setter = target and target[method]
    if setter then
        local ok = pcall(setter, ...)
        return ok
    end
    return false
end

local function warnUnsupportedAttribute(state, k, v, err)
    local key = tostring(k) .. ":" .. tostring(v)
    if state.warnedAttributes[key] then
        return
    end
    state.warnedAttributes[key] = true
    print("LayoutHelper skip unsupported attribute: " .. tostring(k) .. "=" .. tostring(v) .. (err and (" (" .. tostring(err) .. ")") or ""))
end

local toint = {
    --android:drawingCacheQuality
    auto = 0,
    low = 1,
    high = 2,

    --android:importantForAccessibility
    auto = 0,
    yes = 1,
    no = 2,

    --android:layerType
    none = 0,
    software = 1,
    hardware = 2,

    --android:layoutDirection
    ltr = 0,
    rtl = 1,
    inherit = 2,
    locale = 3,

    --android:scrollbarStyle
    insideOverlay = 0x0,
    insideInset = 0x01000000,
    outsideOverlay = 0x02000000,
    outsideInset = 0x03000000,

    --android:visibility
    visible = 0,
    invisible = View.INVISIBLE,
    gone = View.GONE,

    wrap_content = -2,
    fill_parent = -1,
    match_parent = -1,
    wrap = -2,
    fill = -1,
    match = -1,

    --android:autoLink
    none = 0x00,
    web = 0x01,
    email = 0x02,
    phon = 0x04,
    map = 0x08,
    all = 0x0f,

    --android:orientation
    vertical = 1,
    horizontal = 0,

    --android:gravity
    axis_clip = 8,
    axis_pull_after = 4,
    axis_pull_before = 2,
    axis_specified = 1,
    axis_x_shift = 0,
    axis_y_shift = 4,
    bottom = 80,
    center = 17,
    center_horizontal = 1,
    center_vertical = 16,
    clip_horizontal = 8,
    clip_vertical = 128,
    display_clip_horizontal = 16777216,
    display_clip_vertical = 268435456,
    --fill = 119,
    fill_horizontal = 7,
    fill_vertical = 112,
    horizontal_gravity_mask = 7,
    left = 3,
    no_gravity = 0,
    relative_horizontal_gravity_mask = 8388615,
    relative_layout_direction = 8388608,
    right = 5,
    start = 8388611,
    top = 48,
    vertical_gravity_mask = 112,
    ["end"] = 8388613,

    --android:textAlignment
    inherit = 0,
    gravity = 1,
    textStart = 2,
    textEnd = 3,
    textCenter = 4,
    viewStart = 5,
    viewEnd = 6,

    --android:inputType
    none = 0x00000000,
    text = 0x00000001,
    textCapCharacters = 0x00001001,
    textCapWords = 0x00002001,
    textCapSentences = 0x00004001,
    textAutoCorrect = 0x00008001,
    textAutoComplete = 0x00010001,
    textMultiLine = 0x00020001,
    textImeMultiLine = 0x00040001,
    textNoSuggestions = 0x00080001,
    textUri = 0x00000011,
    textEmailAddress = 0x00000021,
    textEmailSubject = 0x00000031,
    textShortMessage = 0x00000041,
    textLongMessage = 0x00000051,
    textPersonName = 0x00000061,
    textPostalAddress = 0x00000071,
    textPassword = 0x00000081,
    textVisiblePassword = 0x00000091,
    textWebEditText = 0x000000a1,
    textFilter = 0x000000b1,
    textPhonetic = 0x000000c1,
    textWebEmailAddress = 0x000000d1,
    textWebPassword = 0x000000e1,
    number = 0x00000002,
    numberSigned = 0x00001002,
    numberDecimal = 0x00002002,
    numberPassword = 0x00000012,
    phone = 0x00000003,
    datetime = 0x00000004,
    date = 0x00000014,
    time = 0x00000024,

    --android:imeOptions
    normal = 0x00000000,
    actionUnspecified = 0x00000000,
    actionNone = 0x00000001,
    actionGo = 0x00000002,
    actionSearch = 0x00000003,
    actionSend = 0x00000004,
    actionNext = 0x00000005,
    actionDone = 0x00000006,
    actionPrevious = 0x00000007,
    flagNoFullscreen = 0x2000000,
    flagNavigatePrevious = 0x4000000,
    flagNavigateNext = 0x8000000,
    flagNoExtractUi = 0x10000000,
    flagNoAccessoryAction = 0x20000000,
    flagNoEnterAction = 0x40000000,
    flagForceAscii = 0x80000000,

}

local scaleType = {
    --android:scaleType
    matrix = 0,
    fitXY = 1,
    fitStart = 2,
    fitCenter = 3,
    fitEnd = 4,
    center = 5,
    centerCrop = 6,
    centerInside = 7,
}

local rules = {
    layout_above = 2,
    layout_alignBaseline = 4,
    layout_alignBottom = 8,
    layout_alignEnd = 19,
    layout_alignLeft = 5,
    layout_alignParentBottom = 12,
    layout_alignParentEnd = 21,
    layout_alignParentLeft = 9,
    layout_alignParentRight = 11,
    layout_alignParentStart = 20,
    layout_alignParentTop = 10,
    layout_alignRight = 7,
    layout_alignStart = 18,
    layout_alignTop = 6,
    layout_below = 3,
    layout_centerHorizontal = 14,
    layout_centerInParent = 13,
    layout_centerVertical = 15,
    layout_toEndOf = 17,
    layout_toLeftOf = 0,
    layout_toRightOf = 1,
    layout_toStartOf = 16
}

local types = {
    px = 0,
    dp = 1,
    sp = 2,
    pt = 3,
    ["in"] = 4,
    mm = 5
}

local function checkType(v)
    local n, ty = string.match(v, "^(%-?%d*%.?%d+)(%a%a)$")
    return tonumber(n), types[ty]
end

local function checkPercent(state, value)
    local amount, axis = value:match("^(%-?%d*%.?%d+)%%([wh])$")
    if not axis then return nil end
    if not state.windowMetrics then
        local windowManager = state.context.getSystemService(Context.WINDOW_SERVICE)
        state.windowMetrics = DisplayMetrics()
        windowManager.getDefaultDisplay().getMetrics(state.windowMetrics)
    end
    local pixels = axis == "w" and state.windowMetrics.widthPixels or state.windowMetrics.heightPixels
    return tonumber(amount) * pixels / 100
end

local function checkint(s)
    if not s:find("|", 1, true) then return nil end
    local ret = 0
    for n in s:gmatch("[^|]+") do
        n = n:match("^%s*(.-)%s*$")
        if toint[n] then
            ret = ret | toint[n]
        else
            return nil
        end
    end
    return ret
end

local function checkNumber(state, var)
    if type(var) == "string" then
        if var == "true" then
            return true
        elseif var == "false" then
            return false
        end

        if toint[var] then
            return toint[var]
        end

        local i = checkint(var)
        if i then
            return i
        end

        local p = checkPercent(state, var)
        if p then
            return p
        end

        local h = string.match(var, "^#(%x+)$")
        if h then
            local c = tonumber(h, 16)
            if c then
                if #h <= 6 then
                    return c - 0x1000000
                elseif #h <= 8 then
                    if c > 0x7fffffff then
                        return c - 0x100000000
                    else
                        return c
                    end
                end
            end
        end

        local n, ty = checkType(var)
        if ty then
            return TypedValue.applyDimension(ty, n, state.metrics)
        end
    end
end

local function getViewClassConstructor(cls, contextObj, attrSet, styleAttr, styleRes)
    local ok, result = pcall(function()
        if styleAttr and styleRes then
            return cls(contextObj, attrSet, styleAttr, styleRes)
        elseif styleAttr then
            return cls(contextObj, attrSet, styleAttr)
        elseif styleRes then
            return cls(contextObj, attrSet, 0, styleRes)
        end
        return nil
    end)
    if ok and result then
        return result
    end
end

checkValue = function(state, var)
    local value = tonumber(var) or checkNumber(state, var)
    if value ~= nil then
        return value
    end

    if type(var) == "string" then
        local attrValue = resolveThemeAttributeValue(state, var)
        if attrValue ~= nil then
            return attrValue
        end

        local resourceId = state.preview.styleId(var, "style", true)
        if resourceId then
            return resourceId
        end
    end
    return var
end

local function trySetProperty(state, view, rawKey, value)
    if not view or not rawKey then
        return false
    end

    local methodKey = string.gsub(rawKey, "^(%w)", function(s)
        return string.upper(s)
    end)
    if methodKey == "Text" or methodKey == "Title" or methodKey == "Subtitle" or methodKey == "Hint" or methodKey == "Error" then
        return safeCall(view, "set" .. methodKey, value)
            or safeCall(view, "set" .. rawKey, value)
            or pcall(function() view[rawKey] = value end)
    end

    local checkedValue = rawKey == "layoutDirection" and value == "inherit" and 2 or checkValue(state, value)
    return safeCall(view, "set" .. methodKey, checkedValue)
        or safeCall(view, "set" .. rawKey, checkedValue)
        or safeCall(view, rawKey, checkedValue)
        or pcall(function() view[rawKey] = checkedValue end)
end

local function checkValues(state, ...)
    local vars = { ... }
    for n = 1, #vars do
        vars[n] = checkValue(state, vars[n])
    end
    return table.unpack(vars)
end

local function createBehaviorFromString(behaviorString)
    if behaviorString == "@string/bottom_sheet_behavior" then
        return bindClass("com.google.android.material.bottomsheet.BottomSheetBehavior")()
    elseif behaviorString == "@string/side_sheet_behavior" then
        return bindClass("com.google.android.material.sidesheet.SideSheetBehavior")()
    elseif behaviorString == "@string/hide_bottom_view_on_scroll_behavior" then
        return bindClass("com.google.android.material.behavior.HideBottomViewOnScrollBehavior")()
    elseif behaviorString == "@string/hide_view_on_scroll_behavior" then
        return bindClass("com.google.android.material.behavior.HideViewOnScrollBehavior")()
    elseif behaviorString == "@string/appbar_scrolling_view_behavior" then
        return bindClass("com.google.android.material.appbar.AppBarLayout$ScrollingViewBehavior")()
    elseif behaviorString == "@string/searchbar_scrolling_view_behavior" then
        return bindClass("com.google.android.material.search.SearchBar$ScrollingViewBehavior")()
    end
end

local function referenceName(value)
    if type(value) == "string" then return value:match("^@%+?id/(.+)$") or value end
    return value
end

local function applyReference(state, value, setter)
    local name = referenceName(value)
    local id = state.ids[name] or (type(value) == "number" and value)
    if id then
        setter(id)
    elseif state.pendingReferences and type(name) == "string" then
        table.insert(state.pendingReferences, { name = name, setter = setter })
    end
end

local function setattribute(state, view, params, k, v, bindings)
    if k == "style" or k == "theme" or k == "styleAttr" or k == "styleRes" then
        return true
    elseif k == "layout_x" then
        params.x = checkValue(state, v)
    elseif k == "layout_y" then
        params.y = checkValue(state, v)
    elseif k == "layout_weight" then
        params.weight = checkValue(state, v)
    elseif k == "layout_gravity" then
        params.gravity = checkValue(state, v)
    elseif k == "layout_anchorGravity" then
        safeCall(params, "setAnchorGravity", checkValue(state, v))
    elseif k == "layout_marginStart" then
        params.setMarginStart(checkValue(state, v))
    elseif k == "layout_marginEnd" then
        params.setMarginEnd(checkValue(state, v))
    elseif k == "layout_goneMarginLeft" then
        safeCall(params, "setGoneLeftMargin", checkValue(state, v))
    elseif k == "layout_goneMarginTop" then
        safeCall(params, "setGoneTopMargin", checkValue(state, v))
    elseif k == "layout_goneMarginRight" then
        safeCall(params, "setGoneRightMargin", checkValue(state, v))
    elseif k == "layout_goneMarginBottom" then
        safeCall(params, "setGoneBottomMargin", checkValue(state, v))
    elseif k == "layout_goneMarginStart" then
        safeCall(params, "setGoneStartMargin", checkValue(state, v))
    elseif k == "layout_goneMarginEnd" then
        safeCall(params, "setGoneEndMargin", checkValue(state, v))
    elseif k == "layout_behavior" then
        local behavior = type(v) == "string" and createBehaviorFromString(v) or v
        if behavior then
            params.setBehavior(behavior)
        end
    elseif k == "layout_anchor" then
        applyReference(state, v, function(id) params.setAnchorId(id) end)
    elseif k == "layout_collapseParallaxMultiplier" then
        params.setParallaxMultiplier(checkValue(state, v))
    elseif k == "layout_collapseMode" then
        params.setCollapseMode(checkValue(state, v))
    elseif k == "layout_scrollFlags" then
        params.setScrollFlags(checkValue(state, v))
    elseif k == "layout_alignWithParentIfMissing" then
        params.alignWithParent = checkValue(state, v)
    elseif rules[k] and (v == true or v == "true") then
        params.addRule(rules[k])
    elseif rules[k] and (v == false or v == "false") then
        safeCall(params, "removeRule", rules[k])
    elseif rules[k] then
        applyReference(state, v, function(id) params.addRule(rules[k], id) end)
    elseif k == "items" then
        --创建列表项目
        if type(v) == "table" then
            if view.adapter then
                view.adapter.addAll(v)
            else
                local adapter = ArrayListAdapter(state.context, android_R.layout.simple_list_item_1, String.array(v))
                view.setAdapter(adapter)
            end
        end
    elseif k == "pages" and type(v) == "table" then
        --创建页项目
    elseif k == "onClick" or k == "onTouch" or k == "tag" then
        -- Keep editor gestures and source identity, including in-place edits.
    elseif k == "textSize" then
        if tonumber(v) then
            view.setTextSize(tonumber(v))
        elseif type(v) == "string" then
            local n, ty = checkType(v)
            if ty then
                view.setTextSize(ty, n)
            else
                view.setTextSize(v)
            end
        else
            view.setTextSize(v)
        end
    elseif k == "textStyle" then
        if v == "bold" then
            local bold = Typeface.defaultFromStyle(Typeface.BOLD)
            view.setTypeface(bold)
        elseif v == "normal" then
            local normal = Typeface.defaultFromStyle(Typeface.NORMAL)
            view.setTypeface(normal)
        elseif v == "italic" then
            local italic = Typeface.defaultFromStyle(Typeface.ITALIC)
            view.setTypeface(italic)
        elseif v == "italic|bold" or v == "bold|italic" then
            local bold_italic = Typeface.defaultFromStyle(Typeface.BOLD_ITALIC)
            view.setTypeface(bold_italic)
        end
    elseif k == "ellipsize" then
        local ellipsize = type(v) == "string" and TruncateAt[string.upper(v)] or v
        if ellipsize then
            safeCall(view, "setEllipsize", ellipsize)
        end
    elseif k == "url" then
        safeCall(view, "loadUrl", v)
    elseif k == "src" then
        local host = this or state.context
        host.loadImage(state.preview.imageValue(v, false), view)
    elseif k == "scaleType" then
        local scale = type(v) == "string" and scaleTypes[scaleType[v]] or v
        if scale then
            safeCall(view, "setScaleType", scale)
        end
    elseif k == "textColor" then
        safeCall(view, "setTextColor", checkValue(state, v))
    elseif k == "hintTextColor" then
        safeCall(view, "setHintTextColor", checkValue(state, v))
    elseif k == "textAppearance" then
        safeCall(view, "setTextAppearance", view.getContext(), checkValue(state, v))
    elseif k == "textAlignment" then
        safeCall(view, "setTextAlignment", checkValue(state, v))
    elseif k == "inputType" then
        safeCall(view, "setInputType", checkValue(state, v))
    elseif k == "imeOptions" then
        safeCall(view, "setImeOptions", checkValue(state, v))
    elseif k == "maxLines" then
        safeCall(view, "setMaxLines", checkValue(state, v))
    elseif k == "minLines" then
        safeCall(view, "setMinLines", checkValue(state, v))
    elseif k == "singleLine" then
        safeCall(view, "setSingleLine", v == true or v == "true")
    elseif k == "backgroundResource" then
        local id = state.preview.resourceId(v, "drawable", true)
        if type(v) == "string" and v:match("^%s*%?") then
            local themed = themeValue(state, v, view.getContext())
            id = themed and themed.resourceId
        end
        safeCall(view, "setBackgroundResource", id or checkValue(state, v))
    elseif k == "backgroundDrawable" then
        safeCall(view, "setBackground", v)
    elseif k == "paddingStart" then
        view.setPaddingRelative(checkValue(state, v), view.getPaddingTop(), view.getPaddingEnd(), view.getPaddingBottom())
    elseif k == "paddingEnd" then
        view.setPaddingRelative(view.getPaddingStart(), view.getPaddingTop(), checkValue(state, v), view.getPaddingBottom())
    elseif k == "paddingTop" then
        view.setPadding(view.getPaddingLeft(), checkValue(state, v), view.getPaddingRight(), view.getPaddingBottom())
    elseif k == "paddingBottom" then
        view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(), checkValue(state, v))
    elseif k == "paddingLeft" then
        view.setPadding(checkValue(state, v), view.getPaddingTop(), view.getPaddingRight(), view.getPaddingBottom())
    elseif k == "paddingRight" then
        view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), checkValue(state, v), view.getPaddingBottom())
    elseif k == "background" then
        v = state.preview.imageValue(v, true, false, bindings)
        if type(v) == "string" then
            if v:find("^%?") then
                local themed = themeValue(state, v, view.getContext())
                if themed and themed.resourceId ~= 0 then
                    safeCall(view, "setBackgroundResource", themed.resourceId)
                elseif themed and themed.type >= TypedValue.TYPE_FIRST_COLOR_INT and themed.type <= TypedValue.TYPE_LAST_COLOR_INT then
                    safeCall(view, "setBackgroundColor", themed.data)
                end
            elseif v:find("^#") then
                safeCall(view, "setBackgroundColor", checkNumber(state, v))
            elseif v ~= "" and not v:find("^@") then
                local bitmap = loadbitmap(v)
                local drawable = v:match("%.9%.png$") and NineBitmapDrawable(bitmap) or BitmapDrawable(bitmap)
                safeCall(view, "setBackground", drawable)
            end
        elseif type(v) == "userdata" then
            safeCall(view, "setBackground", v)
        elseif type(v) == "number" then
            safeCall(view, "setBackgroundColor", v)
        end
    elseif k == "password" and (v == "true" or v == true) then
        view.setInputType(0x81)
    elseif type(k) == "string" and not (k:find("layout_")) and not (k:find("padding")) and k ~= "style" and k ~= "theme" and k ~= "styleAttr" and k ~= "styleRes" then
        --设置属性。LayoutHelper 预览优先不崩溃，未知属性尝试 setter / 原方法 / 字段后静默跳过。
        trySetProperty(state, view, k, v)
    end
end

local function construct(state, t, class)
    local styleId = state.preview.styleId
    local theme = styleId(t.theme, "theme", true)
    local styleAttr = styleId(t.styleAttr, "styleAttr", true)
    local styleRes = styleId(t.styleRes, "styleRes", true)
    local style = styleId(t.style, "style", true)
    local viewContext = theme and ContextThemeWrapper(state.context, theme) or state.context
    local view
    if styleAttr and styleRes then
        view = getViewClassConstructor(class, viewContext, nil, styleAttr, styleRes)
    end
    if not view and styleAttr then
        view = getViewClassConstructor(class, viewContext, nil, styleAttr, nil)
    end
    if not view and styleRes then
        view = getViewClassConstructor(class, viewContext, nil, nil, styleRes)
    end
    if not view and style then
        -- Old layouts can pass a style resource to their custom three-arg
        -- constructor. Keep that call distinct from production's styleRes.
        view = getViewClassConstructor(class, viewContext, nil, style, nil)
    end
    return view or class(viewContext)
end

local function layoutParams(state, t, group)
    local width = checkValue(state, t.layout_width) or -2
    local height = checkValue(state, t.layout_height) or -2
    local factory = group and group.LayoutParams
    if factory == AbsoluteLayout.LayoutParams then
        return factory(width, height, 0, 0)
    end
    local base = ViewGroup.LayoutParams(width, height)
    return factory and factory(base) or base
end

local paddingKeys = {
    padding = true, paddingLeft = true, paddingTop = true, paddingRight = true,
    paddingBottom = true, paddingStart = true, paddingEnd = true,
}

local function applyPadding(state, view, t)
    local all = t.padding or 0
    if t.paddingStart or t.paddingEnd then
        view.setPaddingRelative(checkValues(state,
            t.paddingStart or t.paddingLeft or all, t.paddingTop or all,
            t.paddingEnd or t.paddingRight or all, t.paddingBottom or all))
    elseif t.padding or t.paddingLeft or t.paddingTop or t.paddingRight or t.paddingBottom then
        view.setPadding(checkValues(state,
            t.paddingLeft or all, t.paddingTop or all, t.paddingRight or all, t.paddingBottom or all))
    end
end

local function inflate(state, source, group, path, absoluteParent)
    source, path = Preview.resolveLayout(source, path)
    if state.visiting[source] then error("loadlayout: cyclic layout table", 0) end
    state.visiting[source] = true
    local preview = state.preview
    local t = preview.copyLayout(source, true)
    local class = t[1] or source[1]
    if not class then error("loadlayout: first layout value must be a View class", 0) end

    local view = construct(state, t, class)
    preview.created(view)
    local params = layoutParams(state, t, group)
    if t.layout_margin or t.layout_marginStart or t.layout_marginEnd or t.layout_marginLeft or
        t.layout_marginTop or t.layout_marginRight or t.layout_marginBottom then
        local all = t.layout_margin or 0
        safeCall(params, "setMargins", checkValues(state,
            t.layout_marginLeft or all, t.layout_marginTop or all,
            t.layout_marginRight or all, t.layout_marginBottom or all))
    end
    if t.id ~= nil then
        local id = View.generateViewId()
        view.setId(id)
        state.ids[referenceName(t.id)] = id
        rawset(preview.env, t.id, view)
    end

    local isAdapter = luajava.instanceof(view, AdapterView)
    local isAbsolute = luajava.instanceof(view, AbsoluteLayout)
    for key, value in pairs(t) do
        local index = tonumber(key)
        if index and index > 1 and (type(value) == "table" or type(value) == "string") then
            if isAdapter then
                local template = Preview.resolveLayout(value)
                view.adapter = LuaAdapter(state.context, template)
            else
                local parentClass = type(class) == "function" and view.getClass() or class
                view.addView(inflate(state, value, parentClass, nil, isAbsolute))
            end
        elseif key ~= "id" and not paddingKeys[key] then
            local ok, err = pcall(setattribute, state, view, params, key, value)
            if not ok then
                warnUnsupportedAttribute(state, key, value, err)
            end
        end
    end
    view.setLayoutParams(params)
    applyPadding(state, view, t)
    preview.loaded(view, source, path, absoluteParent)
    state.visiting[source] = nil
    return view
end

local function loadlayout(source, root, group, importedPath)
    local preview = Preview.begin(root)
    local state = {
        context = preview.context, preview = preview, metrics = preview.metrics,
        ids = {}, pendingReferences = {}, warnedAttributes = {}, visiting = {},
    }
    local result = inflate(state, source, group, importedPath, group == AbsoluteLayout)
    for _, reference in ipairs(state.pendingReferences) do
        local id = state.ids[reference.name]
        if id then
            local ok, err = pcall(reference.setter, id)
            if not ok then warnUnsupportedAttribute(state, "id reference", reference.name, err) end
        end
    end
    state.pendingReferences = nil

    local function applyAttribute(bindings, view, key, value)
        local params = view.getLayoutParams()
        setattribute(state, view, params, key, value, bindings)
        if params then view.setLayoutParams(params) end
        view.invalidate()
    end
    return preview.publish(result, nil, applyAttribute)
end

return loadlayout
