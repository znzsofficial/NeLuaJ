-- Shared editor preparation and decorations. The user explicitly invokes this
-- preview; resolving layout/style modules and project drawables executes Lua.
local bindClass = luajava.bindClass
local ViewGroup = bindClass "android.view.ViewGroup"
local GradientDrawable = bindClass "android.graphics.drawable.GradientDrawable"
local LuaDrawable = bindClass "com.androlua.LuaDrawable"
local File = bindClass "java.io.File"
local MotionEvent = bindClass "android.view.MotionEvent"
local AndroidR = bindClass "android.R"

local imageExtensions = { ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".lua" }

local function trim(s)
    return s:match("^%s*(.-)%s*$")
end

local function resourceName(value, kind)
    local package, typed, name = value:match("^[@?]([%w_.]+):([%w_]+)/(.+)$")
    if name then return name, typed, package end
    typed, name = value:match("^[@?]?([%w_]+)/(.+)$")
    if name then return name, typed end
    typed, name = value:match("^android%.R%.([%w_]+)%.(.+)$")
    if name then return name, typed, "android" end
    typed, name = value:match("^R%.([%w_]+)%.(.+)$")
    if name then return name, typed end
    if value:sub(1, 1) == "?" then kind = "attr" end
    name = value:match("^[@?]?android:(.+)$")
    if name then return name, kind, "android" end
    return (value:gsub("^[@?]", "")), kind
end

