local M = {}

-- Share writer ownership with the editor and Agent without applying their undo size limits.
function M.withWriteToken(operation, action)
    local backend = luajava.kotlinObject("com.nekolaska.io.FileMutationEngine")
    local token = tostring(backend.tryAcquire(operation) or "")
    if token == "" then return nil, "busy" end
    local ok, result, detail = pcall(action, token)
    backend.release(token)
    if not ok then return nil, "failed" end
    return result, detail
end

local function copyToAvailableName(fs, source, dir)
    local name = source:gsub("/+$", ""):match("[^/]+$")
    if not name then return end
    local base, ext = name:match("^(.*)(%.[^%.]+)$")
    if not base then base, ext = name, "" end
    for index = 0, 99 do
        local candidate = index == 0 and name or string.format("%s (%d)%s", base, index, ext)
        local status = tostring(fs.copyNewChild(source, dir, candidate))
        if status ~= "exists" then return candidate, status end
    end
end

local function pasteItem(clipboard, source, dir, fs, prepareCut, resolveSource)
    local cut = clipboard.mode == "cut"
    local pending = clipboard.prepared[source]
    if pending and pending.dir ~= dir then return false end
    local safeSource = source
    if resolveSource then
        safeSource = resolveSource(source)
        if not safeSource then return false end
    end

    local savedEditor
    if cut then
        local ready
        ready, savedEditor = prepareCut(source, pending and pending.editor)
        if not ready then return false end
    end

    if not pending or not pending.complete then
        local name, status
        if pending then
            name = pending.name
            status = tostring(fs.copyNewChild(safeSource, dir, name))
        else
            name, status = copyToAvailableName(fs, safeSource, dir)
        end
        if status == "incomplete" or (cut and status == "ok") then
            pending = { dir = dir, name = name, complete = status == "ok", editor = savedEditor }
            clipboard.prepared[source] = pending
        end
        if status ~= "ok" then return false end
    end

    if cut then
        if savedEditor then pending.editor = savedEditor end
        if resolveSource then
            safeSource = resolveSource(source)
            if not safeSource then return false end
        end
        if fs.removeCopiedTree(safeSource, dir, pending.name) ~= true then return false end
    end
    clipboard.prepared[source] = nil
    return true
end

function M.paste(clipboard, dir, fs, prepareCut, resolveSource)
    local result = { done = 0, failed = 0, removed = {} }
    local remaining = {}
    for _, source in ipairs(clipboard.paths) do
        local called, done = pcall(pasteItem, clipboard, source, dir, fs, prepareCut, resolveSource)
        if called and done == true then
            result.done = result.done + 1
            if clipboard.mode == "cut" then result.removed[#result.removed + 1] = source end
        else
            result.failed = result.failed + 1
            if clipboard.mode == "cut" then remaining[#remaining + 1] = source end
            result.pending = result.pending or clipboard.prepared[source]
        end
    end
    if clipboard.mode == "cut" then clipboard.paths = remaining end
    return result
end

function M.delete(paths, fs)
    local removed = {}
    for _, path in ipairs(paths) do
        if type(path) == "string" and path ~= "" then
            local called, done = pcall(function() return fs.removeTree(path) end)
            if called and done == true then removed[#removed + 1] = path end
        end
    end
    return removed, #paths - #removed
end

return M
