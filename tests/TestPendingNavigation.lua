local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local noop = function() end
package.loaded["mods.mcp.EditorBridge"] = { register = noop, unregister = noop, dispatch = noop }
_G["import"] = noop
local systemToast
bindClass = function(name)
  if name == "android.widget.Toast" then
    return { LENGTH_SHORT = 0, makeText = function(_, text)
      return { show = function() systemToast = text end }
    end }
  end
  if name == "com.androlua.adapter.ArrayListAdapter" then
    return function(_, logs) return { getCount = logs.size } end
  end
  return {}
end
res = { string = setmetatable({}, { __index = function(_, k) return k end }) }
local data = {}
this = {
  getSharedData = function(key, fallback) local v = data[key]; if v == nil then return fallback end; return v end,
  setSharedData = function(key, value) data[key] = value; return true end,
}
activity = { getLuaDir = function() return "/assets/activities/main" end }
local dialogs = {}
MaterialAlertDialogBuilder = function()
  local d = {}
  for _, method in ipairs({ "setTitle", "setMessage", "setAdapter", "setPositiveButton", "setNegativeButton", "setNeutralButton", "setOnCancelListener" }) do
    local name = method
    d[name] = function(value, callback) d[name .. "Value"] = value; d[name .. "Callback"] = callback; return d end
  end
  d.show = function() dialogs[#dialogs + 1] = d; return d end
  d.getListView = function() return nil end
  return d
end
package.loaded["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = MaterialAlertDialogBuilder
local nav = require "mods.utils.ActivityUtil"
assert(nav.path("editor") == "/assets/activities/main/MainActivity.lua")
activity.newActivity = function(_, path, args)
  assert(path == nav.path("editor") and args[1] == "/p")
end
assert(nav.openInitInEditor("/p", 4))
local initRequest = assert(nav.takePending())
assert(initRequest.action == "open_init" and initRequest.payload == "4\n/p/init.lua")
assert(nav.openInitInEditor("/p", nil, "nelua.json"))
assert(nav.takePending().payload == "/p/nelua.json")
assert(nav.openSettingsInEditor("/p"))
local settingsRequest = assert(nav.takePending())
assert(settingsRequest.action == "nelua_settings" and settingsRequest.payload == "/p")
assert(not nav.openInitInEditor("/p", nil, "../main.lua") and not nav.peekPending())
activity.newActivity = function() error("cannot open editor") end
assert(not nav.openInitInEditor("/p", 4) and not nav.peekPending())
assert(not nav.openSettingsInEditor("/p") and not nav.peekPending())
activity.newActivity = nil
for _, result in ipairs({ false, "nil", "throw" }) do
  assert(nav.setPending("open_agent_conv", "a"))
  local p = nav.peekPending()
  local calls = 0
  local function handle()
    calls = calls + 1
    if result == "throw" then error("failure") end
    if result == "nil" then return nil end
    return result
  end
  assert(not nav.consumePending(handle))
  assert(nav.peekPending().token == p.token and nav.peekPending().blocked)
  assert(not nav.consumePending(handle) and calls == 1, "failed navigation must not auto-replay")
  assert(not nav.consumePending(handle, nav.peekPending(), true) and calls == 2)
  assert(nav.consumePending(function() return true end, nav.peekPending(), true))
  assert(nav.peekPending() == nil)
end
nav.setPending("open_file", "/p/main.lua")
local p = nav.peekPending()
assert(nav.consumePending(function()
  nav.setPending("open_file", "/p/main.lua") -- identical replacement, different identity
  return true
end))
assert(nav.peekPending() and nav.peekPending().token ~= p.token)
assert(not nav.ackPending(p))
assert(not nav.consumePending(function() error("must not run") end, p))
p = nav.peekPending()
assert(not nav.consumePending(function() nav.setPending("open_file", "/p/new.lua"); return false end))
assert(not nav.peekPending().blocked and nav.peekPending().payload == "/p/new.lua")
assert(not nav.ackPending(p))
assert(nav.takePending().payload == "/p/new.lua" and not nav.peekPending())
data._nav_pending_v1 = "open_agent_conv\nlegacy\nbody"
p = assert(nav.peekPending())
assert(p.action == "open_agent_conv" and p.payload == "legacy\nbody")
assert(nav.consumePending(function() return true end) and nav.peekPending() == nil)
data._nav_pending_v1 = "\30nav2:old\n1\nopen_file\n/p/main.lua"
p = nav.peekPending()
assert(p.expired)
local called = false
local ok, reason = nav.consumePending(function() called = true; return true end)
assert(not ok and reason == "expired" and not called and nav.peekPending().blocked)
assert(nav.consumePending(function() called = true; return true end, nav.peekPending(), true) and called)
print("PASS actual ActivityUtil success-only ack, legacy compatibility, expiry, explicit retry and concurrent replacements")

-- Exercise MainActivity's actual callbacks, not a duplicate of the handler.
local back, opened, currentFile, loadSucceeds, chatResult, switched
opened, switched = 0, 0
currentFile, loadSucceeds, chatResult = "/p/old.lua", false, false
android = { R = { string = { cancel = "cancel" } } }
GravityCompat = { START = 1 }
File = function(path)
  return { isFile = function() return path == "/p/main.lua" or path == "/p/init.lua" or path == "/p/nelua.json" end,
    isDirectory = function() return path == "/p" or path == "/other" end }
end
package.loaded["java.io.File"] = File
package.loaded["androidx.core.view.GravityCompat"] = GravityCompat
package.loaded["androidx.appcompat.widget.PopupMenu"] = {}
local editor = { applyEditorPrefs = noop, refreshCleanInit = noop, currentFile = function() return currentFile end,
  save = function() return true end, load = function(path) if loadSucceeds then currentFile = path end end }
package.loaded["mods.utils.EditorUtil"] = editor
local init = { Actions = { snack = noop }, initBar = noop, initFunctionTab = noop, applyTabletMode = noop }
package.loaded.environment = true
package.loaded["activities.main.Init"] = init
package.loaded["mods.utils.AppInit"] = {}
package.loaded["mods.utils.RunKeyConfig"] = {}
package.loaded["mods.agent.ConversationStore"] = {
  invalidate = noop, get = function(id) if id == "exists" then return {} end end,
}
package.loaded["mods.agent.ChatUI"] = {
  openConversation = function() opened = opened + 1; if chatResult == "throw" then error("unavailable") end; return chatResult end,
  show = function() return chatResult end,
}
package.loaded["mods.utils.PathManager"] = { updateDir = function(path) Bean.Path.this_dir = path; switched = switched + 1 end }
_G["import"] = function(name)
  if name == "mods.utils.ActivityUtil" then ActivityUtil = nav end
  if name == "mods.utils.EditorUtil" then EditorUtil = editor end
end
this.themeUtil = {}
this.addOnBackPressedCallback = function(fn) back = fn end
activity.invalidateOptionsMenu = noop
Bean = { Path = { this_dir = "/p" } }
filetab = { setPath = noop }
MainActivity = { RecyclerView = { update = noop } }
assert(loadfile(assets .. "activities/main/MainActivity.lua"))()
nav.setPending("open_agent_conv", "gone")
onResume()
assert(nav.peekPending().blocked and opened == 1 and #dialogs == 1)
onResume()
assert(opened == 1 and #dialogs == 1)
assert(onResult("child", "open_agent_conv", "gone") == false and opened == 1)
chatResult = true
dialogs[1].setPositiveButtonCallback()
assert(opened == 2 and nav.peekPending() == nil)

nav.setPending("open_file", "/p/main.lua")
onResume()
assert(nav.peekPending() and currentFile == "/p/old.lua", "void load failure must not count as success")
loadSucceeds = true
dialogs[#dialogs].setPositiveButtonCallback()
assert(nav.peekPending() == nil and currentFile == "/p/main.lua")

local locatedLine
editor.goToSourceLine = function(line) locatedLine = line end
local sourceLocation = nav.initSourcePayload("/p/init.lua", 4)
nav.setPending("open_init", sourceLocation)
onResume()
assert(locatedLine == 4 and currentFile == "/p/init.lua" and nav.peekPending() == nil)
local settingsRoot
init.Actions.openProjectSettings = function(root) settingsRoot = root; return true end
nav.setPending("nelua_settings", "/p")
onResume()
assert(settingsRoot == "/p" and not nav.peekPending())
nav.setPending("open_file", "/p/main.lua")
onResume()
assert(currentFile == "/p/main.lua", "existing plain file routes still work")

for _, scenario in ipairs({
  { "open_file", "/missing.lua", "navigation_file_missing" },
  { "open_agent_conv_switch", "/missing\nexists", "navigation_project_missing" },
  { "open_agent_conv_switch", "/other\ngone", "navigation_conversation_missing" },
}) do
  nav.setPending(scenario[1], scenario[2]); onResume()
  local d = dialogs[#dialogs]
  assert(d.setMessageValue == scenario[3] and nav.peekPending().blocked)
  d.setNegativeButtonCallback()
  assert(nav.peekPending() == nil)
end
assert(switched == 0, "missing targets must not mutate project scope")
chatResult = "throw"
nav.setPending("open_agent_conv", "exists"); onResume()
assert(nav.peekPending().blocked)
dialogs[#dialogs].setNegativeButtonCallback()
nav.setPending("open_file", "/p/main.lua")
p = nav.peekPending()
chatResult = true
assert(onResult("legacy", "open_agent_conv", "exists"))
assert(nav.peekPending().token == p.token, "direct results must not clear unrelated pending")
nav.takePending()
local resultArgs
this.result = function(args) resultArgs = args end
nav.finishWith("open_agent_conv", "exists")
p = nav.peekPending()
assert(resultArgs[1] == p.action and resultArgs[2] == p.payload and resultArgs[3] == p.id)
onResume()
assert(nav.peekPending() == nil)
local before = opened
assert(onResult("child", resultArgs[1], resultArgs[2], resultArgs[3]))
assert(opened == before and nav.peekPending() == nil, "late onResult must not replay acknowledged navigation")
nav.setPending("open_file", "/p/main.lua")
p = nav.peekPending()
assert(not onResult("stale", "open_agent_conv", "exists", "old-id"))
assert(nav.peekPending().token == p.token and opened == before)
local layoutResult
init.Actions.applyLayoutEdit = function(...) layoutResult = { ... }; return true end
assert(onResult("layouthelper", "apply_layout_edit", "/p/main.lua", "ticket", "version", "candidate"))
assert(table.concat(layoutResult, "/") == "layouthelper//p/main.lua/ticket/version/candidate")
assert(nav.peekPending().token == p.token, "layout results must not replace a pending navigation")
print("PASS actual MainActivity verifies destination, preserves failed requests, gives retry/dismiss feedback and validates scope")
nav.takePending()
local refreshCount, saves = 0, 0
MainActivity.RecyclerView.update = function() refreshCount = refreshCount + 1 end
editor.save = function() saves = saves + 1 return false end
nav.setPending("open_project", "/p")
onResume()
assert(nav.peekPending().blocked and switched == 0 and saves == 1,
  "creator open must save before changing project scope")
editor.save = function() saves = saves + 1 return true end
dialogs[#dialogs].setPositiveButtonCallback()
assert(not nav.peekPending() and switched == 1 and currentFile == "/p/main.lua")
local previousScope = Bean.Path.this_dir
local previousSaves, previousRefresh = saves, refreshCount
nav.setPending("project_created", "/other")
p = nav.peekPending()
onResume()
assert(not nav.peekPending() and Bean.Path.this_dir == previousScope and saves == previousSaves)
assert(refreshCount == previousRefresh + 1, "creation without opening only refreshes the file list")
assert(onResult("creator", "project_created", "/other", p.id))
assert(refreshCount == previousRefresh + 1, "late creator result is deduplicated")
nav.setPending("open_file", "/p/main.lua")
p = nav.peekPending()
assert(not onResult("creator", "open_project", "/p"))
assert(nav.peekPending().token == p.token and switched == 1)
print("PASS creator results preserve save guard, scope, pending ownership and deduplication")

-- Exercise the actual result handler and private draft store with a deterministic file bridge.
local copied, launched, changes, reloaded, notified, location = nil, nil, 0, 0, nil, nil
local draftFiles, payloads, sequence, nextTicket = {}, {}, 0, 0
local function draftFile(parent, child)
  local path = child and (parent.getPath() .. "/" .. child) or parent
  local function listFiles()
    local entries, count = {}, 0
    for file in pairs(draftFiles) do
      if file:sub(1, #path + 1) == path .. "/" and not file:sub(#path + 2):find("/", 1, true) then
        entries[count], count = draftFile(file), count + 1
      end
    end
    return setmetatable(entries, { __len = function() return count end })
  end
  return { getPath = function() return path end, getName = function() return path:match("[^/]+$") end,
    getCanonicalPath = function() return path:gsub("^/Alias/", "/Projects/") end,
    lastModified = function() return draftFiles[path].modified end,
    isFile = function() return draftFiles[path] ~= nil end,
    exists = function() return draftFiles[path] ~= nil or #listFiles() > 0 end,
    delete = function() draftFiles[path] = nil; return true end, listFiles = listFiles }
end
local originalOpen, java = io.open, luajava
io.open = function(path, mode)
  if path:sub(1, 9) ~= "/private/" then return originalOpen(path, mode) end
  local file = draftFiles[path]
  if file then return { read = function() return file.text end, close = noop } end
end
package.loaded.json = {
  encode = function(record)
    sequence = sequence + 1
    local text = tostring(sequence)
    payloads[text] = record
    return text
  end,
  decode = function(text)
    local record = {}
    for key, value in pairs(assert(payloads[text])) do record[key] = value end
    return record
  end,
}
luajava = {
  newInstance = function(name, ...)
    if name == "java.lang.String" then return java.newInstance(name, ...) end
    return {}
  end,
  kotlinObject = function(name)
    assert(name == "com.nekolaska.io.LuaFileUtil")
    return { replaceText = function(path, text)
      draftFiles[path] = { text = text, modified = sequence }
      return true
    end }
  end,
  bindClass = function(name)
    if name == "java.util.UUID" then return { randomUUID = function()
      nextTicket = nextTicket + 1
      return "unique-layout-ticket-" .. nextTicket
    end } end
    if name == "java.io.File" then return draftFile end
    if name == "com.nekolaska.editor.NeLuaConfig" then return { present = function() return false end } end
    if name == "java.security.MessageDigest" then return java.bindClass(name) end
    assert(name == "android.content.ClipData")
    return { newPlainText = function(_, value) return value end }
  end,
}
activity.getSystemService = function() return { setPrimaryClip = function(value) copied = value end } end
activity.getFilesDir = function() return draftFile("/private") end
activity.newActivity = function(_, name, args) launched = { name = name, args = args } end
MainActivity.Public = { snack = function(value) notified = value end }
package.loaded["mods.project.RunLauncher"] = {}
for _, imported in ipairs({ "android.content.Intent", "android.content.ComponentName",
  "android.animation.AnimatorSet", "android.animation.ObjectAnimator" }) do
  package.loaded[imported] = {}
end
Bean.Path.app_root_pro_dir = "/Projects"
currentFile = "/Projects/Example/res/layout/main.lua"
local editorSession = require "mods.editor.EditorSession"
editorSession.setCurrent(currentFile)
local binding = editorSession.identity()
local DraftStore = require "activities.layouthelper.LayoutDraftStore"
local function openDraft(ticket) return DraftStore.open(activity, currentFile, ticket) end
local function draft(text) return { version = "before", text = text } end
local older = openDraft("older-ticket")
assert(older.write(draft("older candidate"), {}))
local reopened = DraftStore.open(activity, "/Alias/Example/res/layout/main.lua", "new-ticket")
local recovered = assert(reopened.read())
assert(recovered.ticket == "older-ticket" and recovered.session.text == "older candidate" and not reopened.read(true))
assert(not DraftStore.open(activity, currentFile .. ".new", "other-path").read())
assert(older.write(draft("updated by older activity"), {}))
assert(not reopened.clear(recovered) and reopened.clear())
assert(reopened.read().session.text == "updated by older activity", "a stale cleanup cannot remove another activity's record")
local outcome = "busy"
editor.captureLayoutEdit = function() return binding end
editor.applyLayoutEdit = function(snapshot, version, text)
  assert(snapshot == binding and version == "before" and text == "candidate")
  changes = changes + 1
  if outcome ~= "refresh_pending" then return false, outcome end
  return true, "refresh_pending", "published"
end
editor.reloadLayoutEdit = function(snapshot, version, acceptNewer)
  assert(snapshot == binding and version == "published")
  reloaded = reloaded + 1
  if not acceptNewer then return false, "disk changed", "version_changed" end
  return true
end
editor.openLayoutSource = function(snapshot, version, line)
  assert(snapshot == binding and version == "before" and line == 7)
  location = line
  return true
end
init.Actions.applyLayoutEdit = nil
local actions = assert(loadfile(assets .. "activities/main/Actions.lua"))()
do
  local count = 0
  activity.logs = { size = function() return count end, clear = function() count = 0 end }
  actions.openLogs()
  assert(notified == "logs: 0" and not systemToast, "empty editor logs use the editor snackbar")
  count = 1
  actions.openLogs()
  dialogs[#dialogs].setNegativeButtonCallback()
  assert(count == 0 and notified == "logs_cleared" and not systemToast, "clearing editor logs uses the same snackbar")
  nav.showLog(activity)
  assert(systemToast == "logs: 0", "callers without an in-page notifier still use Toast")
end
init.Actions.applyLayoutEdit = actions.applyLayoutEdit
init.Actions.openLayoutSource = actions.openLayoutSource
init.Actions.openLayoutString = actions.openLayoutString
local name = nav.path("layouthelper")
assert(onResult(name, "apply_layout_edit", currentFile, "old-ticket", "before", "candidate"))
local issue = dialogs[#dialogs]
assert(changes == 0 and issue.setMessageValue == "layout_helper_source_changed" and not issue.setNeutralButtonCallback)
issue.setPositiveButtonCallback()
assert(copied == "candidate" and nav.peekPending().token == p.token)
actions.openLayoutHelper()
assert(launched.name == name and launched.args[1] == currentFile and launched.args[2] == "/Projects/Example")
local ticket = launched.args[3]
local submitted = openDraft(ticket)
assert(submitted.write(draft("candidate"), {}))
assert(onResult(name, "apply_layout_edit", currentFile, ticket, "before", "candidate"))
issue = dialogs[#dialogs]
assert(changes == 1 and issue.setMessageValue == "file_ops_busy"
  and issue.setNeutralButtonValue == "layout_helper_retry_apply" and submitted.read(true))
local retry = issue.setNeutralButtonCallback
outcome = "refresh_pending"
retry()
issue = dialogs[#dialogs]
assert(changes == 2 and issue.setMessageValue == "layout_helper_published_reload"
  and not submitted.read(true) and older.read(true), "clear only the published ticket, even when refresh must wait")
local originalReload = issue.setNeutralButtonCallback
issue.setPositiveButtonCallback()
local saveLayout = editor.save
local reopenSaves = 0
editor.save = function() reopenSaves = reopenSaves + 1; return false end
actions.openLayoutHelper()
editor.save = saveLayout
local reopenedIssue = dialogs[#dialogs]
assert(reopenedIssue ~= issue and launched.args[3] == ticket and reloaded == 0 and reopenSaves == 0
  and reopenedIssue.setMessageValue == "layout_helper_published_reload")
reopenedIssue.setNeutralButtonCallback()
local newerIssue = dialogs[#dialogs]
assert(reloaded == 1 and newerIssue.setMessageValue == "layout_helper_disk_changed"
  and newerIssue.setNeutralButtonValue == "layout_helper_reload_latest")
newerIssue.setNeutralButtonCallback()
originalReload()
assert(reloaded == 2 and notified == "layout_helper_reloaded_latest")
retry()
assert(onResult(name, "apply_layout_edit", currentFile, ticket, "before", "candidate"))
assert(changes == 2, "after publication neither an old retry nor a duplicate result can write again")

actions.openLayoutHelper()
ticket = launched.args[3]
assert(onResult(name, "apply_layout_edit", currentFile, ticket, "before", "candidate"))
assert(changes == 2 and dialogs[#dialogs].setMessageValue == "layout_helper_draft_unavailable")
actions.openLayoutHelper()
ticket = launched.args[3]
submitted = openDraft(ticket)
assert(submitted.write(draft("candidate"), {}))
outcome = "stale"
assert(onResult(name, "apply_layout_edit", currentFile, ticket, "before", "candidate"))
assert(changes == 3 and submitted.read(true) and dialogs[#dialogs].setMessageValue == "layout_helper_apply_conflict_draft")
assert(not dialogs[#dialogs].setNeutralButtonCallback, "a source conflict must not offer to write again")
editor.save = function() return false end
actions.openLayoutHelper()
assert(launched.name == name and launched.args[1] == currentFile and not launched.args[3], "draft recovery stays available after a save conflict")
editor.save = function() return true end

actions.openLayoutHelper()
ticket = launched.args[3]
submitted = openDraft(ticket)
assert(submitted.write(draft("candidate"), {}))
assert(onResult(name, "layout_source_location", currentFile, "old-ticket", "before", "7"))
assert(not location and notified == "layout_helper_source_location_stale")
assert(onResult(name, "layout_source_location", currentFile, ticket, "before", "7"))
assert(location == 7 and changes == 3 and submitted.read(true) and nav.peekPending().token == p.token)

local resourceJumps = 0
editor.openLayoutString = function(snapshot, version, project, language, key, displayed)
  assert(snapshot == binding and version == "before" and project == "/Projects/Example")
  assert(language == "ja" and key == "submit" and displayed == "送信")
  resourceJumps = resourceJumps + 1
  return true
end
actions.openLayoutHelper()
ticket = launched.args[3]
submitted = openDraft(ticket)
assert(submitted.write(draft("candidate"), {}))
assert(onResult(name, "layout_string_location", currentFile, "old-ticket", "before", "submit", "ja", "送信"))
assert(resourceJumps == 0 and nav.peekPending().token == p.token)
for _ = 1, 2 do
  assert(onResult(name, "layout_string_location", currentFile, ticket, "before", "submit", "ja", "送信"))
end
assert(resourceJumps == 1 and changes == 3 and submitted.read(true) and nav.peekPending().token == p.token)
io.open = originalOpen
print("PASS layout delivery preserves busy/conflicting drafts, only clears a committed ticket, and routes source location independently")

-- Editor startup uses both intent arguments without writing a new pending slot.
do
  local project = "/Projects/New # %20"
  local entry, existing = project .. "/main.lua", project .. "/init.lua"
  File = function(path)
    return { isDirectory = function() return path == project end,
      isFile = function() return path == entry or path == existing end }
  end
  package.loaded["java.io.File"] = File
  R = { style = { Theme_NeLuaJ_Material3_NoActionBar_ActionOverlay = 1 } }
  res.layout = { main_layout = "editor" }
  activity.setTheme, activity.dynamicColor = noop, noop
  activity.setContentView = function() return activity end
  activity.setSupportActionBar = function() return activity end
  activity.getSupportActionBar = function() return noop end
  activity.getWindow = function() return { setSoftInputMode = noop } end
  this.checkStoragePermission = function() return true end
  package.loaded["mods.utils.AppInit"].prepareDirs = noop
  package.loaded["mods.utils.SystemBars"] = { apply = noop }
  this.themeUtil.getColorBackground = function() return 0 end
  for _, name in ipairs({ "initView", "initView2", "initBar", "initFunctionTab", "initCheck", "restoreLastFile" }) do
    init[name] = function() return init end
  end
  local savedFile, editorLoads = nil, 0
  package.loaded["activities.main.Workspace"] = { restoreCurrent = function()
    assert(Bean.Path.this_dir == project, "the project directory must own workspace restoration")
    if savedFile then currentFile = savedFile end
  end }
  editor.load = function(path) editorLoads = editorLoads + 1; currentFile = path end
  local function start(...)
    Bean.Path.this_dir, currentFile = Bean.Path.app_root_pro_dir, ""
    assert(loadfile(assets .. "activities/main/MainActivity.lua"))(project, ...)
    onCreate()
  end
  start(entry)
  assert(currentFile == entry and editorLoads == 1, "creator startup: file " .. tostring(currentFile)
    .. ", directory " .. tostring(Bean.Path.this_dir) .. ", loads " .. editorLoads)
  assert(nav.peekPending().token == p.token, "creator startup must keep the unrelated pending request")
  start()
  assert(currentFile == "" and editorLoads == 1, "an ordinary open cannot force main.lua")
  savedFile = existing
  start(entry)
  assert(currentFile == existing and editorLoads == 1, "recreating the editor must restore the active file")
  start()
  assert(currentFile == existing and nav.peekPending().token == p.token)
end
print("PASS creator startup opens main.lua while preserving restored workspaces and pending ownership")
print("ALL-PASS")
