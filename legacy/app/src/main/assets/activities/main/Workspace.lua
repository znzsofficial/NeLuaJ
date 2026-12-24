--- 工程工作区持久化：每个工程单独保存文件标签、活动文件、光标位置与文件树展开状态。
--- 存储走 LuaKV（ns = "workspace"，key = 工程目录绝对路径）。
--- 保存时机：编辑器 onPause、切换工程（PathManager.updateDir 前）、关闭文件标签。
--- 恢复时机：带工程参数打开编辑器时（onCreate 装配完成后）。
---
--- 注意：非编辑器环境（首页等）mLuaEditor 不存在，工作区保存和恢复自动跳过。
local File = luajava.bindClass "java.io.File"
local LuaKV = require "mods.utils.LuaKV"
local TabUtil = require "mods.utils.TabUtil"
local EditorUtil = require "mods.utils.EditorUtil"
local Session = require "mods.editor.EditorSession"
local ProjectContext = require "mods.project.ProjectContext"

local _M = {}

local normalize = ProjectContext.normalize

local function underProject(path, key)
    return key ~= nil and path ~= key and ProjectContext.contains(path, key)
end

local function editorContext()
    return mLuaEditor ~= nil
end

--- 读取同一工作区记录里的相对展开路径；文件树负责校验和限制数量。
function _M.readFileTree(projectRoot)
    local key = normalize(projectRoot)
    if key == "" then return nil end
    local ws = LuaKV.get("workspace", key)
    if type(ws) == "table" and type(ws.fileTree) == "table" then
        return ws.fileTree
    end
    return nil
end

--- 收集当前工作区：只收该工程目录下的标签，避免切工程时把别的工程文件写进这份记录
local function collect(key)
    -- Recent files are ordered by activity, not by their position in the tab strip.
    local tabs, positions = {}, {}
    for path, entry in pairs(TabUtil.Table) do
        local p = normalize(path)
        if underProject(p, key) and not positions[p] and entry.obj and File(p).isFile() then
            local position = entry.obj.getPosition()
            if position >= 0 then
                positions[p] = position
                tabs[#tabs + 1] = p
            end
        end
    end
    table.sort(tabs, function(a, b) return positions[a] < positions[b] end)
    local active = normalize(EditorUtil.currentFile and EditorUtil.currentFile() or "")
    if not underProject(active, key) then active = "" end
    local select = nil
    if active ~= "" and mLuaEditor then
        pcall(function() select = mLuaEditor.getSelectionEnd() end)
    end
    local cursors = {}
    for path, position in pairs(Session.cursors()) do
        path = normalize(path)
        if underProject(path, key) then cursors[path] = position end
    end
    local browser = MainActivity and MainActivity.RecyclerView
    local fileTree
    if browser and browser.treeExpansion then
        fileTree = browser.treeExpansion(key)
    end
    -- nil 表示没有加载过该工程的文件树；空数组表示所有子目录都已折叠。
    if fileTree == nil then
        local previous = LuaKV.get("workspace", key)
        if type(previous) == "table" then fileTree = previous.fileTree end
    end
    return {
        tabs = tabs,
        active = active ~= "" and active or nil,
        select = select,
        cursors = cursors,
        fileTree = fileTree,
    }
end

--- 保存指定工程目录的工作区（缺省 = 当前 this_dir）；非工程目录/非编辑器环境返回 false
function _M.saveFor(dir)
    if not editorContext() then return false end
    local key = ProjectContext.projectKeyOf(dir or ProjectContext.snapshot().directory)
    if not key then return false end
    local saved = LuaKV.set("workspace", key, collect(key))
    if not saved then return false, "workspace write failed: " .. key end
    return true
end

--- 恢复当前 this_dir 工程的工作区：加回文件标签、选中活动文件并恢复光标。
--- 返回是否发生了恢复。
function _M.restoreCurrent()
    if not editorContext() then return false end
    local key = ProjectContext.snapshot().projectRoot
    if not key then return false end
    local ws = LuaKV.get("workspace", key)
    if type(ws) ~= "table" then return false end

    local active = normalize(ws.active or "")
    if not underProject(active, key) then active = "" end
    local restored = false
    if type(ws.cursors) == "table" then
        local cursors = {}
        for path, position in pairs(ws.cursors) do
            path = normalize(path)
            if underProject(path, key) then cursors[path] = position end
        end
        Session.importCursors(cursors)
    end

    local seen, loaded = {}, false
    local function restoreTab(path)
        if type(path) ~= "string" then return end
        local p = normalize(path)
        if not underProject(p, key) or seen[p] or not File(p).isFile() then return end
        seen[p] = true
        if p == active then
            EditorUtil.fromRecy = true
            loaded = EditorUtil.load(p) and EditorUtil.currentFile() == p
            restored = restored or loaded
        else
            TabUtil.add(p, { select = false })
            restored = true
        end
    end
    if type(ws.tabs) == "table" then
        for _, path in ipairs(ws.tabs) do restoreTab(path) end
    end
    restoreTab(active) -- Older records may only have the active file.
    if loaded then
        local position = tonumber(ws.select)
        if position and position >= 0 then EditorUtil.setSelection(position) end
        TabUtil.revealRestored(active)
    end
    return restored
end

return _M
