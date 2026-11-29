-- Editor adapter contract tests with an explicit production-loader boundary double.
-- LayoutPreviewTest on the JVM separately executes real LuaLayout.loadDecorated;
-- neither test proves Android rendering, touch dispatch or Material theme visuals.
local assets = ASSETS or "app/src/main/assets/"
local last, loads, loadFailure = nil, 0, nil
local function view(class, call)
    local state, v = { constructor = call, children = {}, padding = { 0, 0, 0, 0 } }, { class = class }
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
    v.addView = function(child) table.insert(state.children, child) end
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
    return setmetatable({ name = name, base = base, attempts = {} }, { __call = function(cls, ...)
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

local ViewGroup = class("ViewGroup")
local AbsoluteLayout, AdapterView = class("AbsoluteLayout", ViewGroup), class("AdapterView", ViewGroup)
local RelativeLayout, TextView = class("RelativeLayout", ViewGroup), class("TextView")
ViewGroup.LayoutParams = layoutParams
RelativeLayout.LayoutParams = layoutParams
AbsoluteLayout.LayoutParams = function(width, height, x, y)
    assert(x == 0 and y == 0, "AbsoluteLayout params need a four-argument constructor")
    return layoutParams(width, height, x, y)
end

local function drawable()
    local d = {}
    for _, method in ipairs({ "setColor", "setStroke", "setGradientRadius", "setGradientType" }) do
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
            if factory == AbsoluteLayout.LayoutParams then
                v.setLayoutParams(factory(-2, -2, 0, 0)) -- production owns this constructor
            end
            -- Deliberately emulate only lifecycle, not property interpretation.
            for key, child in pairs(t) do
                if type(key) == "number" and key > 1 and type(child) == "table" then
                    if instanceOf(v, AdapterView) then
                        v.adapter = { template = child }
                    else
                        v.addView(inflate(child, t[1].LayoutParams))
                    end
                end
            end
            if t.pages then for _, page in ipairs(t.pages) do inflate(page) end end
            if t.pagesWithTitle then for _, page in ipairs(t.pagesWithTitle[1]) do inflate(page) end end
            hooks.onLoaded(v, t)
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
local classes = {
    ["com.androlua.LuaLayout"] = loaderClass,
    ["android.view.ViewGroup"] = ViewGroup,
    ["android.view.View"] = {
        INVISIBLE = 4, GONE = 8, generateViewId = function() nextId = nextId + 1; return nextId end,
    },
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
local loadPreview = require(preloadHelper("loadlayout"))
local click = function() error("project onClick must not replace editor gestures") end
local child = { TextView, id = "title", tag = "project tag", text = "hello", layout_x = "1.5dp", onClick = click, src = "images/a.png" }
local root = { AbsoluteLayout, id = "root", child }
local bindings = {}
local result = loadPreview(root, bindings)
assert(loads == 1 and last.layout ~= root and last.layout[2] ~= child)
assert(last.layout[2].text == "hello" and last.layout[2].layout_x == "1.5dp", "raw attributes belong to LuaLayout")
assert(last.layout[2].src == "/project/images/a.png" and child.src == "images/a.png")
assert(last.layout[2].onClick == nil and child.onClick == click)
assert(result.getTag() == root and bindings.title.getTag() == child)
assert(LayoutHelperActivity.data.previewNodes[bindings.title] == child)
assert(LayoutHelperActivity.data.previewViews[child] == bindings.title)
assert(bindings.title.onTouch == onAbsoluteLayoutChildViewTouch and result.onTouch == onViewTouch)
assert(bindings.title.state.minHeight == 36 and result.state.background)
assert(last.hooks.layoutParamsFactory == nil and bindings.title.state.params.y == 0)
assert(LayoutHelperActivity.applyLayoutAttribute == nil, "edits must not use the legacy attribute interpreter")
print("PASS actual editor module delegates full layout tree and preserves mappings/gestures")

LayoutHelperActivity.data.current_view = bindings.title
child.text = "edited"
local bindings2 = {}
loadPreview(root, bindings2)
assert(loads == 2 and last.layout[2].text == "edited")
assert(LayoutHelperActivity.data.current_view == bindings2.title and bindings2.title ~= bindings.title)
assert(bindings2.title.getTag() == child)
child.text = nil
loadPreview(root, {})
assert(last.layout[2].text == nil, "removed attributes must not linger in the runtime copy")
print("PASS reinflation keeps source identity and rebinds selection after edit/removal")

package.loaded.preview_import = { TextView, id = "imported" }
local importBindings = {}
loadPreview({ ViewGroup, "preview_import" }, importBindings)
assert(importBindings.imported.getTag() == nil)
assert(importBindings.imported.onTouch ~= onViewTouch, "import roots stay read-only")
assert(importBindings.imported.onTouch({}, { getAction = function() return 0 end }) == true)
local style = { textSize = "17sp", textColor = "#123456" }
local styled = { TextView, style = style, textSize = "19sp" }
loadPreview(styled, {})
assert(last.layout.textSize == "19sp" and last.layout.textColor == "#123456" and last.layout.style == nil)
assert(getmetatable(styled) == nil and styled.textColor == nil, "preview may not mutate source style metadata")
local themed = { TextView, styleRes = "@style/Widget.Test", src = "@drawable/icon" }
loadPreview(themed, {})
assert(last.layout.styleRes == 42 and last.layout.src == "/project/res/drawable/icon.png")
assert(themed.styleRes == "@style/Widget.Test" and themed.src == "@drawable/icon")
loadPreview({ TextView, style = " R.attr.widgetStyle ", theme = "@style/Theme.Test", styleAttr = "android.R.attr.widgetStyle" }, {})
assert(last.layout.style == "?attr/widgetStyle" and last.layout.theme == 43 and last.layout.styleAttr == 61)
loadPreview({ TextView, style = "?android:attr/widgetStyle", background = "@android:drawable/icon" }, {})
assert(last.layout.style == "?android:attr/widgetStyle" and last.layout.background.drawableId == 73)
loadPreview({ TextView, backgroundResource = "@android:drawable/onlyInApp", src = "@drawable/packaged" }, {})
assert(last.layout.backgroundResource == "@android:drawable/onlyInApp" and last.layout.src == "@drawable/packaged")
loadPreview({ TextView, src = "@drawable/lua_icon" }, {})
assert(last.layout.src.execution == 1)
print("PASS imported roots, table styles and project resources retain editor compatibility")

local page = { TextView, id = "page" }
local pageBindings = {}
loadPreview({ ViewGroup, pages = { page }, pagesWithTitle = { { page }, { "Title" } } }, pageBindings)
assert(pageBindings.page.getTag() == page and last.layout.pages[1] ~= page)
local cyclic = { ViewGroup }
cyclic[2] = cyclic
assert(not pcall(loadPreview, cyclic, {}))
print("PASS pager tables are decorated and cyclic source fails without rewriting source")

local inherited = { text = "from metatable" }
local loadedStyle = { layout_width = 22, padding = 3, text = "from module" }
local styleLoads = 0
package.preload.preview_style = function()
    styleLoads = styleLoads + 1
    return loadedStyle
end
local wide = { ViewGroup }
local probePath = "/project/res/drawable/lua_icon.lua"
local previousProbes = fileReads[probePath]
local previousLookups = identifierReads["test:drawable/lua_icon"]
local previousExecutions = drawableExecutions
for index = 2, 25 do
    wide[index] = setmetatable({ TextView, src = "@drawable/lua_icon", style = "preview_style" }, { __index = inherited })
end
loadPreview(wide, {})
assert(fileReads[probePath] - previousProbes == 1 and identifierReads["test:drawable/lua_icon"] - previousLookups == 1)
assert(drawableExecutions - previousExecutions == 24 and styleLoads == 1)
assert(last.layout[2].text == "from module" and last.layout[2].src ~= last.layout[3].src)
assert(rawget(wide[2], "text") == nil and wide[2].style == "preview_style" and wide[2].src == "@drawable/lua_icon")
local oldPath = "/project/res/drawable/icon.png"
files[oldPath] = nil
files["/project/res/drawable/icon.gif"] = true
loadPreview(themed, {})
assert(last.layout.src == "/project/res/drawable/icon.gif", "file discovery must be refreshed on the next preview")
files[oldPath] = true
local absoluteSubclass = class("AbsoluteSubclass", AbsoluteLayout)
loadPreview({ absoluteSubclass, child }, bindings)
assert(bindings.title.onTouch == onAbsoluteLayoutChildViewTouch, "use the actual parent for drag handling")
local rootDragged = loadPreview({ TextView }, {}, AbsoluteLayout)
assert(last.params == AbsoluteLayout.LayoutParams and rootDragged.onTouch == onAbsoluteLayoutChildViewTouch)
print("PASS one resource/file lookup per generation; explicit Lua drawable code still runs for each use")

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
assert(LayoutHelperActivity.data.previewNodes[lv] == legacyChild and LayoutHelperActivity.data.previewLoader == nil)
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
LayoutHelperActivity.useLegacyLayoutLoader = true
local firstBindings = {}
local imported = loadPreview("legacy_scene", firstBindings)
assert(importLoads == 1 and imported.getTag() == nil and imported.onTouch ~= onViewTouch)
assert(imported.onTouch({}, { getAction = function() return 0 end }) == true)
assert(firstBindings.first.getTag() == firstChild and firstBindings.first.state.params.rules[3] == firstBindings.target.state.id)
assert(firstBindings.first.state.params.anchor == firstBindings.target.state.id)
LayoutHelperActivity.data.current_view = firstBindings.first
legacyImported[3] = nil
local nextBindings = {}
loadPreview("legacy_scene", nextBindings)
assert(importLoads == 1 and nextBindings.target == nil and nextBindings.first.state.params.rules[3] == nil)
assert(nextBindings.first.state.params.anchor == nil and nextBindings.first.state.id ~= firstBindings.first.state.id)
assert(LayoutHelperActivity.data.current_view == nextBindings.first and loads == beforeLegacy)
local row = { TextView, id = "row", onClick = click }
package.loaded.preview_row = row
local rowBindings = {}
local legacyList = loadPreview({ AdapterView, "preview_row" }, rowBindings)
assert(legacyList.adapter.template == row and rowBindings.row == nil and #legacyList.state.children == 0)
assert(row.onClick == click, "legacy keeps the adapter's original template contract")
local simpleItems = { "first", "second" }
local simpleList = loadLegacy({ AdapterView, items = simpleItems }, {})
assert(simpleList.adapter.items == simpleItems and simpleList.adapter.context == activity)
print("PASS explicit flag, imported layouts, forward IDs, deleted anchors, cursor and legacy AdapterView work")

LayoutHelperActivity.useLegacyLayoutLoader = false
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
assert(modernRows.row == nil and row.onClick == click and LayoutHelperActivity.applyLayoutAttribute == nil)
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

LayoutHelperActivity.useLegacyLayoutLoader = true
local edited = { TextView, src = "images/old.png" }
LayoutHelperActivity.data.current_layout_table = edited
activity.setContentView(loadPreview(edited, {}))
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

LayoutHelperActivity.useLegacyLayoutLoader = false
local rollback = setmetatable({ TextView }, { __index = { src = "inherited.png" } })
LayoutHelperActivity.data.current_layout_table = rollback
activity.setContentView(loadPreview(rollback, {}))
local rollbackView = displayed
loadFailure = "editor test load error"
editSrc("images/will-not-save.png")
assert(shown.message and rawget(rollback, "src") == nil and rollback.src == "inherited.png")
rollback.src = "explicit.png"
editSrc()
assert(shown.message and rawget(rollback, "src") == "explicit.png" and displayed == rollbackView)
assert(LayoutHelperActivity.data.current_view == rollbackView)
print("PASS edit dialog uses live legacy setter, reinflates removals and restores exact source fields on failure")
print("ALL-PASS")
