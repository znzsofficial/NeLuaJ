-- Modern workspace preview. LuaLayout owns inflation, attributes and LayoutParams.
local Preview = require "activities.layouthelper.LayoutHelperActivity$preview"
local bind = luajava.bindClass
local LuaLayout = bind "com.androlua.LuaLayout"
local View = bind "android.view.View"
local IdentityHashMap = bind "java.util.IdentityHashMap"

local function inflate(source, root, group, importedPath, workspace)
    assert(type(workspace) == "table", "loadlayout: expected a preview workspace")
    local preview = Preview.begin(root, workspace)
    local loader = workspace.projectRoot and LuaLayout(preview.context, workspace.projectRoot) or LuaLayout(preview.context)
    local metadata, visiting = {}, {}
    local scene = {
        byView = IdentityHashMap(), references = IdentityHashMap(), records = {}, sourceCounts = {}, diagnostics = {},
    }
    local previous, patches, sourcePaths = workspace.previous, workspace.patches, workspace.sourcePaths
    local wrapped = workspace.wrappedContent
    if wrapped == nil then wrapped = workspace.content ~= nil and not rawequal(source, workspace.content) end
    local rejectedView

    local function rememberView(view, node)
        if not luajava.instanceof(view, View) then
            rejectedView = "布局预览需要 Android View。"
        elseif previous and previous.byView.containsKey(view) then
            rejectedView = "项目布局复用了当前预览中的 View，无法安全重建。"
        elseif view.getParent() then
            rejectedView = "项目布局包含已附加到其他容器的 View。"
        end
        if rejectedView then error(rejectedView, 0) end
        local index = scene.byView.get(view)
        if index then
            rejectedView = "项目布局在同一预览中重复使用了同一个 View。"
            error(rejectedView, 0)
        end
        scene.records[#scene.records + 1] = node or {}
        scene.byView.put(view, #scene.records)
    end

    local function checkView(value)
        if type(value) == "userdata" and luajava.instanceof(value, View) then
            rememberView(value)
            scene.reusesView = true
        end
    end

    local prepare
    local function preparePages(pages, previewPath, sourcePath, imported)
        local result = {}
        for i, page in pairs(pages) do
            if type(i) == "number" and i > 0 and i % 1 == 0 then
                if type(page) == "table" or type(page) == "string" then
                    local suffix = "/" .. math.floor(i)
                    page = prepare(page, previewPath .. suffix, sourcePath and sourcePath .. suffix, imported)
                else
                    checkView(page)
                end
            end
            result[i] = page
        end
        return result
    end

    prepare = function(original, previewPath, sourcePath, imported)
        original, imported = Preview.resolveLayout(original, imported)
        if visiting[original] then error("loadlayout: cyclic layout table", 0) end
        visiting[original] = true
        if imported then
            sourcePath = nil
        elseif wrapped and previewPath ~= "root" and rawequal(original, workspace.content) then
            sourcePath = "root"
        elseif not sourcePath or (sourcePaths and not sourcePaths[sourcePath]) then
            sourcePath = nil
        end

        local edits = sourcePath and patches and patches[sourcePath]
        local runtime = preview.copyLayout(original, false, edits)
        if not runtime[1] then error("loadlayout: first layout value must be a View class", 0) end
        metadata[runtime] = {
            source = original, sourcePath = sourcePath, layout = runtime, path = imported,
            diagnosticPath = sourcePath or ("preview:" .. previewPath),
        }
        scene.sourceCounts[original] = (scene.sourceCounts[original] or 0) + 1

        for key, value in pairs(runtime) do
            if type(key) == "number" and key > 1 and key % 1 == 0 then
                if type(value) == "table" or type(value) == "string" then
                    local suffix = "/" .. math.floor(key)
                    local declared = sourcePath and rawequal(rawget(original, key), value)
                    runtime[key] = prepare(value, previewPath .. suffix, declared and sourcePath .. suffix, imported)
                else
                    checkView(value)
                end
            elseif key == "style" or key == "styleAttr" or key == "styleRes" or key == "theme" then
                runtime[key] = preview.styleValue(value, key)
            elseif key == "background" then
                runtime[key] = preview.namedBackground(value) or value
            elseif key == "textAppearance" or key == "backgroundResource" then
                local kind = key == "textAppearance" and "style" or "drawable"
                local id, resourceKind = preview.resourceId(value, kind)
                if resourceKind ~= "attr" then runtime[key] = id or value end
            elseif key == "pages" and type(value) == "table" then
                local declared = sourcePath and rawequal(rawget(original, key), value)
                runtime[key] = preparePages(value, previewPath .. "/pages", declared and sourcePath .. "/pages", imported)
            elseif key == "pagesWithTitle" and type(value) == "table" and type(value[1]) == "table" then
                local pages = value[1]
                local declared = sourcePath and rawequal(rawget(original, key), value) and rawequal(rawget(value, 1), pages)
                runtime[key] = {
                    preparePages(pages, previewPath .. "/pagesWithTitle/1", declared and sourcePath .. "/pagesWithTitle/1", imported),
                    value[2],
                }
            end
        end
        if runtime.password == true or runtime.password == "true" then runtime.inputType = 0x81 end
        runtime.password = nil
        visiting[original] = nil
        return runtime
    end

    local sourceRoot
    if not wrapped then sourceRoot = "root" end
    local runtime = prepare(source, "root", sourceRoot, importedPath)
    local hooks = {
        drawableReferences = scene.references,
        previousDrawableReferences = previous and previous.references,
        onCreated = function(view, layout) rememberView(view, metadata[layout]) end,
        onDiagnostic = function(layout, key, message, severity)
            local node = metadata[layout]
            scene.diagnostics[#scene.diagnostics + 1] = {
                path = node and node.diagnosticPath or "preview:root", key = key, message = message, severity = severity,
            }
        end,
    }
    local result
    if group then
        result = loader.loadDecorated(runtime, preview.env, hooks, group.LayoutParams)
    else
        result = loader.loadDecorated(runtime, preview.env, hooks)
    end
    -- Recursive runtime inflation may tolerate an error, but reusing a View aborts publication.
    if rejectedView then error(rejectedView, 0) end
    table.sort(scene.diagnostics, function(a, b)
        if a.path ~= b.path then return a.path < b.path end
        if a.key ~= b.key then return a.key < b.key end
        return a.message < b.message
    end)
    return result, scene
end

return inflate
