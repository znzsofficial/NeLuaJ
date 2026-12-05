local ASSETS = ASSETS or "app/src/main/assets/"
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
local animations = { play = returnsSelf, setDuration = returnsSelf, start = noop }
bindClass = function(name)
    if name == "android.animation.AnimatorSet" then return function() return animations end end
    return { ofFloat = noop }
end
local held, busy = false, false
luajava = { newInstance = returnsSelf, kotlinObject = function(name)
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
this = { themeUtil = returnsSelf(), getImageLoader = noop, dpToPx = noop }
res = { drawable = function(name) return { name = name, setBounds = noop } end, string = {
    file_cut_ok = "Cut %d", file_paste_ok = "Done %d / failed %d", file_ops_busy = "Busy",
    file_cut_pending = "Original target %s", media_delete_n = "Delete %d?",
    media_delete_result = "Deleted %d / failed %d", delete = "Delete",
} }
R = { layout = {} }
android = { R = { string = {} } }
mRecycler, swipeRefresh = returnsSelf(), returnsSelf()
fileNormalBar, fileSelectBar, btnFileSelect, btnFilePaste = returnsSelf(), returnsSelf(), returnsSelf(), returnsSelf()
filetab = returnsSelf()
RecyclerView, LinearLayoutManager, LayoutInflater = {}, noop, { from = noop }
local rowCallbacks
PopupRecyclerAdapter = setmetatable({ PopupCreator = function(callbacks) return callbacks end }, {
    __call = function(_, _, callbacks)
        rowCallbacks = callbacks
        return returnsSelf()
    end,
})
xTask = function(run, receive) receive(run()) end
Bean = { Path = { this_dir = "/dest", system_root = "/", app_root_pro_dir = "/projects" } }

local sourceDir, sourceFile = "/projects/project", "/projects/standalone.lua"
local activePath = sourceDir .. "/editing.lua"
local disk = { [sourceFile] = true, [sourceDir] = true, [activePath] = true }
local listed = {}
File = function(path)
    return {
        exists = function() return disk[path] == true end,
        canRead = function() return true end,
        getParent = function() return "/" end,
        listFiles = function()
            local index = 0
            return function()
                index = index + 1
                local entry = listed[index]
                if not entry then return end
                return index, {
                    getPath = function() return entry end,
                    getName = function() return entry:match("[^/]+$") end,
                    isDirectory = function() return entry == sourceDir end,
                }
            end
        end,
    }
end
local confirm
MaterialAlertDialogBuilder = function()
    local dialog = returnsSelf()
    dialog.setPositiveButton = function(_, fn) confirm = fn; return dialog end
    return dialog
end

local current, buffer, saves, closes = activePath, "user input", 0, {}
mLuaEditor = { getText = function() return { toString = function() return buffer end } end }
EditorUtil = {
    currentFile = function() return current end,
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
    ["com.androlua.LuaTarget"] = {},
    ["android.content.Intent"] = {},
    ["android.webkit.MimeTypeMap"] = {},
    ["android.net.Uri"] = {},
    ["androidx.core.view.GravityCompat"] = {},
    ["android.view.LayoutInflater"] = LayoutInflater,
    ["androidx.recyclerview.widget.RecyclerView"] = RecyclerView,
    ["androidx.recyclerview.widget.LinearLayoutManager"] = LinearLayoutManager,
    ["github.znzsofficial.adapter.PopupRecyclerAdapter"] = PopupRecyclerAdapter,
    ["github.znzsofficial.adapter.LuaCustRecyclerHolder"] = {},
    ["com.nekolaska.internal.FileItemHolder"] = {},
    ["android.util.TypedValue"] = {},
    ["com.google.android.material.snackbar.Snackbar"] = {},
    ["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = MaterialAlertDialogBuilder,
    ["mods.utils.EditorUtil"] = EditorUtil,
    ["mods.utils.ActivityUtil"] = {},
}) do
    package.loaded[name] = imported
end
local copyCount, finishCount = 0, 0
LuaFileUtil = {
    copyNewChild = function(source)
        assert(held)
        if source == sourceDir then assert(saves == 1, "dirty editor saved before the directory copy") end
        copyCount = copyCount + 1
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
browser.init()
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
local opened, external = {}, {}
EditorUtil.load = function(path)
    assert(EditorUtil.fromRecy)
    opened[#opened + 1] = path
end
this.openFile = function(path) external[#external + 1] = path end
package.loaded["activities.main.Init"] = { isTabletMode = function() return true end }
browser.update()
for position, path in ipairs(listed) do -- row 0 is the parent directory
    local view = { name = returnsSelf(), check = returnsSelf(), contents = returnsSelf() }
    local icon
    view.name.setCompoundDrawables = function(drawable) icon = drawable and drawable.name end
    rowCallbacks.onBindViewHolder({ bind = function() return view end }, position)
    assert(icon == "file_java", "expected Java icon for " .. path)
    view.contents.onClick()
end
assert(table.concat(opened, ",") == "/dest/A.java,/dest/B.JAVA")
assert(table.concat(external, ",") == "/dest/C.class,/dest/D.jar")
print("PASS Java source opens in the editor while files sharing its icon still open externally")
print("ALL-PASS")
