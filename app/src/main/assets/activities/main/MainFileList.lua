---@diagnostic disable: undefined-global
import "java.io.File"
import "androidx.appcompat.widget.PopupMenu"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "mods.utils.ActivityUtil"
import "mods.utils.EditorUtil"

local BrowserFileOps = require "mods.files.BrowserFileOps"
local Entries = require "activities.main.FileBrowserEntries"
local Path = require "activities.main.FileBrowserPath"
local State = require "activities.main.FileBrowserState"
local View = require "activities.main.FileBrowserView"
local ProjectContext = require "mods.project.ProjectContext"

local M, S = {}, res.string
local VISIBLE, GONE = 0, 8
local MODE_KEY = "editor_file_browser_mode"
local COMPACT_PANE_DP = 224
local model, view, snapshot, activeFile
local widePane, preferredMode, disposed = false, nil, false
local compactPane = false
local selecting, selected, clipboard = false, {}, nil
local expansionByRoot = {}

local function rowPaths()
    local paths = {}
    if snapshot and snapshot.mode == "directory" then
        for _, item in ipairs(snapshot.rows) do
            if not item.is_up then paths[#paths + 1] = item.path end
        end
    end
    return paths
end

local function selection()
    local paths = {}
    for _, path in ipairs(rowPaths()) do
        if selected[path] then paths[#paths + 1] = path end
    end
    return paths
end

local function clipboardReady()
    return clipboard ~= nil and #clipboard.paths > 0
end

local function treeVisible()
    return snapshot and snapshot.mode == "tree"
end

local function modeFor(scope)
    if not scope.projectRoot then return "directory" end
    return preferredMode or (widePane and "tree" or "directory")
end

local function canReveal()
    return treeVisible() and activeFile ~= snapshot.root and ProjectContext.contains(activeFile, snapshot.root)
end

local function pathLocation(scope)
    return Path.describe(scope.directory, Bean.Path.system_root, S.editor_storage_root)
end

local function homeTarget(scope)
    local target = scope.projectRoot or scope.projectsRoot
    if target ~= "" and target ~= scope.directory then return target end
end

local function show(control, visible)
    control.setVisibility(visible and VISIBLE or GONE)
end

local function renderPath(path)
    show(filetab, path ~= nil)
    if not path then return end
    fileCurrentDirectory.setText(path.label)
    fileCurrentDirectory.setContentDescription(S.editor_current_directory:format(path.path))
    fileCurrentDirectory.setTooltipText(path.path)
    local showParent = not compactPane and path.parent ~= nil
    show(btnFileParent, showParent)
    show(fileBreadcrumbSeparator, showParent)
    if showParent then
        btnFileParent.setText(path.parent.label)
        btnFileParent.setContentDescription(S.editor_parent_folder .. ": " .. path.parent.label)
        btnFileParent.setTooltipText(path.parent.path)
    end
    show(btnFileAncestors, #path.ancestors > 0 or (compactPane and path.parent ~= nil))
end

local function renderChrome()
    local tree = treeVisible()
    local scope = ProjectContext.snapshot()
    show(fileNormalBar, not selecting)
    show(fileSelectBar, selecting)
    if selecting then
        local count = #selection()
        fileSelectionCount.setText(S.media_selected:format(count))
        btnFileSelectionMore.setEnabled(count > 0)
        btnFileSelectionMore.setAlpha(count > 0 and 1 or 0.38)
    end
    local title = scope.projectRoot and scope.projectName or S.editor_file_panel
    filePaneTitle.setText(title)
    filePaneTitle.setContentDescription(scope.projectRoot and S.editor_tree_root:format(title) or title)
    filePaneTitle.setTooltipText(title)
    show(btnFileNew, not compactPane)
    show(btnFileLocate, not compactPane and canReveal())
    show(btnFileMore, compactPane or scope.projectRoot or clipboardReady() or homeTarget(scope) or #rowPaths() > 0)
    renderPath(not tree and pathLocation(scope) or nil)
end

local function modeIsCurrent(value, scope)
    if not value or disposed then return false end
    if value.mode == "tree" then return value.root == scope.projectRoot end
    return value.directory == scope.directory and value.root == scope.projectRoot
end

local function publish(value)
    local scope = ProjectContext.snapshot()
    if not modeIsCurrent(value, scope) then return end
    local switched = not snapshot or value.mode ~= snapshot.mode or value.root ~= snapshot.root
        or (value.mode == "directory" and value.directory ~= snapshot.directory)
    if switched then selecting, selected = false, {} end
    snapshot = value
    local keep = {}
    for _, path in ipairs(rowPaths()) do if selected[path] then keep[path] = true end end
    selected = keep
    if switched or not value.loading then swipeRefresh.setRefreshing(false) end
    local message = value.status == "empty" and S.editor_folder_empty
        or value.status == "failed" and S.editor_folder_failed
    if message then fileListStatus.setText(message) end
    fileListStatusBar.setVisibility(message and VISIBLE or GONE)
    fileListRetry.setVisibility(value.status == "failed" and VISIBLE or GONE)
    view.submit(value, switched)
    renderChrome()
    if value.revealIndex then view.reveal(value.revealIndex) end
    if value.revealMissing then MainActivity.Public.snack(S.editor_reveal_unavailable) end
end

local function loadDirectory(path, treeRoot, done)
    local systemRoot = tostring(Bean.Path.system_root or "")
    local projectsRoot = ProjectContext.snapshot().projectsRoot
    local parentLabel = S.editor_parent_folder
    local ok, job = pcall(xTask, function()
        local read, entries = pcall(Entries.read, path, treeRoot, systemRoot, projectsRoot, parentLabel)
        if read then return entries end
    end, function(entries)
        if not disposed then done(entries) end
    end, "io")
    if not ok then done(nil); return end
    return function()
        if job then job.cancel() end
    end
end

local function sync(refresh)
    if not model or disposed then return end
    local scope = ProjectContext.snapshot()
    local mode = modeFor(scope)
    local expanded
    if treeVisible() and (mode ~= "tree" or scope.projectRoot ~= snapshot.root) then
        expansionByRoot[snapshot.root] = model.expansion()
    end
    -- Tree actions can remove the old browsing directory without moving the tree.
    if mode == "directory" and treeVisible() and scope.projectRoot == snapshot.root
        and scope.directory ~= scope.projectRoot and not File(scope.directory).isDirectory()
        and File(scope.projectRoot).isDirectory() then
        PathManager.updateDir(scope.projectRoot)
        scope = ProjectContext.snapshot()
    end
    if mode == "tree" and (not treeVisible() or scope.projectRoot ~= snapshot.root) then
        expanded = expansionByRoot[scope.projectRoot]
            or require("activities.main.Workspace").readFileTree(scope.projectRoot)
    end
    local switched = model.show(scope.directory, scope.projectRoot, mode, expanded)
    if refresh and not switched then model.refresh() end
end

function M.treeExpansion(projectRoot)
    if treeVisible() and snapshot.root == projectRoot then return model.expansion() end
    return expansionByRoot[projectRoot]
end

function M.setWidePane(expanded, widthDp)
    local compact = widthDp ~= nil and widthDp < COMPACT_PANE_DP
    local changedMode, changedChrome = widePane ~= expanded, compactPane ~= compact
    widePane, compactPane = expanded, compact
    if changedMode then sync(false) end
    if changedChrome and view and not disposed then renderChrome() end
end

function M.isSelectMode()
    return selecting
end

function M.refreshSelectUi(position)
    if not view or disposed then return end
    view.refresh(position)
    renderChrome()
end

function M.setSelectMode(enabled, seedPath)
    selecting = enabled and not treeVisible() or false
    if selecting then
        if seedPath then selected[seedPath] = true end
    else
        selected = {}
    end
    M.refreshSelectUi()
end

function M.selectAll()
    if not selecting then return end
    local paths = rowPaths()
    local allSelected = #paths == #selection()
    for _, path in ipairs(paths) do selected[path] = not allSelected or nil end
    M.refreshSelectUi()
end

function M.refreshActiveFile(path)
    if activeFile == path then return end
    local previous = activeFile
    activeFile = path
    if model then model.cancelReveal() end
    if view then view.cancelReveal() end
    if not snapshot or disposed then return end
    for index, item in ipairs(snapshot.rows) do
        if not item.isDirectory and not item.kind and (item.path == previous or item.path == activeFile) then
            view.refresh(index - 1)
        end
    end
    renderChrome()
end

function M.update()
    local init = package.loaded["activities.main.Init"]
    if init and init.syncEditorChrome then init.syncEditorChrome() end
    sync(true)
    return M
end

function M.openDirectory(path)
    local dir, scope = File(path), ProjectContext.snapshot()
    if not dir.isDirectory() then MainActivity.Public.snack(S.editor_folder_missing); return false end
    if not dir.canRead() then MainActivity.Public.snack(S.NoReadPms); return false end
    if scope.directory ~= ProjectContext.normalize(path) then
        PathManager.updateDir(path)
        M.update()
    end
    return true
end

local function treeTarget(path, scope)
    return not disposed and ProjectContext.isCurrent(scope) and Entries.isProjectPath(path, scope.projectRoot)
end

local function openItem(item)
    if item.kind == "status" then
        if item.status == "failed" then model.retry(item.path) end
        return
    end
    local path, scope = item.path, ProjectContext.snapshot()
    if treeVisible() and not treeTarget(path, scope) then
        MainActivity.Public.snack(S.navigation_file_missing)
        M.update()
        return
    end
    if item.isDirectory then
        if treeVisible() then
            view.endTreeMotion()
            if item.expanded then view.cancelReveal() end
            model.toggle(path)
        else
            M.openDirectory(path)
        end
        return
    end

    local public, file = MainActivity.Public, File(path)
    if not file.exists() then
        public.snack(S.navigation_file_missing)
        M.update()
    elseif not file.canRead() then
        public.snack(S.NoReadPms)
    elseif item.openAction == "editor" then
        public.openEditorFile(path)
    elseif item.openAction == "image" then
        ActivityUtil.open("photo", path)
    elseif item.openAction == "dex" then
        public.dexDialog(path)
    elseif item.openAction == "install" then
        public.InstallApk(path)
    else
        this.openFile(path, function() public.snack(S.NoSupport) end)
    end
end

local function setClipboard(mode, paths, sourceRoot)
    if #paths == 0 then MainActivity.Public.snack(S.media_none_selected); return end
    local sources
    if sourceRoot then
        sources = {}
        for _, path in ipairs(paths) do
            local canonical = Entries.projectPath(path, sourceRoot)
            if not canonical then MainActivity.Public.snack(S.navigation_file_missing); return end
            sources[path] = canonical
        end
    end
    clipboard = { mode = mode, paths = paths, prepared = {}, sourceRoot = sourceRoot, sources = sources }
    local message = mode == "cut" and S.editor_file_cut_ready or S.file_copy_ok or "Copied %d items"
    MainActivity.Public.snack(message:format(#paths))
    M.setSelectMode(false)
end

function M.copyPaths(paths, sourceRoot) setClipboard("copy", paths, sourceRoot) end
function M.cutPaths(paths, sourceRoot) setClipboard("cut", paths, sourceRoot) end

local function prepareCut(source, savedEditor, token)
    local current = EditorUtil.currentFile()
    if not ProjectContext.contains(current, source) then return true end
    local text = tostring(mLuaEditor.getText().toString())
    -- When a partial removal took the file, retry only with the same saved buffer.
    if savedEditor and savedEditor.path == current and savedEditor.text == text and not File(current).exists() then
        return true, savedEditor
    end
    local saved = EditorUtil.save(nil, nil, nil, token)
    if saved ~= true and saved ~= "same" then return false end
    return true, { path = current, text = text }
end

local function resolveClipboardSource(input, path)
    local captured = input.sources[path]
    if Entries.projectPath(path, input.sourceRoot) == captured then return captured end
end

local function performPaste(input, directory, validate)
    local public = MainActivity.Public
    if clipboard ~= input then public.snack(S.file_clipboard_empty); return end
    local result, reason = BrowserFileOps.withWriteToken("browser-paste", function(token)
        if validate and (not validate(directory) or not File(directory).isDirectory()) then return nil, "missing" end
        local resolveSource
        if input.sourceRoot then
            resolveSource = function(path) return resolveClipboardSource(input, path) end
        end
        return BrowserFileOps.paste(input, directory, LuaFileUtil,
            function(source, savedEditor) return prepareCut(source, savedEditor, token) end, resolveSource)
    end)
    if not result then
        public.snack(reason == "busy" and S.file_ops_busy or reason == "missing" and S.editor_folder_missing
            or (S.file_paste_ok or "Done %d · failed %d"):format(0, #input.paths))
        return
    end
    if #input.paths == 0 then clipboard = nil end
    public.closeRemovedTabs(result.removed)
    M.setSelectMode(false)
    M.update()
    local message = (S.file_paste_ok or "Done %d · failed %d"):format(result.done, result.failed)
    if result.pending then
        local pending = result.pending
        local hint = pending.complete and S.file_cut_pending or S.file_copy_incomplete
        message = message .. "\n" .. (hint or "Check the target before retrying: %s")
            :format(pending.dir:gsub("/+$", "") .. "/" .. pending.name)
    end
    public.snack(message)
end

local function pasteAt(directory, validate)
    if not clipboardReady() then MainActivity.Public.snack(S.file_clipboard_empty); return end
    local input = clipboard
    if not validate then performPaste(input, directory); return end
    MaterialAlertDialogBuilder(activity)
        .setTitle(S.file_paste)
        .setMessage(S.editor_file_destination:format(directory))
        .setPositiveButton(S.file_paste, function() performPaste(input, directory, validate) end)
        .setNegativeButton(android.R.string.cancel, nil)
        .show()
end

function M.pasteClipboard()
    local scope = ProjectContext.snapshot()
    if treeVisible() then
        pasteAt(scope.projectRoot, function(path) return treeTarget(path, scope) end)
    else
        pasteAt(scope.directory)
    end
end

local function moreItem(item)
    local path, scope, options = item.path, ProjectContext.snapshot(), nil
    if treeVisible() then
        local validate = function(candidate) return treeTarget(candidate, scope) end
        if not validate(path) then MainActivity.Public.snack(S.navigation_file_missing); M.update(); return end
        options = { validate = validate, sourceRoot = scope.projectRoot }
        if item.isDirectory and clipboardReady() then
            options.paste = function(directory) pasteAt(directory, validate) end
        end
    end
    if not File(path).exists() then MainActivity.Public.snack(S.navigation_file_missing); M.update(); return end
    if item.isDirectory then
        MainActivity.Public.dirMenu(path, item.file_name, options)
    else
        MainActivity.Public.fileMenu(path, item.file_name, options)
    end
end

function M.deleteSelected()
    local paths = selection()
    if #paths == 0 then MainActivity.Public.snack(S.media_none_selected); return end
    MaterialAlertDialogBuilder(activity)
        .setTitle(S.delete)
        .setMessage(S.media_delete_n:format(#paths))
        .setPositiveButton(S.delete, function()
            M.setSelectMode(false)
            MainActivity.Public.deleteFiles(paths)
        end)
        .setNegativeButton(android.R.string.cancel, nil)
        .show()
end

function M.init()
    preferredMode = this.getSharedData(MODE_KEY)
    if preferredMode ~= "directory" and preferredMode ~= "tree" then preferredMode = nil end
    activeFile = EditorUtil.currentFile()
    view = View.attach(mRecycler, {
        isCurrent = function() return modeIsCurrent(snapshot, ProjectContext.snapshot()) end,
        rowState = function(item)
            return selecting, selecting and selected[item.path] == true,
                not selecting and not item.isDirectory and not item.kind and item.path == activeFile
        end,
        click = function(item, position)
            if selecting then
                if not item.is_up then
                    selected[item.path] = not selected[item.path] or nil
                    M.refreshSelectUi(position)
                end
            else
                openItem(item)
            end
        end,
        more = moreItem,
    })
    model = State.new({ read = loadDirectory, changed = publish, delaySkeleton = view.delaySkeleton })
    return M
end

local function onMenuClick(item, action)
    item.onMenuItemClick = function()
        if disposed then return false end
        action()
        return true
    end
end

local function popup(anchor, actions)
    local panel = PopupMenu(activity, anchor)
    local menu = panel.getMenu()
    for _, item in ipairs(actions) do
        onMenuClick(menu.add(item[1]), item[2])
    end
    panel.show()
end

local function pickMode(mode, scope)
    if disposed or selecting or not ProjectContext.isCurrent(scope) then return end
    preferredMode = mode
    this.setSharedData(MODE_KEY, mode)
    sync(false)
end

local function locateCurrentFile()
    if not canReveal() or not model.reveal(activeFile) then MainActivity.Public.snack(S.editor_reveal_unavailable) end
end

local function createActions(scope, tree)
    local directory = tree and scope.projectRoot or scope.directory
    local validate = tree and function(path) return treeTarget(path, scope) end or nil
    local public = MainActivity.Public
    local actions = {
        { S.new_file, function() public.promptCreate(directory, false, validate) end },
        { S.new_dir, function() public.promptCreate(directory, true, validate) end },
    }
    if not tree and directory == scope.projectsRoot then
        actions[#actions + 1] = { S.create_project, function() require("activities.main.Actions").createProject() end }
    end
    return actions
end

local function showBrowserMenu(anchor)
    local scope, tree = ProjectContext.snapshot(), treeVisible()
    local panel = PopupMenu(activity, anchor)
    local menu = panel.getMenu()
    local order = 2
    local function addAction(label, action)
        onMenuClick(menu.add(0, 0, order, label), action)
        order = order + 1
    end
    if scope.projectRoot then
        local treeItem = menu.add(1, 1, 0, S.editor_tree_view)
        local directoryItem = menu.add(1, 2, 1, S.editor_directory_view)
        menu.setGroupCheckable(1, true, true)
        if tree then treeItem.setChecked(true) else directoryItem.setChecked(true) end
        onMenuClick(treeItem, function() pickMode("tree", scope) end)
        onMenuClick(directoryItem, function() pickMode("directory", scope) end)
    end
    if compactPane then
        for _, action in ipairs(createActions(scope, tree)) do
            addAction(action[1], action[2])
        end
        if canReveal() then addAction(S.editor_reveal_file, locateCurrentFile) end
    end
    if clipboardReady() then addAction(S.file_paste, M.pasteClipboard) end
    if not tree then
        if #rowPaths() > 0 then
            addAction(S.media_select, function() M.setSelectMode(true) end)
        end
        local target = homeTarget(scope)
        if target then addAction(S.file_at_project, function() M.openDirectory(target) end) end
    end
    panel.show()
end

function M.bindChrome()
    btnFileMore.onClick = showBrowserMenu
    btnFileParent.onClick = function()
        local location = not treeVisible() and pathLocation(ProjectContext.snapshot())
        if location and location.parent then M.openDirectory(location.parent.path) end
    end
    btnFileAncestors.onClick = function(anchor)
        local location = not treeVisible() and pathLocation(ProjectContext.snapshot())
        if not location then return end
        local actions = {}
        if compactPane and location.parent then
            actions[1] = { location.parent.label, function() M.openDirectory(location.parent.path) end }
        end
        for _, ancestor in ipairs(location.ancestors) do
            actions[#actions + 1] = { ancestor.label, function() M.openDirectory(ancestor.path) end }
        end
        if #actions > 0 then popup(anchor, actions) end
    end
    btnFileLocate.onClick = locateCurrentFile
    btnFileNew.onClick = function(anchor)
        popup(anchor, createActions(ProjectContext.snapshot(), treeVisible()))
    end
    btnFileSelectAll.onClick = M.selectAll
    btnFileSelectionMore.onClick = function(anchor)
        popup(anchor, {
            { S.copy, function() M.copyPaths(selection()) end },
            { S.file_cut, function() M.cutPaths(selection()) end },
            { S.delete, M.deleteSelected },
        })
    end
    btnFileCancelSel.onClick = function() M.setSelectMode(false) end
    fileListRetry.onClick = M.update
    renderChrome()
    return M
end

function M.dispose()
    disposed = true
    if model then model.dispose() end
    if view then view.dispose() end
end

return M