local function begin(root)
    local context = activity or service
    local data = LayoutHelperActivity.data
    local env = root or _G
    local resources, appPackage = context.getResources(), context.getPackageName()
    local metrics = resources.getDisplayMetrics()
    local density = metrics.density
    local accent = ColorUtil.getColorAccent()
    local projectDir = (data.this_project_lua_dir or ""):gsub("[/\\]+$", "")
    local identifiers, projectDrawables, styleModules = {}, {}, {}
    local nodes, views = {}, {}
    local selected = data.current_view
    local selectedSource = selected and selected ~= "" and selected.getTag() or nil

    local function identifier(package, kind, name)
        local key = package .. ":" .. kind .. "/" .. name
        local id = identifiers[key]
        if id ~= nil then return id or nil end
        id = resources.getIdentifier(name, kind, package)
        local field = name:gsub("%.", "_")
        if id == 0 and name ~= field then id = resources.getIdentifier(field, kind, package) end
        if id == 0 and package == "android" and (kind == "attr" or kind == "style") then
            -- android.R constant spellings (for example Theme_Material) also work.
            local ok, value = pcall(function() return AndroidR[kind][field] end)
            if ok and type(value) == "number" then id = value end
        end
        identifiers[key] = id ~= 0 and id or false
        return identifiers[key] or nil
    end

    local function resourceId(value, kind, legacy)
        if type(value) == "number" then return value, kind end
        if type(value) ~= "string" then return nil end
        value = trim(value)
        if value == "" or value == "nil" then return nil end
        local number = tonumber(value)
        if number then return number, kind end
        local name, typed, package = resourceName(value, kind)
        if package then return identifier(package, typed, name), typed, name, package end
        if legacy and (typed == "attr" or typed == "style") then
            local android = identifier("android", typed, name)
            if android then return android, typed, name, "android" end
        end
        local app = identifier(appPackage, typed, name)
        if app then return app, typed, name, appPackage end
        local android = identifier("android", typed, name)
        if android then return android, typed, name, "android" end
        if typed == "style" then
            local material = identifier("com.google.android.material", typed, name)
            if material then return material, typed, name, "com.google.android.material" end
        end
        return nil, typed, name
    end

    local function styleId(value, field, legacy)
        local kind = field == "styleAttr" and "attr" or "style"
        local id, typed, name, package = resourceId(value, kind, legacy)
        if typed and typed ~= "style" and typed ~= "attr" then return nil end
        if not id and legacy and kind == "style" and name and trim(value):match("^@?[%w_.]+$") then
            return resourceId(value, "attr", true)
        end
        return id, typed, name, package
    end

    local function styleValue(value, field)
        local id, kind, name, package = styleId(value, field)
        if field == "style" and kind == "attr" and name then
            -- A bare number in LuaLayout's style field is a style resource ID.
            -- Keep the attr kind so the constructor receives it as defStyleAttr.
            if package and package ~= "android" and package ~= appPackage then return value end
            return (package == "android" and "?android:attr/" or "?attr/") .. name
        end
        return id or value
    end

    local function styleTable(value, legacy)
        if type(value) == "table" then return value end
        if type(value) ~= "string" then return nil end
        local name = trim(value)
        if name == "" or name == "nil" or name:match("^[@?]") or name:match("^R%.") or
            name:match("^android%.R%.") or styleId(name, "style", legacy) then return nil end
        local cached = styleModules[name]
        if cached ~= nil then return cached or nil end
        local ok, result = pcall(require, name)
        styleModules[name] = ok and type(result) == "table" and result or false
        return styleModules[name] or nil
    end

    local function copyLayout(source, legacy)
        local layout, visiting = {}, {}
        local function inherit(t)
            if visiting[t] then error("loadlayout: cyclic table style", 0) end
            visiting[t] = true
            local mt = getmetatable(t)
            local indexed = type(mt) == "table" and mt.__index
            if type(indexed) == "table" then inherit(indexed) end
            local style = styleTable(rawget(t, "style"), legacy)
            if style then inherit(style) end
            for key, value in pairs(t) do
                -- The old loader applied inherited attributes but only walked
                -- children and bound IDs declared on the node itself.
                if not legacy or t == source or key == 1 or (key ~= "id" and not tonumber(key)) then
                    if key ~= "style" or not style then layout[key] = value end
                end
            end
            visiting[t] = nil
        end
        inherit(source)
        layout.onClick = nil
        layout.onTouch = nil
        return layout
    end

    local function projectPath(path)
        if projectDir == "" or path:sub(1, 1) == "/" or path:match("^%a[%w+.-]*:") then return path end
        return projectDir .. "/" .. path
    end

    local function projectDrawable(name)
        local path = projectDrawables[name]
        if path == nil then
            local base = projectPath("res/drawable/" .. name)
            for _, extension in ipairs(imageExtensions) do
                if File(base .. extension).isFile() then
                    path = base .. extension
                    break
                end
            end
            projectDrawables[name] = path or false
        end
        if path and path:sub(-4) == ".lua" then
            -- Cache discovery only; each request executes the original program.
            return assert(loadfile(path, "t", _G))()
        end
        return path or nil
    end

    local function imageValue(value, background, nativeSrc, bindings)
        if type(value) ~= "string" then return value end
        value = trim(value)
        if value == "" then return value end
        if background then
            local named = rawget(bindings or env, value) or rawget(_G, value)
            if type(named) == "function" then return LuaDrawable(named) end
            if type(named) == "userdata" then return named end
        end
        local name = value:match("^@?drawable/(.+)$")
        local androidName = value:match("^@android:drawable/(.+)$")
        if name or androidName then
            -- Match LuaLayout src's packaged-resources-first order and namespace.
            local id
            if androidName then
                id = identifier("android", "drawable", androidName)
            else
                id = identifier(appPackage, "drawable", name) or identifier(appPackage, "drawable", "ic_" .. name)
            end
            if id then
                if nativeSrc and not background then return value end
                return resources.getDrawable(id, context.getTheme())
            end
            return name and projectDrawable(name) or value
        end
        if value:match("^[#?@]") then return value end
        return projectPath(value)
    end

    local function created(view)
        -- Apply before layout attributes so explicit minimum values/background win.
        view.setMinimumHeight(18 * density)
        view.setMinimumWidth(18 * density)
        if view.getBackground() == nil then
            local outline = GradientDrawable()
            outline.setColor(0)
            outline.setStroke(2, luajava.instanceof(view, ViewGroup) and accent or ColorPrimary, 5, 5)
            outline.setGradientRadius(700)
            outline.setGradientType(1)
            view.setBackground(outline)
        end
    end

    local function loaded(view, source, importedPath, absoluteParent)
        if importedPath then
            view.setTag(nil)
            view.onTouch = function(_, event)
                if event.getAction() == MotionEvent.ACTION_DOWN then
                    print('import from "' .. importedPath .. '"')
                    return true
                end
            end
        else
            view.setTag(source)
            nodes[view] = source
            views[source] = view
            view.onTouch = absoluteParent and onAbsoluteLayoutChildViewTouch or onViewTouch
        end
    end

    local function publish(result, loader, applyAttribute)
        data.previewLoader = loader
        data.previewBindings = env
        data.previewNodes = nodes
        data.previewViews = views
        data.current_view = views[selectedSource] or result
        LayoutHelperActivity.applyLayoutAttribute = applyAttribute
        return result
    end

    return {
        env = env, context = context, metrics = metrics,
        resourceId = resourceId, styleId = styleId, styleValue = styleValue,
        copyLayout = copyLayout, imageValue = imageValue, created = created, loaded = loaded, publish = publish,
    }
end

local function resolveLayout(source, importedPath)
    if type(source) == "string" then
        importedPath = source
        source = require(source)
    end
    if type(source) ~= "table" then error("loadlayout: expected a layout table or module name", 0) end
    return source, importedPath
end

return { begin = begin, resolveLayout = resolveLayout }
