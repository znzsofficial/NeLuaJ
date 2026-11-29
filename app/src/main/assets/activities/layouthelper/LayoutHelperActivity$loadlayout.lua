-- User-invoked editor preview. LuaLayout owns inflation, attributes and LayoutParams.
local Preview = require "activities.layouthelper.LayoutHelperActivity$preview"
local LuaLayout = luajava.bindClass "com.androlua.LuaLayout"
local AbsoluteLayout = luajava.bindClass "android.widget.AbsoluteLayout"

local function loadlayout(source, root, group, importedPath)
    if LayoutHelperActivity.useLegacyLayoutLoader then
        return require("activities.layouthelper.LayoutHelperActivity$legacyloadlayout")(source, root, group, importedPath)
    end

    local preview = Preview.begin(root)
    local loader = LuaLayout(preview.context)
    local metadata, visiting = {}, {}
    local prepare
    local function preparePages(pages)
        local result = {}
        for key, page in pairs(pages) do
            if type(key) == "number" and (type(page) == "table" or type(page) == "string") then
                result[key] = prepare(page)
            else
                result[key] = page
            end
        end
        return result
    end

    prepare = function(original, parent, path)
        original, path = Preview.resolveLayout(original, path)
        if visiting[original] then error("loadlayout: cyclic layout table", 0) end
        visiting[original] = true
        local runtime = preview.copyLayout(original)
        if not runtime[1] then error("loadlayout: first layout value must be a View class", 0) end
        metadata[runtime] = { source = original, parent = parent, path = path }
        for key, value in pairs(runtime) do
            if type(key) == "number" and key > 1 and (type(value) == "table" or type(value) == "string") then
                runtime[key] = prepare(value, runtime)
            elseif key == "style" or key == "styleAttr" or key == "styleRes" or key == "theme" then
                runtime[key] = preview.styleValue(value, key)
            elseif key == "src" or key == "background" then
                runtime[key] = preview.imageValue(value, key == "background", true)
            elseif key == "textAppearance" or key == "backgroundResource" then
                local kind = key == "textAppearance" and "style" or "drawable"
                local id, resourceKind = preview.resourceId(value, kind)
                if resourceKind ~= "attr" then runtime[key] = id or value end
            elseif key == "pages" and type(value) == "table" then
                runtime[key] = preparePages(value)
            elseif key == "pagesWithTitle" and type(value) == "table" and type(value[1]) == "table" then
                runtime[key] = { preparePages(value[1]), value[2] }
            end
        end
        if runtime.password == true or runtime.password == "true" then runtime.inputType = 0x81 end
        runtime.password = nil
        visiting[original] = nil
        return runtime
    end

    local runtime = prepare(source, nil, importedPath)
    local hooks = {
        onCreated = function(view, layout)
            local node = metadata[layout]
            if node then node.absolute = luajava.instanceof(view, AbsoluteLayout) end
            preview.created(view)
        end,
        onLoaded = function(view, layout)
            local node = metadata[layout]
            if not node then return end
            local parent = metadata[node.parent]
            local absoluteParent = parent and parent.absolute or (layout == runtime and group == AbsoluteLayout)
            preview.loaded(view, node.source, node.path, absoluteParent)
        end,
    }
    local result
    if group then
        result = loader.loadDecorated(runtime, preview.env, hooks, group.LayoutParams)
    else
        result = loader.loadDecorated(runtime, preview.env, hooks)
    end
    return preview.publish(result, loader)
end

return loadlayout
