-- Editor adapter contract tests with an explicit production-loader boundary double.
-- LayoutPreviewTest on the JVM separately executes real LuaLayout.loadDecorated;
-- neither test proves Android rendering, touch dispatch or Material theme visuals.
local assets = ASSETS or "legacy/app/src/main/assets/"
local last, loads, loadFailure = nil, 0, nil
local function view(class, call)
    local state, v = { constructor = call, children = {}, padding = { 0, 0, 0, 0 } }, { class = class }
    local overlay = {}
    state.outlines, state.layoutListeners = {}, {}
    overlay.add = function(drawable) state.outlines[drawable] = true end
    overlay.remove = function(drawable) state.outlines[drawable] = nil end
    v.getOverlay = function() return overlay end
    v.addOnLayoutChangeListener = function(listener) state.layoutListeners[listener] = true end
    v.removeOnLayoutChangeListener = function(listener) state.layoutListeners[listener] = nil end
    v.getClass = function() return class end
    v.getParent = function() return state.parent end
    v.getChildCount = function() return #state.children end
    v.getChildAt = function(i) return state.children[i + 1] end
    v.getVisibility = function() return state.Visibility or 0 end
    v.getAlpha = function() return 1 end
    v.getZ = function() return 0 end
    v.getWidth = function() return state.rect and state.rect[3] or 300 end
    v.getHeight = function() return state.rect and state.rect[4] or 300 end
    v.getGlobalVisibleRect = function(rect, origin)
        local x, y = 0, 0
        if state.rect then x, y = state.rect[1], state.rect[2] end
        rect.x1, rect.y1, rect.x2, rect.y2 = x, y, x + v.getWidth(), y + v.getHeight()
        rect.right, rect.bottom = rect.x2, rect.y2
        if origin then origin.x, origin.y = x, y end
        return true
    end
    v.setTag = function(value) state.tag = value; v.Tag = value end
    v.getTag = function() return state.tag end
    v.setMinimumHeight = function(value) state.minHeight = value end
    v.setMinimumWidth = function(value) state.minWidth = value end
    v.setMinWidth = v.setMinimumWidth
    v.getBackground = function() return state.background end
    v.setBackground = function(value) state.background = value end
    v.setLayoutParams = function(value) state.params = value end
    v.getLayoutParams = function() return state.params end
    v.getContext = function() return call[1] end
    v.setId = function(value) state.id = value end
    v.setAdapter = function(value) v.adapter = value end
    v.addView = function(child)
        assert(not child.state.parent)
        table.insert(state.children, child)
        child.state.parent = v
    end
    v.removeView = function(child)
        for i, current in ipairs(state.children) do
            if current == child then table.remove(state.children, i); child.state.parent = nil; return end
        end
    end
    v.invalidate = function() state.invalidated = true end
    v.setPadding = function(...) state.padding = { ... }; state.relativePadding = false end
    v.setPaddingRelative = function(...) state.padding = { ... }; state.relativePadding = true end
    v.customOption = function(value) state.direct = value end
    for _, property in ipairs({ "Text", "TextColor", "LayoutDirection", "Visibility", "ScaleType", "BackgroundResource" }) do
        v["set" .. property] = function(value)
            state[property] = value
            state[property .. "Calls"] = (state[property .. "Calls"] or 0) + 1
        end
    end
    v.loadUrl = function(value) state.url = value end
    v.state = state
    return v
end

local function class(name, base)
    local package = (name == "View" or name == "ViewGroup") and "android.view" or "android.widget"
    return setmetatable({ name = name, base = base, attempts = {}, getName = function() return package .. "." .. name end,
        getSimpleName = function() return name end }, { __call = function(cls, ...)
        local call = table.pack(...)
        table.insert(cls.attempts, call)
        if cls.rejectFourArgs and call.n == 4 then error("no four-argument constructor") end
        return view(cls, call)
    end })
end

local function instanceOf(instance, base)
    local cls = instance.class
    while cls do
        if cls == base then return true end
        cls = cls.base
    end
    return false
end

local function layoutParams(width, height, x, y)
    if type(width) == "table" then width, height = width.width, width.height end
    local params = { width = width, height = height, x = x, y = y, rules = {} }
    params.addRule = function(rule, id) params.rules[rule] = id or true end
    params.removeRule = function(rule) params.rules[rule] = nil end
    params.setAnchorId = function(id) params.anchor = id end
    return params
end

local View = class("View")
local ViewGroup = class("ViewGroup", View)
local AbsoluteLayout, AdapterView = class("AbsoluteLayout", ViewGroup), class("AdapterView", ViewGroup)
local RelativeLayout, TextView = class("RelativeLayout", ViewGroup), class("TextView", View)
local FrameLayout, LinearLayout = class("FrameLayout", ViewGroup), class("LinearLayout", ViewGroup)
local MarginLayoutParams = class("MarginLayoutParams")
local function marginParams(width, height)
    local params = layoutParams(width, height)
    params.class = MarginLayoutParams
    return params
end
FrameLayout.LayoutParams, LinearLayout.LayoutParams = marginParams, marginParams
ViewGroup.LayoutParams = layoutParams
RelativeLayout.LayoutParams = layoutParams
AbsoluteLayout.LayoutParams = function(width, height, x, y)
    assert(x == 0 and y == 0, "AbsoluteLayout params need a four-argument constructor")
    return layoutParams(width, height, x, y)
end

local function drawable()
    local d = {}
    for _, method in ipairs({ "setColor", "setStroke", "setGradientRadius", "setGradientType", "setBounds" }) do
        d[method] = function() end
    end
    return d
end
local loaderClass = setmetatable({}, { __call = function()
    local loader = {}
    loader.loadDecorated = function(layout, env, hooks, params)
        loads = loads + 1
        if loadFailure then error(loadFailure, 0) end
        last = { layout = layout, hooks = hooks, params = params, env = env }
        local function inflate(t, factory)
            local v = t[1](activity)
            hooks.onCreated(v, t)
            if t.id then env[t.id] = v end
            if t.tag then v.setTag(t.tag) end
            v.state.foreground, v.state.rect = t.foreground, t.fixtureRect
            if t.text ~= nil then v.setText(t.text) end
            if factory == AbsoluteLayout.LayoutParams then
                local params = factory(tonumber(t.layout_width) or -2, tonumber(t.layout_height) or -2, 0, 0)
                params.x, params.y = tonumber(t.layout_x) or 0, tonumber(t.layout_y) or 0
                v.setLayoutParams(params) -- production owns this constructor
            elseif factory == marginParams then
                v.setLayoutParams(factory(-2, -2))
            end
            -- Deliberately emulate only lifecycle, not property interpretation.
            for key, child in pairs(t) do
                if type(key) == "number" and key > 1 then
                    if type(child) == "userdata" then
                        v.addView(child)
                    elseif type(child) == "table" then
                        if instanceOf(v, AdapterView) then
                            v.adapter = { template = child }
                        else
                            v.addView(inflate(child, t[1].LayoutParams))
                        end
                    end
                end
            end
            if t.pages then for _, page in ipairs(t.pages) do inflate(page) end end
            if t.pagesWithTitle then for _, page in ipairs(t.pagesWithTitle[1]) do inflate(page) end end
            if hooks.onDiagnostic and t.fixtureDiagnostic then hooks.onDiagnostic(t, "gravity", "existing gravity diagnostic") end
            if hooks.onDiagnostic and t.text == "reject by diagnostic" then hooks.onDiagnostic(t, "text", "new text diagnostic") end
            if hooks.onDiagnostic and t.paddingLeft == "bad padding" then
                hooks.onDiagnostic(t, "paddingLeft", "invalid padding", "error")
            end
            if hooks.onDiagnostic and t.layout_marginLeft == "bad margin" then
                hooks.onDiagnostic(t, "layout_marginLeft", "invalid margin", "error")
            end
            if hooks.onLoaded then hooks.onLoaded(v, t) end
            return v
        end
        return inflate(layout, params)
    end
    return loader
end })
local identifiers = {
    ["test:style/Widget.Test"] = 42,
    ["test:style/Theme.Test"] = 43,
    ["test:attr/widgetStyle"] = 51,
    ["android:attr/widgetStyle"] = 61,
    ["test:drawable/ic_packaged"] = 71,
    ["test:drawable/onlyInApp"] = 72,
    ["android:drawable/icon"] = 73,
}
local identifierReads, fileReads = {}, {}
local files = { ["/project/res/drawable/icon.png"] = true, ["/project/res/drawable/lua_icon.lua"] = true }
local drawableExecutions, luaLoadfile = 0, loadfile
loadfile = function(path, ...)
    if path == "/project/res/drawable/lua_icon.lua" then
        local mode, env = ...
        assert(mode == "t" and env == _G)
        return function()
            drawableExecutions = drawableExecutions + 1
            return { execution = drawableExecutions }
        end
    end
    return luaLoadfile(path, ...)
