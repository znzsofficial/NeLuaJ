local ASSETS = ASSETS or "legacy/app/src/main/assets/"
package.path = ASSETS .. "?.lua;" .. package.path
local Ops = require "mods.files.BrowserFileOps"
local function clipboard(mode, paths)
    return { mode = mode, paths = paths, prepared = {} }
end

local attempts = {}
local fs = { copyNewChild = function(_, _, name)
    attempts[#attempts + 1] = name
    return "exists"
end }
local result = Ops.paste(clipboard("copy", { "/src/a.lua" }), "/dest", fs)
assert(result.done == 0 and result.failed == 1)
assert(#attempts == 100 and attempts[1] == "a.lua" and attempts[100] == "a (99).lua")

local cut = clipboard("cut", { "/src/a.lua" })
local allowCopy, copyNames = false, {}
fs.copyNewChild = function(_, _, name)
    copyNames[#copyNames + 1] = name
    if allowCopy then return "ok" end
    return #copyNames == 1 and "incomplete" or "exists"
end
fs.removeCopiedTree = function() error("source removal denied") end
local function saved() return true end
result = Ops.paste(cut, "/dest", fs, saved)
assert(result.failed == 1 and not result.pending.complete and #cut.paths == 1)
result = Ops.paste(cut, "/another", fs, saved)
assert(result.failed == 1 and #copyNames == 1, "pending cut remains tied to the original target")
result = Ops.paste(cut, "/dest", fs, saved)
assert(result.failed == 1 and #copyNames == 2 and copyNames[2] == "a.lua", "do not make another partial target")
allowCopy = true
result = Ops.paste(cut, "/dest", fs, saved)
assert(result.failed == 1 and result.pending.complete and #copyNames == 3)
fs.removeCopiedTree = function() return true end
result = Ops.paste(cut, "/dest", fs, saved)
assert(result.done == 1 and #cut.paths == 0 and #copyNames == 3, "retry a prepared cut without re-copying")
print("PASS paste handles exhausted names, partial target publication and cut retry without duplicate copies")

-- Exercise the browser and confirmation callbacks with Android and filesystem boundary doubles.
local noop = function() end
local function returnsSelf()
    local object = {}
    return setmetatable(object, { __index = function() return function() return object end end })
end
_G["import"] = noop
bindClass = function(name)
    if name == "com.google.android.material.bottomsheet.BottomSheetDialog" then return function() return returnsSelf() end end
    return returnsSelf()
end
local held, busy = false, false
luajava = { newInstance = returnsSelf, createProxy = function(_, methods) return methods end, kotlinObject = function(name)
    assert(name == "com.nekolaska.io.FileMutationEngine")
    return {
        tryAcquire = function()
            if busy or held then return "" end
            held = true
            return "editor-token"
        end,
        release = function(token) assert(held and token == "editor-token"); held = false end,
    }
end }
local settings = {}
this = { themeUtil = returnsSelf(), getImageLoader = noop, dpToPx = function(dp) return dp end,
    getSharedData = function(key) return settings[key] end,
    setSharedData = function(key, value) settings[key] = value end,
}
res = { drawable = function(name) return { name = name, setBounds = noop } end, string = {
    editor_file_cut_ready = "Ready to move %d", file_paste_ok = "Done %d / failed %d", file_ops_busy = "Busy",
    file_cut_pending = "Original target %s", media_delete_n = "Delete %d?",
    media_delete_result = "Deleted %d / failed %d", delete = "Delete",
    editor_parent_folder = "Parent folder", editor_folder_failed = "Couldn't open folder",
    editor_folder_empty = "Empty folder", media_selected = "%d selected", more = "More",
    save_fail = "Save failed", navigation_file_failed = "Open failed",
    editor_tree_root = "Project: %s", editor_tree_expand = "Expand %s", editor_tree_collapse = "Collapse %s",
    editor_directory_view = "Folders", editor_tree_view = "Tree", editor_reveal_file = "Locate current file",
    editor_reveal_unavailable = "Cannot locate the file", editor_file_destination = "Destination: %s",
    file_paste = "Paste", navigation_file_missing = "Missing file", editor_folder_missing = "Missing folder",
    media_select = "Select", file_at_project = "Go to project folder", editor_file_panel = "Files",
    editor_current_directory = "Current folder: %s", editor_storage_root = "Storage",
    new_file = "New file", new_dir = "New folder",
} }
R = { layout = {} }
android = { R = { string = {}, attr = { selectableItemBackground = 1 } } }
activity = { obtainStyledAttributes = returnsSelf }
mRecycler, swipeRefresh = returnsSelf(), returnsSelf()
swipeRefresh.setRefreshing = function(value) swipeRefresh.refreshing = value end
local motionEnabled, slideOffsets, skeletonTimer = false, {}, nil
ValueAnimator = { areAnimatorsEnabled = function() return motionEnabled end }
View = { LAYOUT_DIRECTION_RTL = 1 }
mRecycler.isShown = function() return true end
mRecycler.getLayoutDirection = function() return 0 end
mRecycler.postOnAnimation = function(runnable) runnable.run() end
mRecycler.postDelayed = function(runnable) skeletonTimer = runnable; return true end
mRecycler.removeCallbacks = function(runnable)
    if skeletonTimer == runnable then skeletonTimer = nil end
end
mRecycler.setTranslationY = function(offset)
    if offset ~= 0 then slideOffsets[#slideOffsets + 1] = offset end
end
fileNormalBar, fileSelectBar = returnsSelf(), returnsSelf()
fileSelectionCount, btnFileSelectionMore = returnsSelf(), returnsSelf()
fileSelectionCount.setText = function(value) fileSelectionCount.label = value end
fileListStatusBar, fileListStatus, fileListRetry = returnsSelf(), returnsSelf(), returnsSelf()
fileListStatus.setText = function(value) fileListStatus.label = value end
fileListStatusBar.setVisibility = function(value) fileListStatusBar.visibility = value end
filetab = returnsSelf()
filePaneTitle, btnFileLocate, btnFileMore = returnsSelf(), returnsSelf(), returnsSelf()
fileCurrentDirectory, btnFileParent, btnFileAncestors = returnsSelf(), returnsSelf(), returnsSelf()
fileBreadcrumbSeparator = returnsSelf()
filetab.setVisibility = function(value) filetab.visibility = value end
fileCurrentDirectory.setText = function(value) fileCurrentDirectory.label = value end
btnFileParent.setText = function(value) btnFileParent.label = value end
btnFileNew, btnFileSelectAll, btnFileCancelSel = returnsSelf(), returnsSelf(), returnsSelf()
btnFileParent.setVisibility = function(value) btnFileParent.visibility = value end
btnFileNew.setVisibility = function(value) btnFileNew.visibility = value end
local revealed
RecyclerView, LinearLayoutManager = {}, function()
    return { scrollToPositionWithOffset = function(index) revealed = index end }
end
local menuItems, menuGroup
PopupMenu = function()
    menuItems, menuGroup = {}, nil
    local menu = {
        add = function(first, _, order, fourth)
            local item = { order = order or 0 }
            item.setChecked = function(value) item.checked = value end
            menuItems[fourth or first] = item
            return item
        end,
        setGroupCheckable = function(group, checkable, exclusive)
            assert(checkable and exclusive)
            menuGroup = group
        end,
    }
    return { getMenu = function() return menu end, show = noop }
end
local rowCallbacks, notifications = nil, {}
PopupRecyclerAdapter = setmetatable({ PopupCreator = function(callbacks) return callbacks end }, {
    __call = function(_, _, callbacks)
        rowCallbacks = callbacks
        local adapter = returnsSelf()
        for _, method in ipairs({ "notifyDataSetChanged", "notifyItemChanged", "notifyItemRangeInserted", "notifyItemRangeRemoved" }) do
            adapter[method] = function(position, count)
                notifications[#notifications + 1] = { method = method, position = position, count = count }
            end
        end
        return adapter
    end,
})
xTask = function(run, receive) receive(run()) end
Bean = { Path = { this_dir = "/dest", system_root = "/", app_root_pro_dir = "/projects" } }
PathManager = { updateDir = function(path) require("mods.project.ProjectContext").setDirectory(path) end }

local sourceDir, sourceFile = "/projects/project", "/projects/standalone.lua"
local activePath = sourceDir .. "/editing.lua"
local disk = { [sourceFile] = true, [sourceDir] = true, [activePath] = true }
local listed, children = {}, {}
local folders, redirects = { [sourceDir] = true, ["/projects"] = true, ["/"] = true }, {}
local iconMtime = 1
local scanFails = false
File = function(path)
    return {
        exists = function() return disk[path] == true or folders[path] == true end,
        isDirectory = function() return folders[path] == true end,
        isFile = function() return disk[path] == true and path ~= sourceDir end,
        lastModified = function() return iconMtime end,
        length = function() return 20 end,
        canRead = function() return true end,
        getParent = function() local parent = path:match("^(.*)/[^/]+$"); return parent ~= "" and parent or "/" end,
        getCanonicalPath = function() return redirects[path] or path end,
        listFiles = function()
            if scanFails then return nil end
            local index = 0
            local entries = children[path] or listed
            return function()
                index = index + 1
                local entry = entries[index]
                if not entry then return end
                return index, {
                    exists = function() return disk[entry] == true or folders[entry] == true end,
                    getCanonicalPath = function() return redirects[entry] or entry end,
                    getPath = function() return entry end,
                    getName = function() return entry:match("[^/]+$") end,
                    isDirectory = function() return folders[entry] == true end,
                }
            end
        end,
    }
end
local confirm, confirmationMessage
MaterialAlertDialogBuilder = function()
    local dialog = returnsSelf()
    dialog.setMessage = function(label) confirmationMessage = label; return dialog end
    dialog.setPositiveButton = function(_, fn) confirm = fn; return dialog end
    return dialog
end

local current, buffer, saves, closes = activePath, "user input", 0, {}
mLuaEditor = { getText = function() return { toString = function() return buffer end } end }
EditorUtil = {
    currentFile = function() return current end,
    bufferText = function() return buffer end,
    save = function(_, _, _, token)
        assert(held and token == "editor-token", "save and cut must share the same writer token")
        saves = saves + 1
        return disk[current] == true
    end,
    enterEmptyState = function() current, buffer = "", "" end,
}
package.loaded["mods.utils.TabUtil"] = {
    removeUnder = function(path)
        assert(not held, "editor refresh must run after releasing the writer token")
        assert(not disk[path], "tabs close only after their source is gone")
        assert(not require("mods.project.ProjectContext").contains(current, path), "close the deleted editor binding before tab selection")
        closes[#closes + 1] = path
    end,
    checkAll = function() error("must not prune missing tabs from partial failures") end,
}
for name, imported in pairs({
    ["java.io.File"] = File,
    ["android.animation.ValueAnimator"] = ValueAnimator,
    ["android.graphics.drawable.GradientDrawable"] = returnsSelf,
    ["android.view.View"] = View,
    ["android.widget.FrameLayout"] = {},
    ["com.androlua.LuaTarget"] = {},
    ["android.content.Intent"] = {},
    ["android.webkit.MimeTypeMap"] = {},
    ["android.net.Uri"] = {},
    ["androidx.core.view.GravityCompat"] = { START = 1 },
    ["android.widget.LinearLayout"] = {},
    ["androidx.appcompat.widget.AppCompatImageView"] = {},
    ["androidx.appcompat.widget.PopupMenu"] = PopupMenu,
    ["androidx.core.graphics.ColorUtils"] = { blendARGB = function() return 1 end },
    ["com.google.android.material.checkbox.MaterialCheckBox"] = {},
    ["com.google.android.material.textview.MaterialTextView"] = {},
    ["androidx.recyclerview.widget.RecyclerView"] = RecyclerView,
    ["androidx.recyclerview.widget.LinearLayoutManager"] = LinearLayoutManager,
    ["github.znzsofficial.adapter.PopupRecyclerAdapter"] = PopupRecyclerAdapter,
    ["github.znzsofficial.adapter.LuaCustRecyclerHolder"] = {},
    ["com.google.android.material.snackbar.Snackbar"] = {},
    ["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = MaterialAlertDialogBuilder,
    ["mods.utils.EditorUtil"] = EditorUtil,
    ["mods.utils.ActivityUtil"] = {},
}) do
    package.loaded[name] = imported
end
local copyCount, finishCount = 0, 0
LuaFileUtil = {
    copyNewChild = function(source, destination)
        assert(held)
        if source == sourceDir then assert(saves == 1, "dirty editor saved before the directory copy") end
        copyCount = copyCount + 1
        LuaFileUtil.lastCopyDestination = destination
        return "ok"
    end,
    removeCopiedTree = function(source)
        assert(held)
        if source == sourceDir then
            finishCount = finishCount + 1
            if finishCount == 1 then disk[activePath] = nil; return false end
        end
        disk[source] = nil
        return true
    end,
}
local public = require "activities.main.MainPublic"
local browser = require "activities.main.MainFileList"
MainActivity = { Public = public, RecyclerView = browser }
local message
public.snack = function(value) message = value end
browser.init().bindChrome()
browser.cutPaths({ sourceDir, sourceFile })
busy = true
browser.pasteClipboard()
assert(message == "Busy" and copyCount == 0 and saves == 0)
busy = false
browser.pasteClipboard()
assert(message == "Done 1 / failed 1\nOriginal target /dest/project")
assert(#closes == 1 and closes[1] == sourceFile and current == activePath and buffer == "user input")

buffer = "further typing"
browser.pasteClipboard()
assert(finishCount == 1 and current == activePath and buffer == "further typing")
buffer = "user input"
browser.pasteClipboard()
assert(message == "Done 1 / failed 0" and copyCount == 2 and finishCount == 2)
assert(#closes == 2 and closes[2] == sourceDir and current == "")
print("PASS actual cut entry saves active input, preserves it on partial removal, and closes only confirmed sources")

Bean.Path.this_dir = "/projects"
listed, closes = { sourceDir, sourceFile }, {}
disk[sourceDir], disk[sourceFile], disk[activePath] = true, true, true
current, buffer = activePath, "local typing"
local deleteCalls = 0
LuaFileUtil.removeTree = function(path)
    assert(held)
    deleteCalls = deleteCalls + 1
    if path == sourceDir then disk[activePath] = nil; return false end
    disk[path] = nil
    return true
end
browser.update()
browser.setSelectMode(true)
browser.selectAll()
assert(fileSelectionCount.label == "2 selected", "the parent row is excluded from the count")
browser.deleteSelected()
assert(confirm and deleteCalls == 0, "delete requires the user's confirmation")
confirm()
assert(message == "Deleted 1 / failed 1" and deleteCalls == 2)
assert(not browser.isSelectMode() and #closes == 1 and closes[1] == sourceFile)
assert(current == activePath and buffer == "local typing")
LuaFileUtil.removeTree = function() error("storage disconnected") end
assert(not public.deleteFile(sourceDir))
assert(message == "Deleted 0 / failed 1" and #closes == 1 and current == activePath)
assert(not held)
print("PASS confirmed bulk and single delete use disk outcomes and preserve partially removed tabs")

Bean.Path.this_dir = "/dest"
listed = { "/dest/A.java", "/dest/B.JAVA", "/dest/C.class", "/dest/D.jar" }
for _, path in ipairs(listed) do disk[path] = true end
local opened, external, drawerCloses, canOpen = {}, {}, 0, true
drawer = { closeDrawer = function() drawerCloses = drawerCloses + 1 end }
EditorUtil.load = function(path)
    assert(EditorUtil.fromRecy)
    if not canOpen then return false, "save_failed" end
    current = path
    opened[#opened + 1] = path
    return true
end
this.openFile = function(path) external[#external + 1] = path end
package.loaded["activities.main.Init"] = { isTabletMode = function() return false end }
browser.update()
for position, path in ipairs(listed) do -- row 0 is the parent directory
    local view = { name = returnsSelf(), check = returnsSelf(), contents = returnsSelf(), more = returnsSelf(),
        row = returnsSelf(), disclosure = returnsSelf() }
    local icon
    view.name.setCompoundDrawablesRelative = function(drawable) icon = drawable and drawable.name end
    rowCallbacks.onBindViewHolder({ Tag = view, getBindingAdapterPosition = function() return position end }, position)
    assert(icon == "file_java", "expected Java icon for " .. path)
    if position == 1 then
        canOpen = false
        view.contents.onClick()
        assert(drawerCloses == 0 and message == "Save failed" and current == activePath)
        canOpen = true
    end
    view.contents.onClick()
end
assert(table.concat(opened, ",") == "/dest/A.java,/dest/B.JAVA")
assert(table.concat(external, ",") == "/dest/C.class,/dest/D.jar")
assert(drawerCloses == 2, "only successful source opens close the drawer")
do
    local original = listed
    listed = { "/dest/a.TS", "/dest/b.CPP", "/dest/c.markdown", "/dest/d.jsonc", "/dest/e.svg", "/dest/f.bin" }
    local function actions(entries)
        local result = {}
        for _, item in ipairs(entries.read("/dest", nil, "/dest", nil, "")) do
            result[#result + 1] = item.openAction
        end
        return table.concat(result, ",")
    end
    local name = "activities.main.FileBrowserEntries"
    local ordinary = require(name)
    assert(actions(ordinary) == "external,external,external,external,image,external")
    package.loaded[name] = nil
    activity.getPackageName = function() return "github.znzsofficial.neluaj" end
    assert(actions(require(name)) == "editor,editor,editor,editor,image,external")
    package.loaded[name] = nil
    activity.getPackageName = function() return "github.znzsofficial.neluaj.ideprobe.workbench" end
    assert(actions(require(name)) == "editor,editor,editor,editor,image,external")
    package.loaded[name], activity.getPackageName, listed = ordinary, nil, original
    print("PASS extra source extensions open in the IDE and workbench")
end
scanFails = true
browser.update()
assert(fileListStatusBar.visibility == 0 and fileListStatus.label == "Couldn't open folder"
    and rowCallbacks.getItemCount() == #listed + 1, "a failed refresh must not look like an empty folder")
Bean.Path.this_dir = "/another"
browser.update()
assert(fileListStatusBar.visibility == 0 and rowCallbacks.getItemCount() == 0,
    "a failed navigation must not show another folder's files")
print("PASS file types, save failures, selection counts and directory scan failures use the browser's real entry points")

scanFails = false
do
    local icon = sourceDir .. "/icon.png"
    children["/projects"] = { sourceDir }
    Bean.Path.this_dir = "/projects"
    browser.update()
    local function expectIconUpdate()
        local count = #notifications
        browser.update()
        assert(#notifications == count + 1 and notifications[#notifications].method == "notifyItemChanged",
            "a project icon change must rebind only its existing row")
    end
    disk[icon] = true
    expectIconUpdate()
    iconMtime = iconMtime + 1
    expectIconUpdate()
    disk[icon] = nil
    expectIconUpdate()
    children["/projects"] = nil
end
local layoutFolder = sourceDir .. "/layout"
local editing = layoutFolder .. "/main.lua"
local redirect = sourceDir .. "/linked"
disk[editing], folders[layoutFolder], folders[redirect] = true, true, true
redirects[redirect] = "/outside"
children[sourceDir] = { layoutFolder, redirect }
children[layoutFolder] = { editing }
Bean.Path.this_dir = sourceDir
package.loaded["activities.main.Workspace"] = { readFileTree = function() return nil end }
local function bindRow(index)
    local view = { name = returnsSelf(), check = returnsSelf(), contents = returnsSelf(), more = returnsSelf(),
        row = returnsSelf(), disclosure = returnsSelf() }
    view.name.setText = function(value) view.title = value end
    local holder = { Tag = view, position = index }
    holder.getBindingAdapterPosition = function() return holder.position end
    rowCallbacks.onBindViewHolder(holder, index)
    return view, holder
end
local function chooseMode(label, previous)
    btnFileMore.onClick(btnFileMore)
    assert(menuGroup == 1 and menuItems[previous].checked, "the active browser mode is marked before changing it")
    assert(menuItems[label].onMenuItemClick())
end
browser.setWidePane(true)
assert(rowCallbacks.getItemCount() == 1 and bindRow(0).title == "layout", "scoped trees skip symlinks and the parent row")
bindRow(0).contents.onClick()
assert(bindRow(1).title == "main.lua" and Bean.Path.this_dir == sourceDir)
assert(require("mods.project.ProjectContext").snapshot().scopePath == sourceDir)
bindRow(1).contents.onClick()
assert(current == editing)
browser.refreshActiveFile(editing)
bindRow(0).contents.onClick()
assert(rowCallbacks.getItemCount() == 1)
btnFileLocate.onClick()
assert(revealed == 1 and bindRow(1).title == "main.lua")

bindRow(0).contents.onClick()
local readNow, completeRead = xTask
xTask = function(run, receive)
    completeRead = function() receive(run()) end
    return { cancel = noop }
end
revealed = nil
btnFileLocate.onClick()
assert(completeRead, "Locate is waiting for the folder read")
browser.refreshActiveFile(sourceDir .. "/other.lua")
completeRead()
assert(bindRow(1).title == "main.lua" and not revealed, "a late Locate loads rows without scrolling to the previous tab")
xTask = readNow
browser.refreshActiveFile(editing)

local menu, dirMenu = nil, public.dirMenu
public.dirMenu = function(path, _, options) assert(path == layoutFolder); menu = options end
browser.copyPaths({ sourceFile })
bindRow(0).more.onClick()
assert(menu.validate(layoutFolder))
local beforePaste = copyCount
menu.paste(layoutFolder)
assert(confirmationMessage == "Destination: " .. layoutFolder and copyCount == beforePaste)
redirects[layoutFolder] = "/outside"
confirm()
assert(copyCount == beforePaste and message == "Missing folder", "revalidate the captured destination after confirmation")
redirects[layoutFolder] = nil
menu.paste(layoutFolder)
confirm()
assert(copyCount == beforePaste + 1 and LuaFileUtil.lastCopyDestination == layoutFolder and Bean.Path.this_dir == sourceDir)

assert(filetab.visibility == 8, "the breadcrumb footer is hidden in the tree")
chooseMode("Folders", "Tree")
assert(rowCallbacks.getItemCount() == 3 and settings.editor_file_browser_mode == "directory"
    and filetab.visibility == 0 and fileCurrentDirectory.label == "project" and btnFileParent.label == "projects")
btnFileAncestors.onClick(btnFileAncestors)
assert(menuItems.Storage, "ancestors remain accessible from the bottom path")
chooseMode("Tree", "Folders")
assert(bindRow(1).title == "main.lua" and browser.treeExpansion(sourceDir)[1] == "layout")

browser.cutPaths({ editing }, sourceDir)
redirects[editing] = "/outside/main.lua"
local beforeGuardedMove = copyCount
browser.pasteClipboard()
confirm()
assert(copyCount == beforeGuardedMove and disk[editing] and message == "Done 0 / failed 1",
    "a redirected tree cut source must neither save, copy nor remove outside its original tree")
redirects[editing] = nil

chooseMode("Folders", "Tree")
motionEnabled = true
local oldRowCount = rowCallbacks.getItemCount()
local oldParent = bindRow(0)
xTask = function(run, receive)
    completeRead = function() receive(run()) end
    return { cancel = noop }
end
assert(browser.openDirectory(layoutFolder))
assert(fileCurrentDirectory.label == "layout" and btnFileParent.label == "project")
assert(rowCallbacks.getItemCount() == oldRowCount, "navigation holds the already drawn rows before the placeholder delay")
oldParent.contents.onClick()
assert(Bean.Path.this_dir == layoutFolder, "held rows cannot navigate or apply actions to the new directory")
completeRead()
xTask = readNow
btnFileParent.onClick(btnFileParent)
assert(Bean.Path.this_dir == sourceDir, "the visible parent in the footer navigates directly")
assert(slideOffsets[1] > 0 and slideOffsets[2] < 0 and #slideOffsets == 2)
local beforeRefresh = #notifications
xTask = function(run, receive)
    completeRead = function() receive(run()) end
    return { cancel = noop }
end
swipeRefresh.refreshing = true
browser.update()
assert(swipeRefresh.refreshing and not skeletonTimer, "a warm pull refresh keeps its indicator until loaded")
completeRead()
assert(not swipeRefresh.refreshing)
xTask = readNow
assert(#slideOffsets == 2 and #notifications == beforeRefresh, "an unchanged refresh leaves the rows in place")
motionEnabled = false
assert(browser.openDirectory(layoutFolder))
assert(#slideOffsets == 2, "directory transitions honor disabled animators")
chooseMode("Tree", "Folders")
folders[layoutFolder] = nil
children[sourceDir] = { redirect }
browser.update()
assert(Bean.Path.this_dir == layoutFolder, "tree refresh never changes the browsing directory")
chooseMode("Folders", "Tree")
assert(Bean.Path.this_dir == sourceDir and bindRow(0).title == "Parent folder",
    "return to the project root if the directory previously browsed is gone")
browser.setWidePane(false, 184)
assert(btnFileParent.visibility == 8 and btnFileNew.visibility == 8 and fileCurrentDirectory.label == "project")
btnFileAncestors.onClick(btnFileAncestors)
assert(menuItems.projects and menuItems.Storage, "compact path still exposes the immediate and earlier parents")
btnFileMore.onClick(btnFileMore)
assert(menuItems["New file"] and menuItems["New folder"], "compact header keeps creation in its menu")
assert(menuItems.Folders.order < menuItems["New file"].order and menuItems.Folders.order < menuItems.Select.order,
    "the two view choices come before ordinary menu actions")
browser.setWidePane(false, 264)
assert(btnFileParent.visibility == 0 and btnFileNew.visibility == 0)
print("PASS tree opening, locating, scoped targets, and retained expansion work through the shared browser")

do
    local sibling = sourceDir .. "/z.lua"
    folders[layoutFolder], disk[sibling] = true, true
    children[sourceDir] = { layoutFolder, sibling }
    chooseMode("Tree", "Folders")
    local branch = bindRow(0)
    local follower, holder = bindRow(1)
    assert(follower.title == "z.lua")
    browser.refreshActiveFile(sibling)
    local scheduledReveal, postNow = nil, mRecycler.postOnAnimation
    mRecycler.postOnAnimation = function(runnable) scheduledReveal = runnable end
    btnFileLocate.onClick()
    assert(scheduledReveal, "Locate defers the scroll to the next frame")
    local before = #notifications
    xTask = function(run, receive)
        completeRead = function() receive(run()) end
        return { cancel = noop }
    end
    branch.contents.onClick()
    assert(rowCallbacks.getItemCount() == 2 and fileListStatusBar.visibility == 8 and skeletonTimer,
        "waiting starts without inserting a loading row or message")
    assert(#notifications == before + 1 and notifications[before + 1].method == "notifyItemChanged"
        and notifications[before + 1].position == 0, "only the arrow row changes immediately")
    local timer = skeletonTimer
    skeletonTimer = nil
    timer.run()
    assert(rowCallbacks.getItemCount() == 3 and rowCallbacks.getItemViewType(1) ~= rowCallbacks.getItemViewType(2)
        and rowCallbacks.getPopupText(nil, 1) == "")
    assert(notifications[#notifications].method == "notifyItemRangeInserted"
        and notifications[#notifications].position == 1 and notifications[#notifications].count == 1)
    scheduledReveal.run()
    assert(revealed == 2, "Locate resolves its file after the branch changes the indices")
    mRecycler.postOnAnimation = postNow
    holder.position = 2 -- RecyclerView offsets an unaffected holder without rebinding it.
    follower.contents.onClick()
    assert(current == sibling, "a shifted holder opens its live file")
    branch.contents.onClick()
    assert(rowCallbacks.getItemCount() == 2 and notifications[#notifications].method == "notifyItemRangeRemoved")
    completeRead()
    assert(rowCallbacks.getItemCount() == 2, "the cancelled scan cannot replace the branch's placeholder")
    xTask = readNow
    chooseMode("Folders", "Tree")
end
print("PASS local tree notifications keep untouched holder clicks live across a slow expansion and collapse")

do
    local oldPath, newPath = sourceDir .. "/src", sourceDir .. "/lib"
    current, buffer = oldPath .. "/editing.lua", "unwritten input"
    local saveBlocked, renameCalls, shown, field = true, 0, nil, nil
    function EditorUtil.prepareFileOperation(action, args, token)
        assert(held and token == "editor-token" and action == "rename_file")
        assert(args.path == oldPath and args.new_path == newPath)
        if saveBlocked then error("save failed") end
        return { text = buffer }
    end
    function EditorUtil.finishFileOperation(snapshot, effects)
        assert(not held and snapshot.text == buffer)
        assert(effects.outcome == "committed" and effects.changes[1].path == oldPath)
        assert(effects.changes[2].path == newPath and effects.changes[2].afterKind == "dir")
        current = newPath .. "/editing.lua"
        return true
    end
    LuaFileUtil.child = function(parent, name) return parent .. "/" .. name end
    LuaFileUtil.renameWithin = function(path, name)
        assert(held and path == oldPath and name == "lib")
        renameCalls = renameCalls + 1
        return "ok"
    end
    res.layout = { dir_menu = "directory actions", dialog_fileinput = "name entry" }
    loadlayout = function(layout, views)
        if layout == "name entry" then
            field = { setHint = noop, setText = noop }
            views.file_name = field
        else
            shown = views
            for _, id in ipairs({"pathText", "nameText", "button_copy", "button_cut", "button_delete",
                "button_rename", "button_cdir", "button_cfile"}) do views[id] = returnsSelf() end
        end
        return {}
    end
    local function rename()
        dirMenu(oldPath, "src")
        shown.button_rename.onClick()
        field.text = "lib"
        confirm()
    end
    rename()
    assert(renameCalls == 0 and message == "Save failed" and buffer == "unwritten input")
    saveBlocked = false
    rename()
    assert(renameCalls == 1 and current == newPath .. "/editing.lua" and buffer == "unwritten input")
end
print("PASS directory rename protects edits before moving files and reconciles the tabs only after success")

local Paths = require "activities.main.FileBrowserPath"
local sameNames = Paths.describe("/storage/emulated/0/a/a/b", "/storage/emulated/0/", "Storage")
assert(sameNames.label == "b" and sameNames.parent.label == "a")
assert(sameNames.ancestors[1].label == "a" and sameNames.ancestors[1].path == "/storage/emulated/0/a"
    and sameNames.ancestors[2].label == "Storage")
assert(Paths.describe("/storage/emulated/0", "/storage/emulated/0", "Storage").parent == nil)
local external = Paths.describe("/other/folder", "/storage/emulated/0", "Storage")
assert(external.label == "folder" and external.parent.path == "/other" and external.ancestors[1].label == "/")
assert(Paths.describe("relative", "/storage/emulated/0", "Storage") == nil)
print("ALL-PASS")
