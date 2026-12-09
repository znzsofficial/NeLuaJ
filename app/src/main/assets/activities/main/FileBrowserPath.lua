local ProjectContext = require "mods.project.ProjectContext"
local M = {}

local function parentOf(path)
    local parent = path:match("^(.*)/[^/]+$")
    return parent == "" and "/" or parent
end

function M.direction(previous, path)
    if not previous or previous == path then return end
    if ProjectContext.contains(path, previous) then return 1 end
    if ProjectContext.contains(previous, path) then return -1 end
end

-- Keep the current directory and its parent in view. Earlier ancestors remain
-- navigable through one menu, with names relative to the visible storage root.
function M.describe(path, storageRoot, storageLabel)
    path, storageRoot = ProjectContext.normalize(path), ProjectContext.normalize(storageRoot)
    if path:sub(1, 1) ~= "/" then return end
    local inStorage = ProjectContext.contains(path, storageRoot)
    local root = inStorage and storageRoot or "/"
    local rootLabel = inStorage and storageLabel or "/"
    local function label(entry)
        return entry == root and rootLabel or entry:match("[^/]+$")
    end

    local parent = path ~= root and parentOf(path) or nil
    local older = {}
    local ancestor = parent and parent ~= root and parentOf(parent) or nil
    local relativeStart = root == "/" and 2 or #root + 2
    while ancestor do
        older[#older + 1] = { path = ancestor, label = ancestor == root and rootLabel or ancestor:sub(relativeStart) }
        if ancestor == root then break end
        ancestor = parentOf(ancestor)
    end
    return {
        path = path, label = label(path),
        parent = parent and { path = parent, label = label(parent) } or nil,
        ancestors = older,
    }
end

return M