end
local TypedValue = setmetatable({
    TYPE_DIMENSION = 5, TYPE_FLOAT = 4, TYPE_STRING = 3, TYPE_FIRST_INT = 16, TYPE_LAST_INT = 31,
    TYPE_FIRST_COLOR_INT = 28, TYPE_LAST_COLOR_INT = 31,
    applyDimension = function(unit, value, metrics) return value * (unit == 1 and metrics.density or 1) end,
}, { __call = function() return {} end })
local theme = { resolveAttribute = function(id, value)
    if id ~= 51 then return false end
    value.resourceId, value.type = 71, TypedValue.TYPE_STRING
    return true
end }
local resources = {
    getDisplayMetrics = function() return { density = 2 } end,
    getIdentifier = function(name, kind, package)
        local key = package .. ":" .. kind .. "/" .. name
        identifierReads[key] = (identifierReads[key] or 0) + 1
        return identifiers[key] or 0
    end,
    getDrawable = function(id) return { drawableId = id } end,
}
activity = {
    getResources = function() return resources end, getPackageName = function() return "test" end,
    getTheme = function() return theme end,
    loadImage = function(data, target) target.state.image = data end,
}
this = activity
ColorUtil = { getColorAccent = function() return 123 end }
ColorPrimary = 456
onViewTouch = function() return "select foreground" end
onAbsoluteLayoutChildViewTouch = function() return "drag and edit source coordinates" end
loadbitmap = function(path) return path end
local nextId = 0
View.INVISIBLE, View.GONE = 4, 8
View.generateViewId = function() nextId = nextId + 1; return nextId end
local classes = {
    ["com.androlua.LuaLayout"] = loaderClass,
    ["android.view.ViewGroup"] = ViewGroup,
    ["android.view.View"] = View,
    ["android.view.ViewGroup$MarginLayoutParams"] = MarginLayoutParams,
    ["android.widget.FrameLayout"] = FrameLayout,
    ["android.widget.AbsoluteLayout"] = AbsoluteLayout,
    ["android.widget.AdapterView"] = AdapterView,
    ["android.util.TypedValue"] = TypedValue,
    ["android.graphics.drawable.GradientDrawable"] = drawable,
    ["com.androlua.LuaDrawable"] = function(fn) return { callback = fn } end,
    ["com.androlua.NineBitmapDrawable"] = function(bitmap) return { bitmap = bitmap, nine = true } end,
    ["androidx.appcompat.view.ContextThemeWrapper"] = function(base, style)
        return { base = base, style = style, getTheme = base.getTheme }
    end,
    ["com.androlua.adapter.LuaAdapter"] = function(context, template) return { context = context, template = template } end,
    ["com.androlua.adapter.ArrayListAdapter"] = function(context, resource, array)
        assert(resource == 1 and array.strings, "simple list needs a Java String array, not a single String")
        return { context = context, items = array.strings }
    end,
    ["java.lang.String"] = { array = function(strings) return { strings = strings } end },
    ["android.widget.ImageView$ScaleType"] = { values = function() return {} end },
    ["java.io.File"] = function(path) return { isFile = function()
        fileReads[path] = (fileReads[path] or 0) + 1
        return files[path] == true
    end } end,
    ["android.view.MotionEvent"] = { ACTION_DOWN = 0 },
    ["java.util.IdentityHashMap"] = function()
        local map = {}
        return { get = function(key) return map[key] end, put = function(key, value) map[key] = value end,
            containsKey = function(key) return map[key] ~= nil end }
    end,
    ["android.R"] = { style = {}, attr = {}, layout = { simple_list_item_1 = 1 } },
}
luajava = {
    bindClass = function(name) return classes[name] or {} end,
    instanceof = instanceOf,
}
LayoutHelperActivity = { data = { this_project_lua_dir = "/project/", current_view = "" } }
local function preloadHelper(suffix)
    local name = "activities.layouthelper.LayoutHelperActivity$" .. suffix
    package.preload[name] = assert(loadfile(assets .. "activities/layouthelper/LayoutHelperActivity$" .. suffix .. ".lua"))
    return name
end
preloadHelper("preview")
local legacyModule = preloadHelper("legacyloadlayout")
local loadWorkspace = require(preloadHelper("loadlayout"))
local function loadPreview(source, bindings, group)
    return loadWorkspace(source, bindings, group, nil, { projectRoot = "/project" })
end
local click = function() error("project onClick must not replace editor gestures") end
local child = { TextView, id = "title", tag = "project tag", text = "hello", layout_x = "1.5dp", onClick = click, src = "images/a.png" }
local root = { AbsoluteLayout, id = "root", child }
local bindings = {}
local result, scene = loadPreview(root, bindings)
assert(loads == 1 and last.layout ~= root and last.layout[2] ~= child)
assert(last.layout[2].text == "hello" and last.layout[2].layout_x == "1.5dp", "raw attributes belong to LuaLayout")
assert(child.src == "images/a.png")
assert(last.layout[2].onClick == nil and child.onClick == click)
assert(result.getTag() == nil and bindings.title.getTag() == "project tag")
assert(scene.records[scene.byView.get(bindings.title)].source == child)
assert(scene.records[scene.byView.get(bindings.title)].sourcePath == "root/2")
assert(not bindings.title.onTouch and not result.onTouch)
assert(not bindings.title.state.minHeight and not result.state.background)
assert(last.hooks.layoutParamsFactory == nil and bindings.title.state.params.y == 0)
assert(LayoutHelperActivity.applyLayoutAttribute == nil, "edits must not use the legacy attribute interpreter")
print("PASS actual editor module delegates full layout tree and preserves mappings/gestures")

child.text = "edited"
local bindings2 = {}
local _, rebuiltScene = loadPreview(root, bindings2)
assert(loads == 2 and last.layout[2].text == "edited")
assert(bindings2.title ~= bindings.title and rebuiltScene.records[rebuiltScene.byView.get(bindings2.title)].source == child)
child.text = nil
loadPreview(root, {})
assert(last.layout[2].text == nil, "removed attributes must not linger in the runtime copy")
print("PASS reinflation keeps source identity and rebinds selection after edit/removal")

package.loaded.preview_import = { TextView, id = "imported" }
local importBindings = {}
local _, importScene = loadPreview({ ViewGroup, "preview_import" }, importBindings)
assert(importBindings.imported.getTag() == nil)
assert(importBindings.imported.onTouch ~= onViewTouch, "import roots stay read-only")
assert(not importScene.records[importScene.byView.get(importBindings.imported)].sourcePath)
local style = { textSize = "17sp", textColor = "#123456" }
local styled = { TextView, style = style, textSize = "19sp" }
loadPreview(styled, {})
assert(last.layout.textSize == "19sp" and last.layout.textColor == "#123456" and last.layout.style == nil)
assert(getmetatable(styled) == nil and styled.textColor == nil, "preview may not mutate source style metadata")
local themed = { TextView, styleRes = "@style/Widget.Test", src = "@drawable/icon" }
loadPreview(themed, {})
assert(last.layout.styleRes == 42)
assert(themed.styleRes == "@style/Widget.Test" and themed.src == "@drawable/icon")
loadPreview({ TextView, style = " R.attr.widgetStyle ", theme = "@style/Theme.Test", styleAttr = "android.R.attr.widgetStyle" }, {})
assert(last.layout.style == "?attr/widgetStyle" and last.layout.theme == 43 and last.layout.styleAttr == 61)
loadPreview({ TextView, style = "?android:attr/widgetStyle", background = "@android:drawable/icon" }, {})
assert(last.layout.style == "?android:attr/widgetStyle")
loadPreview({ TextView, backgroundResource = "@android:drawable/onlyInApp", src = "@drawable/packaged" }, {})
assert(last.layout.backgroundResource == "@android:drawable/onlyInApp" and last.layout.src == "@drawable/packaged")
print("PASS imported roots, table styles and project resources retain editor compatibility")

