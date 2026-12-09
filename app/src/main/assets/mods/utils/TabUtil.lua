local PopupMenu = luajava.bindClass "androidx.appcompat.widget.PopupMenu"
local MaterialTextView = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local File = luajava.bindClass "java.io.File"
local ProjectContext = require "mods.project.ProjectContext"

local _M = {}
_M.Table = {}
local tabTable = _M.Table

local function copy(str)
    this.getSystemService(this.CLIPBOARD_SERVICE).setText(str)
end

local function getPathName(path)
    return path:match(".*/(.*)") or path
end

local function directorySuffix(item, depth)
    local parts = item.parts
    if depth > #parts then
        return (item.path:sub(1, 1) == "/" and "/" or "./") .. table.concat(parts, "/")
    end
    return table.concat(parts, "/", #parts - depth + 1)
end

local function updateLabels()
    local groups = {}
    for path, entry in pairs(tabTable) do
        local name = getPathName(path)
        local directory = path:match("^(.*)/[^/]+$") or ""
        local parts = {}
        for part in directory:gmatch("[^/]+") do parts[#parts + 1] = part end
        groups[name] = groups[name] or {}
        local group = groups[name]
        group[#group + 1] = { path = path, parts = parts, entry = entry }
    end
    for name, group in pairs(groups) do
        for _, item in ipairs(group) do
            local label = name
            if #group > 1 then
                local suffix = item.path
                for depth = 1, #item.parts + 1 do
                    local candidate = directorySuffix(item, depth)
                    local unique = true
                    for _, other in ipairs(group) do
                        if other ~= item and directorySuffix(other, depth) == candidate then
                            unique = false
                            break
                        end
                    end
                    if unique then suffix = candidate; break end
                end
                label = name .. " · " .. suffix
            end
            if item.entry.label ~= label then
                item.entry.label = label
                item.entry.obj.setText(label)
            end
        end
    end
    mTab.setVisibility(next(tabTable) and 0 or 8)
    local EditorUtil = package.loaded["mods.utils.EditorUtil"]
    if EditorUtil and EditorUtil.refreshTabTitle then EditorUtil.refreshTabTitle() end
    local Init = package.loaded["activities.main.Init"]
    if Init and Init.refreshRunButtons then Init.refreshRunButtons() end
end

function _M.label(path)
    local entry = tabTable[path]
    return entry and entry.label or getPathName(path)
end

function _M.revealRestored(path)
    local entry, tabs = tabTable[path], mTab
    if not entry or not entry.obj then return end
    -- HorizontalScrollView restores its offset during layout. Position the
    -- active file after that pass, without reselecting it or replaying motion.
    local listener
    listener = luajava.createProxy("android.view.ViewTreeObserver$OnPreDrawListener", { onPreDraw = function()
        local observer = tabs.getViewTreeObserver()
        if observer.isAlive() then observer.removeOnPreDrawListener(listener) end
        if tabs == mTab and tabTable[path] == entry then
            local position = entry.obj.getPosition()
            if position >= 0 and tabs.getSelectedTabPosition() == position then
                tabs.setScrollPosition(position, 0, true)
            end
        end
        return true
    end })
    tabs.getViewTreeObserver().addOnPreDrawListener(listener)
end

local function notifySaveFailed()
    pcall(function()
        local Actions = package.loaded["activities.main.Actions"]
        if Actions and Actions.snack then Actions.snack(res.string.save_fail) end
    end)
end

--- 关掉当前文件前先落盘。文件已经不在时不重建它。
--- 文件还在但写不进去时返回 false，调用方必须留下缓冲区。
local function currentCanClose()
    local EditorUtil = require("mods.utils.EditorUtil")
    local current = EditorUtil.currentFile()
    if current == "" or not File(current).isFile() then return true end
    local ok, result = pcall(function() return EditorUtil.save() end)
    if ok and (result == true or result == "same") then return true end
    notifySaveFailed()
    return false
end

local function saveCurrentEditor()
    -- 走 EditorUtil.save：只写已绑定文件，并在覆盖前备份旧内容。
    pcall(function()
        require("mods.utils.EditorUtil").save()
    end)
end

local function resetEmptyState()
    require("mods.utils.EditorUtil").enterEmptyState()
end

local function removeTab(path)
    local entry = tabTable[path]
    if not entry then return end
    tabTable[path] = nil
    if entry.obj then mTab.removeTab(entry.obj) end
end

local function closeTabs(paths)
    if #paths == 0 then
        return
    end

    local EditorUtil = require("mods.utils.EditorUtil")
    local current = EditorUtil.currentFile()
    local closingCurrent = false
    for _, path in ipairs(paths) do
        if path == current then
            closingCurrent = true
            break
        end
    end
    if closingCurrent then
        if not currentCanClose() then return end
    else
        saveCurrentEditor()
    end
    for _, path in ipairs(paths) do
        if path ~= current then removeTab(path) end
    end
    if closingCurrent then
        -- Removing the selected tab can synchronously select another one.
        -- The old buffer has already been saved; don't try to save it again.
        resetEmptyState()
        removeTab(current)
    end

    if not closingCurrent and mTab.getTabCount() == 0 then
        resetEmptyState()
    end
    updateLabels()
    -- 标签变化即保存工程工作区（下次打开工程恢复）
    pcall(function()
        require("activities.main.Workspace").saveFor(Bean.Path.this_dir)
    end)
end

function _M.add(path, opts)
    opts = opts or {}
    local shouldSelect = opts.select ~= false
    if tabTable[path] and tabTable[path].obj then
        if shouldSelect then tabTable[path].obj.select() end
        return tabTable[path].obj
    end

    tabTable[path] = tabTable[path] or {}

    local tab = mTab.newTab()
    local pathName = getPathName(path)
    local projects = ProjectContext.snapshot().projectsRoot
    tab.setText(pathName)
    tab.setContentDescription(path)

    -- Give the label a single line while TabLayout owns selection, scrolling,
    -- the indicator, and the full tab's click and long-press targets.
    local label = loadlayout {
        MaterialTextView, styleAttr = "?attr/textAppearanceTitleSmall",
        layout_width = "wrap", layout_height = "wrap", gravity = "center",
        singleLine = true, ellipsize = "middle", importantForAccessibility = 2,
    }
    label.setId(android.R.id.text1)
    local textColors = mTab.getTabTextColors()
    if textColors then label.setTextColor(textColors) end
    tab.setCustomView(label)

    local view = tab.view
    local popupMenu = PopupMenu(activity, view)
    local menu = popupMenu.getMenu()

    menu.add(res.string.close_file).onMenuItemClick = function()
        closeTabs({ path })
    end

    menu.add(res.string.close_other).onMenuItemClick = function()
        local paths = {}
        for itemPath, entry in pairs(tabTable) do
            if itemPath ~= path and entry and entry.obj then
                paths[#paths + 1] = itemPath
            end
        end
        closeTabs(paths)
    end

    menu.add(res.string.close_all).onMenuItemClick = function()
        local paths = {}
        for itemPath, entry in pairs(tabTable) do
            if entry and entry.obj then
                paths[#paths + 1] = itemPath
            end
        end
        closeTabs(paths)
    end

    local menu1 = menu.addSubMenu(res.string.copy)
    menu1.add(pathName).onMenuItemClick = function()
        copy(pathName)
    end
    if ProjectContext.projectKeyOf(path) then
        local relative = path:sub(#projects + 2)
        menu1.add(relative).onMenuItemClick = function()
            copy(relative)
        end
    end
    menu1.add(path).onMenuItemClick = function()
        copy(path)
    end

    view.onLongClick = function()
        popupMenu.show()
        return true
    end

    view.setOnTouchListener(popupMenu.getDragToOpenListener())

    tabTable[path].obj = tab
    tabTable[path].obj.tag = tabTable[path].obj.tag or {}
    tabTable[path].obj.tag.path = path

    mTab.addTab(tab, mTab.getTabCount(), shouldSelect)
    updateLabels()

    return tab
end

function _M.remove(path)
    local entry = tabTable[path]
    if not entry then
        return
    end

    local EditorUtil = require("mods.utils.EditorUtil")
    if EditorUtil.currentFile() == path then
        saveCurrentEditor()
    end

    removeTab(path)

    if mTab.getTabCount() == 0 then
        resetEmptyState()
    end
    updateLabels()
    -- 标签变化即保存工程工作区（下次打开工程恢复）
    pcall(function()
        require("activities.main.Workspace").saveFor(Bean.Path.this_dir)
    end)
end

--- 关闭 path 本身及位于 path/ 下的全部标签（删目录 / 多选删工程）
function _M.removeUnder(root)
    if type(root) ~= "string" or root == "" then return end
    local prefix = root
    if prefix:sub(-1) ~= "/" then
        prefix = prefix .. "/"
    end
    local paths = {}
    for path, entry in pairs(tabTable) do
        local current = path
        if entry and entry.obj and entry.obj.tag and entry.obj.tag.path then
            current = entry.obj.tag.path
        end
        if current == root or (current and current:sub(1, #prefix) == prefix) then
            paths[#paths + 1] = path
        end
    end
    closeTabs(paths)
end

function _M.checkAll()
    local missing = {}
    for path, entry in pairs(tabTable) do
        local tab = entry and entry.obj
        local currentPath = tab and tab.tag and tab.tag.path or path
        if currentPath and not File(currentPath).exists() then
            missing[#missing + 1] = path
        end
    end

    if #missing > 0 then
        closeTabs(missing)
    end

    -- 当前工程目录已不存在时清掉项目态（标题 / this_project）
    local proj = Bean.Project and Bean.Project.this_project
    if type(proj) == "string" and proj ~= "" then
        local proDir = Bean.Path.app_root_pro_dir .. "/" .. proj
        if not File(proDir).exists() then
            if mTab.getTabCount() == 0 then
                resetEmptyState()
            else
                Bean.Project.this_project = ""
                activity.setTitle("NeLuaJ+")
            end
        end
    end
end

return _M
