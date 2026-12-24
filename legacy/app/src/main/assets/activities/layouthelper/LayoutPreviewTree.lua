-- Apply source commands to a private copy of the current runtime table. Project
-- factories and the whole source file are not rerun when an attribute is edited.
local M = {}

local function copy(tableValue)
    local result = {}
    for k, v in next, tableValue do result[k] = v end
    return setmetatable(result, getmetatable(tableValue))
end

local function slot(key)
    return tonumber(key) or key
end

local function atPath(root, path)
    assert(type(root) == "table" and (path == "root" or path:sub(1, 5) == "root/"), "Unmapped layout node")
    local child, parent, key = copy(root), nil, nil
    local result = child
    for part in path:sub(6):gmatch("[^/]+") do
        parent, key = child, slot(part)
        child = copy(assert(parent[key], "Unmapped layout child"))
        parent[key] = child
    end
    return result, child, parent, key
end

function M.materialize(source, wrapped, steps, classFor)
    local content = wrapped and source[wrapped] or source
    for _, step in ipairs(steps) do
        local result, node, parent, key = atPath(content, step.path)
        content = result
        if step.kind == "add" then
            local child = { classFor(step.className), layout_width = "wrap", layout_height = "wrap" }
            node[#node + 1] = child
        elseif step.kind == "remove" then
            table.remove(parent, key)
        elseif step.kind == "move" then
            local other = key + step.direction
            parent[key], parent[other] = parent[other], node
        else
            node[step.key] = step.after
        end
    end
    if not wrapped then return content end
    local root = copy(source)
    root[wrapped] = content
    return root, content
end

-- A wrapped template still uses the actual app.screen module. Only record the
-- direct child that it returned alongside the synthetic toolbar/container.
function M.runChunk(snapshot)
    if not snapshot.wrapped then return snapshot.chunk() end
    local original = require
    local content, wrappedRoot, ambiguous
    local function requirePreview(name, ...)
        local screenApi = original(name, ...)
        if name ~= "app.screen" or type(screenApi) ~= "table" or type(screenApi.wrap) ~= "function" then return screenApi end
        return setmetatable({ wrap = function(tableValue, ...)
            if content then ambiguous = true end
            content = tableValue
            wrappedRoot = screenApi.wrap(tableValue, ...)
            return wrappedRoot
        end }, { __index = screenApi })
    end
    local environment = setmetatable({ require = requirePreview }, { __index = _G, __newindex = _G })
    local root = assert(load(snapshot.text, "@" .. snapshot.path, "t", environment))()
    if not ambiguous and content and type(root) == "table" and rawequal(root, wrappedRoot) then
        local wrapped
        for key, item in next, root do
            if type(key) == "number" and key >= 2 and key % 1 == 0 and rawequal(item, content) then
                if wrapped then return root end
                wrapped = key
            end
        end
        return root, wrapped
    end
    return root
end

return M