local page = { TextView, id = "page" }
local pageBindings = {}
loadPreview({ ViewGroup, pages = { page }, pagesWithTitle = { { page }, { "Title" } } }, pageBindings)
assert(pageBindings.page.getTag() == nil and last.layout.pages[1] ~= page)
local cyclic = { ViewGroup }
cyclic[2] = cyclic
assert(not pcall(loadPreview, cyclic, {}))
print("PASS pager tables are decorated and cyclic source fails without rewriting source")

local sharedView = TextView(activity)
-- The Android bridge represents an already-created View as userdata; temporarily
-- model that boundary without needing an attached ViewPager in the test runner.
local luaType = type
type = function(value) return value == sharedView and "userdata" or luaType(value) end
local duplicateOK, duplicateError = pcall(loadPreview, { ViewGroup, pages = { sharedView, sharedView } }, {})
type = luaType
assert(not duplicateOK and tostring(duplicateError):find("重复", 1, true))

local inherited = { text = "from metatable" }
local loadedStyle = { layout_width = 22, padding = 3, text = "from module" }
local styleLoads = 0
package.preload.preview_style = function()
    styleLoads = styleLoads + 1
    return loadedStyle
end
local wide = { ViewGroup }
for index = 2, 25 do
    wide[index] = setmetatable({ TextView, src = "@drawable/lua_icon", style = "preview_style" }, { __index = inherited })
end
loadPreview(wide, {})
assert(styleLoads == 1 and last.layout[2].text == "from module")
assert(rawget(wide[2], "text") == nil and wide[2].style == "preview_style" and wide[2].src == "@drawable/lua_icon")
loadPreview({ TextView }, {}, AbsoluteLayout)
assert(last.params == AbsoluteLayout.LayoutParams)
print("PASS modern preview has independent style preparation and preserves supplied parent parameters")

local scaleType = { enum = "fitCenter" }
local legacyChild = setmetatable({
    TextView, style = "preview_style", id = "legacyChild", text = "explicit", tag = "project tag",
    layout_x = "1.5dp", layout_y = 4, paddingStart = 5, paddingRight = 7, minWidth = "20dp",
    layoutDirection = "inherit", visibility = "gone", onTouch = click, onClick = click,
    src = "images/project.png", background = "layout/edge.9.png", scaleType = scaleType,
    url = "https://example.test/preview", customOption = "14",
}, { __index = inherited })
local legacyLayout = { AbsoluteLayout, legacyChild }
local loadLegacy = require(legacyModule)
local beforeLegacy = loads
local legacyBindings = {}
local legacyRoot = loadLegacy(legacyLayout, legacyBindings)
local lv = legacyBindings.legacyChild
assert(loads == beforeLegacy and legacyRoot.state.children[1] == lv)
assert(lv.getTag() == legacyChild and legacyRoot.getTag() == legacyLayout and lv.onTouch == onAbsoluteLayoutChildViewTouch)
assert(lv.state.params.width == 22 and lv.state.params.x == 3 and lv.state.params.y == 4)
assert(lv.state.Text == "explicit" and lv.state.TextCalls == 1 and lv.state.minWidth == 40)
assert(lv.state.relativePadding and lv.state.padding[1] == 5 and lv.state.padding[3] == 7)
assert(lv.state.LayoutDirection == 2 and lv.state.Visibility == 8)
assert(lv.state.image == "/project/images/project.png" and lv.state.background.nine)
assert(lv.state.background.bitmap == "/project/layout/edge.9.png" and lv.state.url == legacyChild.url)
assert(lv.state.direct == 14 and lv.state.ScaleType == scaleType)
assert(getmetatable(legacyChild).__index == inherited and rawget(legacyChild, "padding") == nil)
LayoutHelperActivity.applyLayoutAttribute(legacyBindings, lv, "text", "edited by the editor")
assert(lv.state.Text == "edited by the editor" and lv.state.invalidated and legacyChild.text == "explicit")
local directStyle = { padding = 6, id = "notAChildId", [2] = { TextView, id = "notAChild" } }
local directBindings = {}
local directStyled = loadLegacy({ TextView, style = directStyle }, directBindings)
assert(directStyled.state.padding[1] == 6 and not directBindings.notAChildId and not directBindings.notAChild)
assert(#directStyled.state.children == 0 and directStyle[2].id == "notAChild")
local themedBackground = loadLegacy({ TextView, background = "?test:attr/widgetStyle" }, {})
assert(themedBackground.state.BackgroundResource == 71, "resolve the theme's drawable, not the attr ID")
local explicitGroup = loadLegacy({ TextView, layout_x = "2dp" }, {}, AbsoluteLayout, "caller_supplied_import")
assert(explicitGroup.getTag() == nil and explicitGroup.state.params.x == 4 and explicitGroup.state.params.y == 0)
print("PASS direct legacy require retains old methods, AbsoluteLayout, resources and in-place attribute entry point")

local Custom = class("WidgetWithThreeArgConstructor")
Custom.rejectFourArgs = true
local legacyThemed = loadLegacy({
    Custom, theme = "@style/Theme.Test", styleAttr = "?android:attr/widgetStyle", styleRes = "@style/Widget.Test",
}, {})
assert(Custom.attempts[1].n == 4 and Custom.attempts[1][3] == 61 and Custom.attempts[1][4] == 42)
assert(legacyThemed.state.constructor.n == 3 and legacyThemed.state.constructor[3] == 61)
assert(legacyThemed.state.constructor[1].base == activity and legacyThemed.state.constructor[1].style == 43)
local legacyStyle = loadLegacy({ Custom, style = "@style/Widget.Test" }, {})
assert(legacyStyle.state.constructor.n == 3 and legacyStyle.state.constructor[3] == 42)
print("PASS legacy distinguishes theme wrapping, explicit styles and historical three-arg style")

local firstChild = { TextView, id = "first", layout_below = "@id/target", layout_anchor = "target" }
local legacyImported = { RelativeLayout, firstChild, { TextView, id = "target" }, tag = "should stay read-only" }
local importLoads = 0
package.preload.legacy_scene = function()
    importLoads = importLoads + 1
    return legacyImported
end
local firstBindings = {}
local imported = loadLegacy("legacy_scene", firstBindings)
assert(importLoads == 1 and imported.getTag() == nil and imported.onTouch ~= onViewTouch)
assert(imported.onTouch({}, { getAction = function() return 0 end }) == true)
assert(firstBindings.first.getTag() == firstChild and firstBindings.first.state.params.rules[3] == firstBindings.target.state.id)
assert(firstBindings.first.state.params.anchor == firstBindings.target.state.id)
LayoutHelperActivity.data.current_view = firstBindings.first
legacyImported[3] = nil
local nextBindings = {}
loadLegacy("legacy_scene", nextBindings)
assert(importLoads == 1 and nextBindings.target == nil and nextBindings.first.state.params.rules[3] == nil)
assert(nextBindings.first.state.params.anchor == nil and nextBindings.first.state.id ~= firstBindings.first.state.id)
assert(LayoutHelperActivity.data.current_view == nextBindings.first and loads == beforeLegacy)
local row = { TextView, id = "row", onClick = click }
package.loaded.preview_row = row
local rowBindings = {}
local legacyList = loadLegacy({ AdapterView, "preview_row" }, rowBindings)
assert(legacyList.adapter.template == row and rowBindings.row == nil and #legacyList.state.children == 0)
assert(row.onClick == click, "legacy keeps the adapter's original template contract")
local simpleItems = { "first", "second" }
local simpleList = loadLegacy({ AdapterView, items = simpleItems }, {})
assert(simpleList.adapter.items == simpleItems and simpleList.adapter.context == activity)
print("PASS legacy imported layouts, forward IDs, deleted anchors, cursor and AdapterView still work")

local legacySetter = LayoutHelperActivity.applyLayoutAttribute
local previousView = LayoutHelperActivity.data.current_view
local previousBindings = LayoutHelperActivity.data.previewBindings
loadFailure = "production failure"
local ok, err = pcall(loadPreview, { TextView }, {})
assert(not ok and err == loadFailure and LayoutHelperActivity.data.current_view == previousView)
assert(LayoutHelperActivity.applyLayoutAttribute == legacySetter and LayoutHelperActivity.data.previewBindings == previousBindings)
loadFailure = nil
local modernRows = {}
local modernList = loadPreview({ AdapterView, "preview_row" }, modernRows)
assert(modernList.adapter.template ~= row and modernList.adapter.template.id == row.id)
assert(modernRows.row == nil and row.onClick == click and LayoutHelperActivity.applyLayoutAttribute == legacySetter)
print("PASS no automatic legacy fallback or incomplete preview publication")

local shown, parameterInput, displayed
classes["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = function()
    local dialog = {}
    dialog.setTitle = function() return dialog end
    dialog.setView = function() return dialog end
    dialog.setMessage = function(message) dialog.message = message; return dialog end
    dialog.setPositiveButton = function(_, action) dialog.confirm = action; return dialog end
    dialog.setNeutralButton = function(_, action) dialog.remove = action; return dialog end
    dialog.setNegativeButton = function() return dialog end
    dialog.show = function() shown = dialog; return dialog end
    return dialog
end
classes["com.androlua.adapter.ArrayExpandableListAdapter"] = function() return { add = function() end } end
luajava.newInstance = function() return { setAdapter = function() end } end
activity.setContentView = function(nextView) displayed = nextView end
_G["import"] = function() end
android = { R = { string = { ok = "ok", cancel = "cancel" } } }
old_res = {
    string = setmetatable({}, { __index = function(_, key) return key end }),
    layout = { dialog_parameterinput = {} },
}
loadlayout = function(_, dialogBindings)
    local input = { setHint = function() end }
    input.setText = function(text) input.text = text end
    dialogBindings.parameter = input
    parameterInput = input
    return {}
end
local events = require(preloadHelper("3"))
local function editSrc(text)
    events.src()
    if text then
        parameterInput.text = text
        shown.confirm()
    else
        shown.remove()
    end
end

local edited = { TextView, src = "images/old.png" }
LayoutHelperActivity.data.current_layout_table = edited
activity.setContentView(loadLegacy(edited, {}))
local editedView = displayed
editSrc("images/new.png")
assert(displayed == editedView and editedView.state.image == "/project/images/new.png" and edited.src == "images/new.png")
editSrc()
assert(rawget(edited, "src") == nil and displayed ~= editedView and LayoutHelperActivity.data.current_view == displayed)
assert(displayed.getTag() == edited and displayed.state.image == nil, "legacy removal also restores constructor defaults")
local beforePadding = displayed
events.padding()
parameterInput.text = "5"
shown.confirm()
assert(displayed ~= beforePadding and displayed.state.padding[1] == 5 and edited.padding == "5")

local rollback = setmetatable({ TextView }, { __index = { src = "inherited.png" } })
LayoutHelperActivity.data.current_layout_table = rollback
activity.setContentView(loadLegacy(rollback, {}))
local rollbackView = displayed
-- Exercise a failed rebuild in the real remaining legacy path.
rollback[2] = "missing_layout_for_regression"
rollback.src = "explicit.png"
editSrc()
assert(shown.message and rawget(rollback, "src") == "explicit.png" and displayed == rollbackView)
rollback[2] = nil
local nativeSetter = LayoutHelperActivity.applyLayoutAttribute
LayoutHelperActivity.applyLayoutAttribute = function() error("editor test apply error") end
rollback.src = nil
editSrc("images/will-not-save.png")
assert(shown.message and rawget(rollback, "src") == nil and rollback.src == "inherited.png")
LayoutHelperActivity.applyLayoutAttribute = nativeSetter
assert(LayoutHelperActivity.data.current_view == rollbackView)
print("PASS edit dialog uses live legacy setter, reinflates removals and restores exact source fields on failure")

-- Workspace adapter tests: use an independent source editor double and the real session.
local Title, Group = TextView, LinearLayout
local WorkspaceLabel = class("WorkspaceLabel", TextView)
_G.TextView, _G.LinearLayout, _G.WorkspaceLabel = Title, Group, WorkspaceLabel
local MotionEvent = classes["android.view.MotionEvent"]
MotionEvent.ACTION_UP, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL = 1, 2, 3
MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP = 5, 6
local function motion(action, x, y, time)
    return {
        getActionMasked = function() return action end,
        getX = function() return x end, getY = function() return y end,
        getEventTime = function() return time end, setAction = function(value) action = value end,
        recycle = function() end,
    }
end
MotionEvent.obtain = function(event)
    return motion(event.getActionMasked(), event.getX(), event.getY(), event.getEventTime())
end
local forwarded = {}
FrameLayout.override = function(hooks)
    local frame = { interceptor = hooks }
    return setmetatable(frame, { __call = function(_, context)
        local canvas = FrameLayout(context)
        canvas.addOnAttachStateChangeListener = function(listener) canvas.attachListener = listener end
        local function forward(nextEvent)
            forwarded[#forwarded + 1] = nextEvent.getActionMasked()
            return false
        end
        canvas.dispatchTouchEvent = function(event)
            if frame.interceptor then return frame.interceptor.hooks.dispatchTouchEvent(forward, event) end
            return forward(event)
        end
        return canvas
    end })
end
classes["com.androlua.LuaEnhancer"] = { setInterceptor = function(frame, callback)
    assert(callback == nil or callback.hooks, "setInterceptor requires an instance, not the generated class")
    frame.interceptor = callback
end }
classes["com.androlua.LuaMethodInterceptor"] = setmetatable({ new = function(hooks) return { hooks = hooks } end },
    { __call = function() return { generatedClass = true } end })
classes["android.graphics.Rect"] = function()
    local rect = {}
    rect.contains = function(x, y) return x >= rect.x1 and y >= rect.y1 and x < rect.x2 and y < rect.y2 end
    return rect
end
classes["android.graphics.Point"] = function() return {} end
classes["android.view.ViewConfiguration"] = { get = function() return { getScaledTouchSlop = function() return 5 end } end }
luajava.createProxy = function(_, implementation) return implementation end

local textAttribute = { name = "text", type = "text" }
local sizeAttribute = { name = "layout_width", type = "size", bareNumberUnit = "px" }
local weightAttribute = { name = "layout_weight", type = "number", parents = { "LinearLayout" } }
local colorAttribute = { name = "textColor", type = "color", aliases = { "TextColor" } }
local enableAttribute = { name = "enabled", type = "boolean" }
local orientationAttribute = { name = "orientation", type = "enum", enums = { "horizontal", "vertical" } }
local described = {}
classes["com.nekolaska.layout.LayoutTools"] = {
    describe = function(widget, parent)
        described[widget] = parent
        if widget == "android.widget.TextView" then
            return { knownWidget = true, knownParent = parent == "android.widget.LinearLayout",
                attributes = { textAttribute, sizeAttribute, colorAttribute, enableAttribute, weightAttribute,
                    { name = "paddingLeft", type = "dimension" }, { name = "paddingTop", type = "dimension" },
                    { name = "layout_marginLeft", type = "dimension" }, { name = "layout_marginTop", type = "dimension" },
                } }
        end
        if widget == "android.widget.WorkspaceLabel" then return { knownWidget = false } end
        return { knownWidget = true, knownParent = true, attributes = { sizeAttribute, orientationAttribute } }
    end,
}
local path = "/project/workspace.lua"
local storedText = [=[local values = require "workspace_values"
workspaceExecutions = workspaceExecutions + 1
assert(debug.getinfo(1, "S").source == "@/project/workspace.lua")
return { LinearLayout, orientation = "vertical", tag = "root's tag",
    { LinearLayout,
        [3] = { TextView, text = 'original', style = { text = "inherited" }, tag = "child's tag",
            foreground = "project foreground", enabled = false, layout_width = "wrap", TextColor = "#123456",
            paddingLeft = "bad padding", paddingTop = "4dp", layout_marginLeft = "bad margin", layout_marginTop = "4dp",
            fixtureRect = { 10, 10, 80, 40 }, onClick = values.click, onTouch = values.click, onLongClick = values.click },
        [5] = "workspace_import",
        [7] = { TextView, text = res.string.workspace_title, fixtureRect = { 10, 50, 80, 40 } },
    },
    { TextView, id = "duplicate", fixtureRect = { 120, 50, 80, 40 } },
    { TextView, id = "duplicate", fixtureRect = { 120, 90, 80, 40 } },
    { WorkspaceLabel, fixtureRect = { 220, 200, 40, 40 } },
} -- preserved comment
]=]
workspaceExecutions = 0
res = { string = setmetatable({ workspace_title = "project resources" }, { __index = function(_, key) return key end }) }
package.preload.workspace_values = function()
    return { click = click }
end
local workspaceImport = { Title, id = "importedWorkspace", tag = "import tag", fixtureRect = { 120, 10, 80, 40 },
    onLongClick = click }
package.loaded.workspace_import = workspaceImport
local function literal(value) return { editable = true, kind = type(value), value = value } end
local function staticNode(name, fields) return { className = name, fields = fields or {} } end
local inspected = {
    root = staticNode("LinearLayout", { orientation = literal("vertical") }),
    ["root/2"] = staticNode("LinearLayout"),
    ["root/2/3"] = staticNode("TextView", { text = literal("original"), enabled = literal(false),
        layout_width = literal("wrap"), TextColor = literal("#123456"), paddingLeft = literal("bad padding"),
        paddingTop = literal("4dp"), layout_marginLeft = literal("bad margin"), layout_marginTop = literal("4dp") }),
    ["root/2/7"] = staticNode("TextView", { text = { editable = false, kind = "expression", stringResource = "workspace_title" } }),
    ["root/3"] = { className = "Button", fields = {}, line = 12 }, -- intentionally mismatched runtime class
    ["root/4"] = staticNode("TextView"),
    ["root/5"] = { className = "WorkspaceLabel", fields = {}, line = 14 },
}
local observeCalls, patches = 0, 0
package.loaded.json = { decode = function(payload)
    assert(payload == "serialized observation")
    return { kind = "file", version = "observed version", text = storedText }
end }
luajava.kotlinObject = function(name)
    if name == "com.nekolaska.io.FileMutationEngine" then
        return { observe = function(filename)
            assert(filename == path)
            observeCalls = observeCalls + 1
            return "serialized observation"
        end }
    end
    assert(name == "com.nekolaska.layout.LayoutEditorSource")
    return {
        inspect = function(text)
            if not text:find("return { LinearLayout", 1, true) then return { ok = false, error = "dynamic root" } end
            local nodes = {}
            for address, node in pairs(inspected) do nodes[address] = node end
            local target = {}
            for key in pairs(inspected["root/2/3"].fields) do
                local value = assert(text:match("[ ,]" .. key .. " = ([^,]+)"), key)
                target[key] = literal(assert(load("return " .. value))())
            end
            nodes["root/2/3"] = staticNode("TextView", target)
            return { ok = true, nodes = nodes }
        end,
        edit = function(text, node, key, value)
            assert(node == "root/2/3", node)
            patches = patches + 1
            if value == "reject patch" then return { ok = false, error = "unsafe patch" } end
            local prefix, before = "(" .. key .. " = )", "[^,]+"
            local encoded = type(value) == "string" and string.format("%q", value) or tostring(value)
            local candidate, count = text:gsub(prefix .. before, function(start) return start .. encoded end, 1)
            assert(count == 1)
            return { ok = true, text = candidate }
        end,
    }
end
local ordinaryLoadfile = loadfile
loadfile = function(name, ...)
    assert(name ~= path, "workspace must run the observed bytes instead of reading the file again")
    return ordinaryLoadfile(name, ...)
end
local Session = assert(loadfile(assets .. "activities/layouthelper/LayoutEditSession.lua"))()
loadFailure = nil
local legacySelection = LayoutHelperActivity.data.current_view
local workspace
do
    local before = loads
    local prepared = assert(Session.prepare(path))
    assert(prepared.nodes.root and workspaceExecutions == 0 and loads == before)
    local blocked, decision = Session.open(prepared, false)
    assert(not blocked and decision == "confirm_preview" and workspaceExecutions == 0 and loads == before)
    workspace = assert(Session.open(prepared, true))
end
local canvas = workspace.getView()
canvas.attachListener.onViewAttachedToWindow()
local function rootView() return canvas.getChildAt(0) end
local function locate(id)
    for _, node in ipairs(workspace.state().nodes) do if node.id == id then return node end end
end
local function property(name)
    for _, item in ipairs(workspace.state().properties) do if item.name == name then return item end end
end
local function touch(action, x, y, time) return canvas.dispatchTouchEvent(motion(action, x, y, time)) end
local function tap(x, y)
    touch(MotionEvent.ACTION_DOWN, x, y, 0)
    touch(MotionEvent.ACTION_UP, x, y, 30)
end
local firstRoot, firstTitle = rootView(), last.env.importedWorkspace.getParent().getChildAt(0)
assert(firstTitle.state.Text == "original" and firstTitle.getTag() == "child's tag")
assert(not firstTitle.state.minHeight and not firstTitle.state.background and firstTitle.state.foreground == "project foreground")
assert(firstRoot.getTag() == "root's tag" and not firstRoot.state.background and not next(firstRoot.state.outlines))
assert(last.layout[2][3].onClick == nil and last.layout[2][3].onTouch == nil and last.layout[2][3].onLongClick == nil)
assert(last.layout[2][5].onLongClick == nil and workspaceImport.onLongClick == click and workspaceImport.tag == "import tag")
assert(workspace.state().selected.path == "root" and not workspace.state().editing and workspace.state().canEdit)
assert(not locate("importedWorkspace").editable and not locate("duplicate").editable)
assert(LayoutHelperActivity.data.current_view == legacySelection and workspaceExecutions == 1 and observeCalls == 1)
assert(described["android.widget.TextView"] == "android.widget.LinearLayout")
print("PASS workspace uses one observed UTF-8 chunk, production inflation, real hierarchy and original tags/styles")

local beforeSelection = loads
local selectedByTouch = {}
workspace.setOnSelectionChanged(function(node) selectedByTouch[#selectedByTouch + 1] = node end)
tap(20, 20)
assert(workspace.state().selected.path == "root" and #selectedByTouch == 0)
assert(workspace.startEditing() and next(firstRoot.state.outlines))
assert(workspace.state().selected.path == "root" and rootView() == firstRoot and loads == beforeSelection)
local requested
workspace.setCanvasActions(function(path) requested = path end)
tap(20, 20)
assert(requested == "root/2/3" and workspace.state().selected.path == "root" and #selectedByTouch == 0,
    "canvas taps must leave selection to the host when it guards pending input")
workspace.setCanvasActions()
tap(20, 20)
assert(workspace.state().selected.path == "root/2/3" and #selectedByTouch == 1 and selectedByTouch[1] == "root/2/3")
assert(not next(firstRoot.state.outlines) and next(firstTitle.state.outlines) and forwarded[#forwarded] == MotionEvent.ACTION_CANCEL)
assert(workspace.select("root/2/3") and loads == beforeSelection and not workspace.state().dirty)
touch(MotionEvent.ACTION_DOWN, 140, 20, 0)
touch(MotionEvent.ACTION_MOVE, 170, 20, 10)
touch(MotionEvent.ACTION_UP, 140, 20, 20)
assert(workspace.state().selected.path == "root/2/3" and #selectedByTouch == 1 and forwarded[#forwarded] == MotionEvent.ACTION_UP)
touch(MotionEvent.ACTION_DOWN, 140, 20, 0)
touch(MotionEvent.ACTION_CANCEL, 140, 20, 10)
touch(MotionEvent.ACTION_UP, 140, 20, 20)
touch(MotionEvent.ACTION_DOWN, 140, 20, 0)
touch(MotionEvent.ACTION_UP, 140, 20, 300)
touch(MotionEvent.ACTION_DOWN, 140, 20, 0)
canvas.attachListener.onViewDetachedFromWindow()
canvas.attachListener.onViewAttachedToWindow()
touch(MotionEvent.ACTION_UP, 140, 20, 30)
assert(#selectedByTouch == 1)
tap(140, 20)
assert(#selectedByTouch == 2 and not workspace.state().selected.editable and not workspace.change("text", "no"))
assert(workspace.state().note == "layout_helper_read_only_import" and not workspace.state().selected.line)
assert(workspace.select("root/2/7") and property("text").value == "project resources" and not property("text").enabled)
assert(property("text").readOnly == "layout_helper_read_only_expression")
do
    local key, displayed, version = workspace.stringResource("text")
    assert(property("text").stringResource == "workspace_title" and key == "workspace_title")
    assert(displayed == "project resources" and version == "observed version")
end
local resetExpression, expressionReason = workspace.reset("text")
assert(not resetExpression and expressionReason == property("text").readOnly)
assert(workspace.select("root/3") and workspace.state().note == "layout_helper_read_only_node" and not workspace.state().selected.line)
assert(workspace.select("root/4") and workspace.state().note == "layout_helper_read_only_duplicate_id")
assert(workspace.select("root/5") and workspace.state().note == "layout_helper_read_only_custom" and workspace.state().selected.line == 14)
assert(workspace.select("root/2/3") and workspace.state().selected.editable and property("text").enabled)
assert(property("enabled").value == false and property("layout_width").unit == "px")
print("PASS canvas taps select nested id-less and read-only nodes, without selecting on scroll/long press/cancel")

assert(not workspace.change("layout_width", "0x10dp") and not workspace.change("layout_width", "2em")
    and not workspace.change("layout_width", "-3") and patches == 0 and rootView() == firstRoot)
assert(workspace.change("layout_width", "match_parent"))
assert(workspace.change("textColor", "#88cc44"))
assert(workspace.change("enabled", true))
assert(last.hooks.onDiagnostic and rootView() ~= firstRoot and workspace.getView() == canvas and canvas.getChildCount() == 1)
assert(workspace.getReview().changes[2].name == "TextColor" and workspace.getReview().changes[3].before == "false")
assert(workspace.undo() and property("enabled").value == false and workspace.state().canRedo)
assert(workspace.undo() and workspace.undo() and not workspace.state().dirty and workspace.getReview().text == storedText)
assert(workspace.redo() and workspace.getReview().changes[1].after == "match_parent")
assert(workspace.change("text", "edited") and not workspace.state().canRedo)
assert(workspace.change("layout_width", "wrap") and #workspace.getReview().changes == 1)
assert(workspace.getReview().text:find('layout_width = "wrap"', 1, true))
assert(workspace.reset("text") and last.layout[2][3].text == "inherited" and property("text").value == "inherited")
assert(workspace.getReview().changes[1].after == "默认" and workspace.getReview().version == "observed version")
assert(workspace.undo() and last.layout[2][3].text == "edited" and workspace.redo() and last.layout[2][3].text == "inherited")
assert(workspace.change("text", "original") and not workspace.state().dirty and #workspace.getReview().changes == 0
    and workspace.getReview().text == storedText)
print("PASS restricted property validation, literal aliases, effective review, default reset, Undo and Redo")

local published, reviewBefore = rootView(), workspace.getReview().text
local failed, reason = workspace.change("text", "reject patch")
assert(not failed and reason:find("unsafe patch", 1, true))
loadFailure = "workspace loader failure"
failed, reason = workspace.change("text", "reject preview")
assert(not failed and reason:find("workspace loader failure", 1, true))
assert(not workspace.undo() and workspace.state().canUndo and not workspace.state().canRedo)
assert(workspace.getReview().text == reviewBefore and workspace.state().selected.path == "root/2/3" and rootView() == published)
loadFailure = nil
do
    local before, selections = loads, #selectedByTouch
    local picked = last.env.importedWorkspace.getParent().getChildAt(0)
    assert(next(picked.state.outlines))
    assert(workspace.setEditing(false) and not next(picked.state.outlines))
    tap(140, 20)
    assert(#selectedByTouch == selections and forwarded[#forwarded] == MotionEvent.ACTION_UP)
    assert(not workspace.change("text", "preview only"))
    assert(workspace.setEditing(true) and next(picked.state.outlines) and workspace.state().selected.path == "root/2/3")
    assert(workspace.setEditing(false) and rootView() == published and loads == before)
end
assert(workspaceExecutions == 1 and observeCalls == 1 and LayoutHelperActivity.data.current_view == legacySelection)
local originalText = storedText
storedText = "workspaceExecutions = workspaceExecutions + 1; return 'workspace_import'"
local dynamic = assert(Session.prepare(path))
assert(dynamic.notice == "layout_helper_read_only_node" and workspaceExecutions == 1)
local blocked, decision = Session.open(dynamic)
assert(not blocked and decision == "confirm_preview" and workspaceExecutions == 1)
local importedSession = assert(Session.open(dynamic, true))
assert(importedSession.state().note == "layout_helper_read_only_import" and not importedSession.state().canEdit)
assert(not importedSession.startEditing() and not importedSession.state().editing)
assert(importedSession.setEditing(true) and importedSession.state().editing)
assert(not importedSession.change("text", "must stay read-only"))
assert(importedSession.getView().getChildAt(0).getTag() == "import tag")
assert(workspace.getReview().text == reviewBefore and workspaceExecutions == 2 and observeCalls == 2)
print("PASS failed candidates preserve the prior source, selection and canvas; sessions never publish legacy globals")

storedText = "workspaceExecutions = workspaceExecutions + 1; return nil"
local nonLayout = assert(Session.prepare(path))
assert(not nonLayout.nodes and not Session.open(nonLayout) and workspaceExecutions == 2)
print("PASS both known layouts and dynamic scripts need explicit confirmation to execute the observed chunk")

storedText = originalText
assert(workspace.setEditing(true) and workspace.select("root/2/3"))
assert(workspace.change("text", "draft title") and workspace.change("enabled", true) and workspace.undo())
local draft = workspace.getDraft()
assert(draft.dirty and draft.version == "observed version" and draft.cursor < #draft.history)
local recovered = assert(Session.open(path, true))
local original = recovered.getReview().text
draft.version = "newer source"
local restored, conflict = recovered.restoreDraft(draft)
assert(not restored and conflict == "source_changed" and recovered.getReview().text == original)
draft.version = "observed version"
local exact = draft.text
draft.text = "return 'not the approved source'"
assert(recovered.restoreDraft(draft))
assert(recovered.state().editing and recovered.state().selected.path == "root/2/3" and recovered.getReview().text == exact)
assert(recovered.state().canUndo and recovered.state().canRedo)
assert(recovered.redo() and recovered.getReview().changes[2].after == "true")
assert(recovered.undo() and recovered.getReview().text == exact)
do
    assert(recovered.select("root/2/7") and recovered.setEditing(false))
    local savedPreview = recovered.getDraft()
    local reopened = assert(Session.open(path, true))
    assert(reopened.restoreDraft(savedPreview) and not reopened.state().editing)
    assert(reopened.state().selected.path == "root/2/7" and reopened.getReview().text == exact)
end
print("PASS a recreated workspace restores typed edit values and nearby history only against the same source version")

do
    local fresh = assert(Session.open(path, true))
    local initialCanvas = fresh.getView()
    local initialRoot = initialCanvas.getChildAt(0)
    local beforeLoads, beforeRuns = loads, workspaceExecutions
    local function rejectInput()
        assert(initialCanvas.getChildAt(0) ~= initialRoot and fresh.state().selected.path == "root/2/3")
        assert(fresh.getReview().text == originalText and #fresh.getReview().changes == 0)
        assert(fresh.select("root/2/7"))
        return false
    end
    local accepted, detail, rollbackFailed = fresh.restoreDraft(draft, rejectInput)
    assert(not accepted and detail == "draft_ui_unavailable" and not rollbackFailed)
    local state = fresh.state()
    assert(not state.editing and not state.dirty and not state.canUndo and not state.canRedo and state.selected.path == "root")
    assert(initialCanvas.getChildAt(0) == initialRoot and initialCanvas.getChildCount() == 1)
    assert(loads == beforeLoads + 1 and workspaceExecutions == beforeRuns, "rollback must reuse the first canvas generation")

    local addView = initialCanvas.addView
    initialCanvas.addView = function(child)
        assert(child ~= initialRoot, "cannot reattach initial layout")
        addView(child)
    end
    accepted, detail, rollbackFailed = fresh.restoreDraft(draft, rejectInput)
    assert(not accepted and detail == "draft_ui_unavailable" and rollbackFailed)
    assert(fresh.getReview().text == originalText and #fresh.getReview().changes == 0 and workspaceExecutions == beforeRuns)
end
print("PASS a rejected field never enters source history, even when reattaching the original canvas fails")

do
    local spacing = assert(Session.open(path, true))
    assert(spacing.setEditing(true) and spacing.select("root/2/3"))
    assert(spacing.change("text", "spacing problems do not block text"))
    local sourceBefore, rootBefore = spacing.getReview().text, spacing.getView().getChildAt(0)
    local paddingChanged, paddingError = spacing.change("paddingTop", "8dp")
    local marginChanged, marginError = spacing.change("layout_marginTop", "8dp")
    assert(not paddingChanged and paddingError == "invalid padding" and not marginChanged and marginError == "invalid margin")
    assert(spacing.getReview().text == sourceBefore and spacing.getView().getChildAt(0) == rootBefore)
    assert(spacing.change("paddingLeft", "6dp") and spacing.change("paddingTop", "8dp"),
        "an invalid margin must not block edits to a repaired padding group")
    assert(spacing.change("layout_marginLeft", "6dp") and spacing.change("layout_marginTop", "8dp"))
end
print("PASS failed padding and margin groups block only edits to their own group until repaired")

local document = require("activities.layouthelper.LayoutDocument").new({
    version = "baseline", text = "text='old'", editor = { edit = function(text, _, _, value)
        local delimiter = text:match("text=([\"'])") or '"'
        return { ok = true, text = "text=" .. (value and (delimiter .. value .. delimiter) or "nil") }
    end },
})
document.current().diagnostics = { baseline = 1 }
document.push(document.candidate({ { kind = "property", path = "root", key = "text", before = "old" } }))
document.push(document.candidate({ { kind = "property", path = "root", key = "text", after = "new" } }))
local saved = document.getDraft()
local restored, index = document.prepareDraft(saved)
assert(saved.text == "text='new'" and document.resolve(restored[index]).text == saved.text)
assert(restored[1].diagnostics.baseline == 1)
print("PASS merged attribute changes and restored history use the same source bytes and diagnostics")

classes["android.widget.TextView"] = Title
local material = class("MaterialTextView", TextView)
material.getName = function() return "com.google.android.material.textview.MaterialTextView" end
_G.Label, _G.AbsoluteLayout = material, AbsoluteLayout
package.loaded["app.screen"] = { wrap = function(content)
    return { LinearLayout, { TextView, id = "synthetic_toolbar" }, content }
end }
local wrappedSource = [[local Screen = require "app.screen"
return Screen.wrap({ LinearLayout, fixtureDiagnostic = true,
    { Label, text = "before", fixtureRect = { 10, 10, 80, 40 } }
})]]
local addedSource = wrappedSource:gsub("\n%}%)", ", {TextView, layout_width = 'wrap', layout_height = 'wrap'}\n})")
local movedSource = [[local Screen = require "app.screen"
return Screen.wrap({ LinearLayout, fixtureDiagnostic = true,
    {TextView, layout_width = 'wrap', layout_height = 'wrap'},
    { Label, text = "before", fixtureRect = { 10, 10, 80, 40 } }
})]]
local removedSource = [[local Screen = require "app.screen"
return Screen.wrap({ LinearLayout, fixtureDiagnostic = true,
    { Label, text = "before", fixtureRect = { 10, 10, 80, 40 } }
})]]
local function wrappedNodes(text)
    local value = assert(text:match('text = ("[^"]*")'))
    local before = assert(load("return " .. value))()
    local alias = staticNode("Label", { text = literal(before) })
    alias.boundClass, alias.line = material.getName(), 3
    local normal = staticNode("TextView", { layout_width = literal("wrap"), layout_height = literal("wrap") })
    local root = staticNode("LinearLayout")
    root.canEditChildren, root.line = true, 2
    local nodes = { root = root, ["root/2"] = alias }
    if text == addedSource then nodes["root/3"] = normal end
    if text == movedSource then nodes["root/2"], nodes["root/3"] = normal, alias end
    return { ok = true, wrapped = true, nodes = nodes }
end
local absoluteSource = [[return {AbsoluteLayout,
    {TextView, layout_x = 0, layout_y = 0, layout_width = 80, layout_height = 40, fixtureRect = {10,10,80,40} }
}]]
local realEditor = luajava.kotlinObject
classes["com.nekolaska.layout.LayoutTools"].describe = function(widget, parent)
    local attrs = { textAttribute, sizeAttribute }
    if parent == "android.widget.AbsoluteLayout" then
        attrs[#attrs + 1] = { name = "layout_height", type = "size" }
        attrs[#attrs + 1] = { name = "layout_x", type = "dimension" }
        attrs[#attrs + 1] = { name = "layout_y", type = "dimension" }
    end
    return { knownWidget = true, knownParent = true, attributes = attrs }
end
luajava.kotlinObject = function(name)
    if name ~= "com.nekolaska.layout.LayoutEditorSource" then return realEditor(name) end
    return {
        inspect = function(text)
            if text:find("Screen.wrap", 1, true) then return wrappedNodes(text) end
            local fields = {}
            for _, key in ipairs({ "layout_x", "layout_y", "layout_width", "layout_height" }) do
                fields[key] = literal(tonumber(assert(text:match(key .. " = (%d+)"))))
            end
            return { ok = true, nodes = { root = staticNode("AbsoluteLayout"), ["root/2"] = staticNode("TextView", fields) } }
        end,
        edit = function(text, at, key, value)
            assert(at == "root/2")
            local encoded = type(value) == "string" and string.format("%q", value) or tostring(value)
            local update, count = text:gsub("(" .. key .. " = )[^,]+", function(prefix) return prefix .. encoded end, 1)
            if key == "text" then update, count = text:gsub('text = "[^"]*"', 'text = ' .. encoded, 1) end
            assert(count == 1)
            return { ok = true, text = update }
        end,
        insertChild = function(text, at, name)
            assert(text == wrappedSource and at == "root" and name == "android.widget.TextView")
            return { ok = true, text = addedSource, path = "root/3" }
        end,
        moveChild = function(text, at, direction)
            assert(text == addedSource and at == "root/3" and direction == -1)
            return { ok = true, text = movedSource, path = "root/2" }
        end,
        removeChild = function(text, at)
            assert(text == movedSource and at == "root/2")
            return { ok = true, text = removedSource, path = "root" }
        end,
        copyNode = function(_, at) return { ok = true, text = at } end,
    }
end
storedText = wrappedSource
local wrappedSession = assert(Session.open(assert(Session.prepare(path)), true))
assert(wrappedSession.state().selected.path == "root", "the synthetic wrapper is not a source address")
assert(wrappedSession.setEditing(true) and wrappedSession.select("root/2"))
assert(wrappedSession.state().selected.editable and wrappedSession.state().selected.line == 3)
local okCopy, snippet = wrappedSession.structure("copy")
assert(okCopy and snippet == "root/2")
assert(wrappedSession.change("text", "after"), "an unrelated existing diagnostic must not block this edit")
local written = wrappedSession.getReview().text
local rejected, failure = wrappedSession.change("text", "reject by diagnostic")
assert(not rejected and failure:find("new text diagnostic", 1, true) and wrappedSession.getReview().text == written)
assert(wrappedSession.undo() and wrappedSession.select("root"))
assert(wrappedSession.structure("add", "android.widget.TextView") and wrappedSession.state().selected.path == "root/3")
assert(wrappedSession.structure("up") and wrappedSession.state().selected.path == "root/2")
assert(wrappedSession.undo() and wrappedSession.state().selected.path == "root/3", "Undo must follow the moved node")
assert(wrappedSession.redo() and wrappedSession.state().selected.path == "root/2")
assert(wrappedSession.select("root/3"))
assert(wrappedSession.undo() and wrappedSession.state().selected.path == "root/2", "Undo must also follow the swapped sibling")
assert(wrappedSession.redo() and wrappedSession.state().selected.path == "root/3")
assert(wrappedSession.select("root/2"))
do
    local draft = wrappedSession.getDraft()
    local reopened = assert(Session.open(path, true))
    assert(reopened.restoreDraft(draft) and reopened.state().selected.path == "root/2")
    assert(reopened.undo() and reopened.state().selected.path == "root/3")
end
assert(wrappedSession.structure("remove") and wrappedSession.state().selected.path == "root")
assert(wrappedSession.undo() and wrappedSession.getReview().text == movedSource)
assert(wrappedSession.undo() and wrappedSession.getReview().text == addedSource)
assert(wrappedSession.undo() and wrappedSession.getReview().text == wrappedSource)
print("PASS an official wrapper keeps a stable source address, supports aliases, diagnostics and one-history structural changes")

storedText = absoluteSource
local absoluteSession = assert(Session.open(path, true))
local absoluteCanvas = absoluteSession.getView()
absoluteCanvas.attachListener.onViewAttachedToWindow()
assert(absoluteSession.setEditing(true) and absoluteSession.select("root/2") and absoluteSession.setTransform("move"))
absoluteCanvas.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, 20, 20, 0))
absoluteCanvas.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, 35, 43, 20))
absoluteCanvas.dispatchTouchEvent(motion(MotionEvent.ACTION_UP, 35, 43, 30))
local moved = absoluteSession.getReview()
assert(#moved.changes == 2 and moved.text:find("layout_x = 15, layout_y = 23", 1, true))
assert(absoluteSession.undo() and absoluteSession.getReview().text == absoluteSource)
print("PASS a two-axis AbsoluteLayout drag is a single source edit with transactional undo")

do
    local rootInfo = { className = "LinearLayout", fields = {}, line = 1, canEditChildren = false, canInsert = false }
    classes["com.nekolaska.layout.LayoutTools"].describe = function(widget)
        local attributes = widget == "android.widget.TextView" and { textAttribute } or {}
        return { knownWidget = true, knownParent = true, attributes = attributes }
    end
    luajava.kotlinObject = function(name)
        if name ~= "com.nekolaska.layout.LayoutEditorSource" then return realEditor(name) end
        return {
            inspect = function(text)
                local nodes = { root = rootInfo }
                local label = text:match('text = "([^"]+)"')
                if label then nodes["root/3"] = staticNode("TextView", { text = literal(label) }) end
                return { ok = true, nodes = nodes }
            end,
            edit = function(text, at, key, value)
                assert(at == "root/3" and key == "text")
                local candidate, count = text:gsub('text = "[^"]+"', 'text = ' .. string.format("%q", value))
                assert(count == 1)
                return { ok = true, text = candidate }
            end,
            copyNode = function(text, at)
                assert(at == "root")
                return { ok = true, text = assert(text:match("{.*}")) }
            end,
        }
    end

    storedText = [[workspaceExecutions = workspaceExecutions + 1
return { LinearLayout, "workspace_import", { TextView, id = "initialTitle", text = "choose me" } }]]
    local beforeLoads, beforeRuns = loads, workspaceExecutions
    local mixed = assert(Session.open(path, true))
    local root = mixed.getView().getChildAt(0)
    assert(mixed.state().selected.path == "root" and not mixed.state().selected.canEdit and #mixed.state().nodes == 3)
    assert(mixed.startEditing() and mixed.state().editing and mixed.state().selected.path == "root/3")
    assert(next(last.env.initialTitle.state.outlines))
    assert(mixed.getView().getChildAt(0) == root and loads == beforeLoads + 1 and workspaceExecutions == beforeRuns + 1)
    assert(mixed.state().properties[1].enabled and mixed.change("text", "changed"))
    assert(mixed.getReview().text:find('text = "changed"', 1, true) and workspaceExecutions == beforeRuns + 1)
    assert(mixed.setEditing(false) and mixed.select("root") and mixed.setEditing(true))
    assert(mixed.state().selected.path == "root" and not mixed.state().selected.canEdit)

    local copyable = "{ LinearLayout, 'workspace_import' }"
    storedText = "return " .. copyable
    local copyOnly = assert(Session.open(path, true))
    local copyState = copyOnly.state()
    assert(copyState.selected.canCopy and copyState.selected.line == 1 and not copyState.canEdit)
    assert(copyState.note == "layout_helper_no_properties")
    assert(not copyOnly.startEditing() and not copyOnly.state().editing)
    assert(copyOnly.setEditing(true) and copyOnly.state().editing)
    local copied, snippet = copyOnly.structure("copy")
    assert(copied and snippet == copyable)
    local located, line, version = copyOnly.structure("source")
    assert(located and line == 1 and version == "observed version")
    local importedPath = copyState.nodes[2].path
    assert(copyOnly.select(importedPath) and copyOnly.state().note == "layout_helper_read_only_import")
    assert(not copyOnly.structure("copy") and not copyOnly.change("text", "must stay read-only"))
    local reopened = assert(Session.open(path, true))
    assert(reopened.restoreDraft(copyOnly.getDraft()))
    assert(reopened.state().editing and reopened.state().selected.path == importedPath and not reopened.state().canEdit)

    rootInfo.canEditChildren, rootInfo.canInsert = true, true
    storedText = "return { LinearLayout }"
    local structureOnly = assert(Session.open(path, true))
    assert(structureOnly.startEditing() and structureOnly.state().selected.canAdd and not structureOnly.state().selected.editable)
end
print("PASS auto-edit requires a writable node; manual inspection keeps selection, copy, source location and draft mode")

do
    local tableWithRow = "return { TableLayout, { TableRow } }"
    local tableWithoutRow = "return { TableLayout }"
    local existingViewSource = [[workspaceExecutions = workspaceExecutions + 1
return { LinearLayout, layout_width = "wrap", TextView(activity) }]]
    _G.TableLayout, _G.TableRow = class("TableLayout", Group), class("TableRow", Group)
    local tableHasPlan = false
    classes["com.nekolaska.layout.LayoutTools"].describe = function(widget)
        if widget == "android.widget.LinearLayout" then
            return { knownWidget = true, knownParent = true, attributes = { sizeAttribute } }
        end
        return { knownWidget = tableHasPlan and widget == "android.widget.TableLayout", attributes = {} }
    end
    luajava.kotlinObject = function(name)
        if name ~= "com.nekolaska.layout.LayoutEditorSource" then return realEditor(name) end
        return {
            inspect = function(text)
                if text == tableWithRow or text == tableWithoutRow then
                    local nodes = { root = staticNode("TableLayout") }
                    if text == tableWithRow then nodes["root/2"] = staticNode("TableRow") end
                    return { ok = true, nodes = nodes }
                end
                local width = assert(text:match('layout_width = "([^"]+)"'))
                local root = staticNode("LinearLayout", { layout_width = literal(width) })
                root.canEditChildren, root.canInsert = false, false
                return { ok = true, nodes = { root = root } }
            end,
            removeChild = function(text, at)
                assert(text == tableWithRow and at == "root/2")
                return { ok = true, text = tableWithoutRow, path = "root" }
            end,
            edit = function(text, at, key, value)
                assert(text == existingViewSource and at == "root" and key == "layout_width")
                local candidate = text:gsub('layout_width = "wrap"', 'layout_width = ' .. string.format("%q", value))
                return { ok = true, text = candidate }
            end,
        }
    end

    storedText = tableWithRow
    local tablePreview = assert(Session.open(path, true))
    assert(not tablePreview.startEditing() and not tablePreview.state().canEdit)
    assert(tablePreview.setEditing(true) and tablePreview.select("root/2") and tablePreview.state().selected.canRemove)
    local changed, reason = tablePreview.structure("remove")
    assert(not changed and reason:find("源码节点：root", 1, true) and tablePreview.getReview().text == tableWithRow)

    tableHasPlan = true
    local removable = assert(Session.open(path, true))
    assert(removable.startEditing() and removable.state().selected.path == "root/2")
    assert(removable.structure("remove") and removable.getReview().text == tableWithoutRow)

    local existingView
    _G.TextView = function(context)
        existingView = Title(context)
        return existingView
    end
    type = function(value) return existingView and value == existingView and "userdata" or luaType(value) end
    storedText = existingViewSource
    local beforeRuns = workspaceExecutions
    local embedded = assert(Session.open(path, true))
    local initialRoot = embedded.getView().getChildAt(0)
    local state = embedded.state()
    assert(initialRoot.getChildAt(0) == existingView and state.selected.editable and not state.canEdit)
    assert(not embedded.startEditing() and not embedded.state().editing)
    assert(embedded.setEditing(true) and embedded.state().editing)
    changed, reason = embedded.change("layout_width", "match")
    assert(state.note == "layout_helper_read_only_reused_view")
    assert(not changed and reason:find("无法安全重建", 1, true))
    assert(embedded.getView().getChildAt(0) == initialRoot and embedded.getReview().text == existingViewSource)
    assert(workspaceExecutions == beforeRuns + 1)
    _G.TextView, type = Title, luaType
end
print("PASS auto-edit follows the rebuilt structural focus and keeps layouts with supplied View instances in preview")
print("ALL-PASS")
