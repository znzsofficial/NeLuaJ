-- Run the real dialogs and recycler bindings with a small Android host double.
local dialogs, jobs, loadedImages, clips = {}, {}, {}, {}
local function widget(layout)
  local view = { layout = layout, children = {}, visibility = layout.visibility or 0, enabled = true, text = layout.text }
  for _, field in ipairs({ "Background", "TextColor", "Visibility", "Enabled", "Selected", "ContentDescription",
      "CardBackgroundColor", "LayoutManager", "Adapter", "OnClickListener" }) do
    local property = field:sub(1, 1):lower() .. field:sub(2)
    view["set" .. field] = function(value) view[property] = value end
  end
  view.setText = function(text)
    view.text = text
    if view.watcher then view.watcher.afterTextChanged(text) end
  end
  view.addTextChangedListener = function(watcher) view.watcher = watcher end
  view.addView = function(child) view.children[#view.children + 1] = child end
  view.removeAllViews = function() view.children = {} end
  view.requestFocus = function() view.hasFocus = true end
  return view
end

function loadlayout(layout, ids)
  ids = ids or {}
  local view = widget(layout)
  if layout.id then ids[layout.id] = view end
  for index = 2, #layout do view.addView(loadlayout(layout[index], ids)) end
  view.ids = ids
  return view
end

local function newDialog()
  local d = { buttons = {}, shown = false }
  for _, item in ipairs({ "Title", "View", "Message", "OnShowListener", "OnDismissListener" }) do
    d["set" .. item] = function(value) d[item] = value; return d end
  end
  for name, index in pairs({ Positive = -1, Negative = -2, Neutral = -3 }) do
    d["set" .. name .. "Button"] = function(label, action)
      local button = widget({ text = label })
      d.buttons[index] = button
      button.onClickListener = function() if action then action(d) end; d.dismiss() end
      return d
    end
  end
  d.setSingleChoiceItems = function(labels, checked, action)
    d.labels, d.checked, d.choose = labels, checked, function(index) action(d, index) end
    return d
  end
  d.getButton = function(index) return d.buttons[index] end
  d.getWindow = function() return { setSoftInputMode = function(mode) d.inputMode = mode end } end
  d.create = function() return d end
  d.isShowing = function() return d.shown end
  d.show = function() d.shown = true; dialogs[#dialogs + 1] = d; if d.OnShowListener then d.OnShowListener() end end
  d.dismiss = function() d.shown = false; if d.OnDismissListener then d.OnDismissListener() end end
  return d
end

local function listAdapter(_, data, row)
  local adapter = { data = data }
  adapter.setDataBinder = function(binder) adapter.binder = binder end
  adapter.notifyItemRangeInserted = function() end
  adapter.notifyItemRangeRemoved = function() end
  adapter.notifyItemRangeChanged = function() end
  adapter.bind = function(index)
    local ids = {}
    loadlayout(row, ids)
    adapter.binder(ids, assert(data[index]))
    return ids
  end
  return adapter
end

local canonicalPaths, configFile = {}
local function javaFile(path)
  return { path = path, getCanonicalFile = function() return javaFile(canonicalPaths[path] or path) end,
    getPath = function() return path end, getParent = function() return path:match("^(.*)/[^/]+$") end,
    getParentFile = function() return javaFile(path:match("^(.*)/[^/]+$")) end,
    getName = function() return path:match("([^/]+)$") end,
    isFile = function() return path == configFile or path:match("%.lua$") ~= nil end,
    equals = function(other) return other.path == path end,
    isDirectory = function() return not path:match("%.lua$") end, canRead = function() return true end }
end

local function jsonObject(value)
  assert(type(value) == "table")
  return {
    optString = function(key, fallback) return value[key] or fallback end,
    optLong = function(key, fallback) return value[key] or fallback end,
    optBoolean = function(key, fallback) if value[key] ~= nil then return value[key] end; return fallback end,
    has = function(key) return value[key] ~= nil end,
    isNull = function(key) return value[key] == nil end,
    optJSONArray = function(key)
      local arr = value[key]
      if arr then return { length = function() return #arr end, optJSONObject = function(index) return jsonObject(arr[index + 1]) end } end
    end,
  }
end
local state, started, stops, rotations, activations = { recent = {} }, nil, 0, 0, 0
local runtime = {
  status = function() return "current" end,
  start = function(_, path, _, writable, auth)
    started = { path = path, writable = writable, auth = auth }
    activations = activations + 1
    state = { running = true, activationId = tostring(activations), projectRoot = path, writable = writable, requireToken = auth,
      endpoint = "http://127.0.0.1:8765/mcp", recent = { { tool = "read_file", success = true, time = 1000 } } }
    return "current"
  end,
  stop = function() stops = stops + 1; state.running = false end,
  connectionValue = function(expected, token)
    if state.running and state.activationId == expected and not state.authorizationRevoked then
      return token and "fixture-token" or "OpenCode fixture"
    end
    return ""
  end,
  rotateTokenIfCurrent = function(expected)
    if state.running and state.activationId == expected then rotations = rotations + 1 end
    return "current"
  end,
}
runtime.stopIfCurrent = function(expected)
  if not state.running or state.activationId ~= expected then return nil end
  runtime.stop()
  return state.authorizationRevoked == true
end

local monospace = {}
local classes = {
  ["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = newDialog,
  ["com.androlua.adapter.LuaRecyclerAdapter"] = listAdapter,
  ["androidx.recyclerview.widget.LinearLayoutManager"] = function()
    local manager = {}
    manager.scrollToPosition = function(index) manager.index = index end
    return manager
  end,
  ["android.text.TextWatcher"] = function(watcher) return watcher end,
  ["android.view.WindowManager$LayoutParams"] = { SOFT_INPUT_ADJUST_RESIZE = 16, SOFT_INPUT_STATE_ALWAYS_HIDDEN = 3 },
  ["androidx.core.view.ViewCompat"] = { setAccessibilityHeading = function(view, value) view.heading = value end },
  ["org.json.JSONObject"] = function(raw) assert(raw == "current"); return jsonObject(state) end,
  ["java.io.File"] = javaFile,
  ["com.nekolaska.editor.NeLuaConfig"] = { present = function(root) return root .. "/nelua.json" == configFile end },
  ["android.graphics.Typeface"] = { MONOSPACE = monospace },
  ["android.graphics.drawable.GradientDrawable"] = setmetatable({ OVAL = 1 }, {
    __call = function() return { setShape = function() end, setColor = function() end } end,
  }),
  ["android.content.ClipData"] = { newPlainText = function(_, value)
    local clip = { value = value }
    clip.getDescription = function() return { setExtras = function(extras) clip.sensitive = extras.sensitive end } end
    return clip
  end },
  ["android.os.PersistableBundle"] = function()
    local extras = {}
    extras.putBoolean = function(key, value) assert(key == "android.content.extra.IS_SENSITIVE"); extras.sensitive = value end
    return extras
  end,
}
luajava = {
  bindClass = function(name) return classes[name] or name end,
  kotlinObject = function(name) assert(name == "com.nekolaska.mcp.server.McpRuntime"); return runtime end,
}
android = { R = { string = { cancel = 1 }, attr = { selectableItemBackground = 2 } } }
Bean = { Path = { app_root_pro_dir = "/projects", agent_root_dir = "/agents" } }
res = { string = setmetatable({}, { __index = function(_, key) return key end }), drawable = function(name) return name end }
res.string.mcp_project_folder = "Folder: %s"
res.string.mcp_adb = "adb forward tcp:8765 tcp:8765"
local allowed, requested = false, 0
this = { themeUtil = setmetatable({}, { __index = function(_, key) return function() return key end end }),
  checkStoragePermission = function() return allowed end,
  requestStoragePermission = function() requested = requested + 1 end }
activity = {
  isFinishing = function() return false end, isDestroyed = function() return false end,
  obtainStyledAttributes = function() return { getResourceId = function() return 3 end, recycle = function() end } end,
  getApplicationContext = function() return {} end,
  loadImage = function(name, view) loadedImages[#loadedImages + 1] = name; view.icon = name end,
  getSystemService = function(service)
    assert(service == "clipboard")
    return { setPrimaryClip = function(clip) clips[#clips + 1] = clip end }
  end,
}
xTask = function(work, done, dispatcher)
  assert(dispatcher == "io")
  jobs[#jobs + 1] = function() done(work()) end
end
local projects = {
  { name = "alpha", appName = "Demo", pkg = "test.alpha", path = "/projects/alpha", icon = "/projects/alpha/icon.png" },
  { name = "beta", appName = "Demo", pkg = "test.beta", path = "/projects/beta" },
}
local scan = { status = "ready", projects = projects }
package.loaded["mods.project.HomeProjects"] = {
  scan = function(root) assert(root == "/projects"); return scan end,
  filter = function(rows, query)
    if query == "" then return rows end
    local matches = {}
    for _, row in ipairs(rows) do
      if (row.name .. row.appName .. row.pkg):lower():find(query:lower(), 1, true) then matches[#matches + 1] = row end
    end
    return matches
  end,
}

local S = res.string
local Panel = require("mods.mcp.ServerUi")
local function click(view) view.onClickListener() end
local function complete() table.remove(jobs, 1)() end
local function latest() return dialogs[#dialogs] end
Panel.show()
local panel = latest()
local views = panel.View.ids
assert(views.endpoint.layout.typeface == monospace and views.endpoint.layout.fontFamily == nil)
assert(views.status.text == S.mcp_stopped and views.primary.text == S.mcp_start and not views.primary.enabled)
assert(views.directionHint.text == S.mcp_inbound_hint and views.accessHint.text == S.mcp_choose_hint)
click(views.project)
assert(requested == 1 and #jobs == 0)
allowed = true
click(views.project)
assert(views.feedback.text == S.mcp_working and not views.project.enabled)
complete()
local picker = latest()
local pv = picker.View.ids
assert(picker.Title == S.home_choose_project and picker.inputMode == 19 and picker.View.hasFocus)
assert(#pv.projects.adapter.data == 2)
local first = pv.projects.adapter.bind(1)
assert(first.name.text == "Demo" and first.metadata.text == "alpha · test.alpha" and first.icon.icon == projects[1].icon)
pv.query.setText("missing")
assert(pv.empty.visibility == 0 and #pv.projects.adapter.data == 0)
click(pv.clear)
assert(pv.empty.visibility == 8 and #pv.projects.adapter.data == 2)
pv.query.setText("test.beta")
local second = pv.projects.adapter.bind(1)
assert(second.metadata.text == "beta · test.beta" and second.icon.icon == "dashboard")
click(second.row)
assert(not picker.isShowing() and views.projectValue.text == "Demo" and views.projectPath.text == "/projects/beta")
assert(views.primary.enabled)
click(views.project)
complete()
picker = latest()
pv = picker.View.ids
assert(pv.projects.layoutManager.index == 1 and pv.projects.adapter.bind(2).row.selected)
assert(pv.projects.adapter.bind(2).check.visibility == 0 and pv.projects.adapter.bind(1).check.visibility == 4)
picker.dismiss()
print("PASS same-name project rows, search, selection and permission handling")

click(views.permission)
latest().choose(1)
click(views.authentication)
latest().choose(1)
assert(views.permissionValue.text == S.mcp_access_write and views.tokenWarning.visibility == 0)
click(views.primary)
complete()
assert(started.path == "/projects/beta" and started.writable and not started.auth)
assert(views.status.text == S.mcp_running and views.endpoint.visibility == 0 and not views.project.enabled)
assert(views.primary.text == S.mcp_copy_config and views.tokenActions.visibility == 8 and #views.recent.children == 1)
state.recent[1] = { tool = "apply_patch", success = false, time = 1000, httpStatus = 200,
  deadlineReached = true, errorCode = "CONFLICT", traceId = "00112233-4455-6677-8899-aabbccddeeff" }
click(views.refresh)
local recent = views.recent.children[1].children[2].text
assert(recent:find(S.mcp_call_deadline .. " · HTTP 200 · CONFLICT · #00112233", 1, true))
click(views.primary)
assert(clips[1].value == "OpenCode fixture" and not clips[1].sensitive)
click(views.help)
assert(latest().Message:find("adb forward tcp:8765 tcp:8765", 1, true))
latest().dismiss()
click(panel.getButton(-3))
complete()
assert(panel.isShowing() and views.status.text == S.mcp_stopped and views.primary.text == S.mcp_start)
assert(views.permissionValue.text == S.mcp_access_read and views.authenticationValue.text == S.mcp_auth_on)
click(views.authentication)
latest().choose(0)
click(views.primary)
complete()
assert(views.tokenActions.visibility == 0 and views.tokenWarning.visibility == 8)
assert(views.copyHint.text == S.mcp_copy_separate_hint)
click(views.token)
assert(clips[2].value == "fixture-token" and clips[2].sensitive)
click(views.rotate)
click(latest().getButton(-1))
complete()
assert(rotations == 1)
click(views.rotate)
state.activationId = state.activationId .. "-replaced"
click(views.token)
assert(#clips == 2, "a stale panel must not copy a replacement token")
click(latest().getButton(-1))
complete()
assert(rotations == 1, "a stale confirmation must not rotate a replacement token")
state.authorizationRevoked = true
click(views.refresh)
assert(views.status.text == S.mcp_scope_revoked and views.endpoint.visibility == 8 and views.primary.visibility == 8)
assert(views.tokenActions.visibility == 8 and panel.getButton(-3).enabled)
click(views.primary)
click(views.rotate)
assert(#clips == 2 and rotations == 1 and #jobs == 0)
Panel.dismiss()
assert(state.running)
Panel.show()
panel, views = latest(), latest().View.ids
click(panel.getButton(-3))
complete()
assert(not state.running and not views.primary.enabled and views.projectPath.visibility == 8,
  "stopping a revoked service must clear the old project's authorization draft")
Panel.dismiss()
print("PASS start, locked authorization, copy actions, token rotation and stop")

runtime.stop()
Panel.show()
panel = latest()
click(panel.View.ids.project)
Panel.dismiss()
Panel.show()
local newer = latest()
complete()
assert(latest() == newer and newer.isShowing() and newer.View.ids.project.enabled)
scan = { status = "rename_pending", projects = projects }
click(newer.View.ids.project)
complete()
assert(latest() == newer and newer.View.ids.feedback.text == S.home_rename_pending)
Panel.dismiss()
print("PASS stale scan callbacks do not open a picker over a reopened panel")

-- Exercise the editor action with an open file in a different project.
for _, name in ipairs({ "java.io.File", "android.content.Intent", "android.content.ComponentName",
    "androidx.appcompat.widget.PopupMenu", "com.google.android.material.dialog.MaterialAlertDialogBuilder",
    "mods.utils.EditorUtil", "mods.utils.ActivityUtil", "mods.project.RunLauncher" }) do
  package.loaded[name] = {}
end
luajava.newInstance = function() return {} end
local editor = package.loaded["mods.utils.EditorUtil"]
local activityUtil = package.loaded["mods.utils.ActivityUtil"]
local runLauncher = package.loaded["mods.project.RunLauncher"]
local menuItems, popupAnchor
local function popup(_, anchor)
  popupAnchor, menuItems = anchor, {}
  local menu = { add = function(label)
    local item = {}
    menuItems[label] = item
    return item
  end }
  return { getMenu = function() return menu end, show = function() end }
end
local intent = {}
intent.setComponent = function(value) intent.component = value end
intent.setAction = function(value) intent.action = value end
intent.putExtra = function(key, value) intent[key] = value end
intent.addFlags = function() end
package.loaded["java.io.File"] = javaFile
package.loaded["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = newDialog
package.loaded["androidx.appcompat.widget.PopupMenu"] = popup
package.loaded["android.content.Intent"] = setmetatable({FLAG_ACTIVITY_CLEAR_TOP = 1, FLAG_ACTIVITY_SINGLE_TOP = 2}, {
  __call = function() return intent end,
})
package.loaded["android.content.ComponentName"] = function(packageName, name) return packageName .. "/" .. name end
local Actions = require("activities.main.Actions")
Bean.Path.this_dir, Bean.Path.this_file = "/projects//alpha/src/", "/projects/beta/main.lua"
Bean.Project = { this_project = "beta" }
canonicalPaths["/projects"], canonicalPaths["/projects/alpha"] = "/physical/Projects", "/physical/Projects/alpha"
local lastStart, lastStop = started, stops
allowed = false
Actions.openMcpConnection()
views = latest().View.ids
assert(#jobs == 0 and requested == 1 and views.project.enabled and not views.primary.enabled)
Panel.dismiss()

allowed = true
Actions.openMcpConnection()
views = latest().View.ids
assert(#jobs == 1 and not views.primary.enabled)
complete()
assert(views.projectPath.text == "/projects/alpha" and views.primary.enabled and started == lastStart)
Panel.dismiss()

state = { running = true, activationId = "beta-1", projectRoot = "/projects/beta", writable = true, requireToken = false }
Actions.openMcpConnection()
panel, views = latest(), latest().View.ids
assert(views.projectPath.text == "/projects/beta" and views.accessHint.text == S.mcp_editor_other_project_hint)
assert(views.permissionValue.text == S.mcp_access_write and views.authenticationValue.text == S.mcp_auth_off)
assert(not views.project.enabled and not views.permission.enabled and not views.authentication.enabled)
Panel.dismiss()
assert(state.running and started == lastStart and stops == lastStop and #jobs == 0)

Actions.openMcpConnection()
panel, views = latest(), latest().View.ids
click(panel.getButton(-3))
state.activationId = "beta-2" -- The same project was restarted after the tap.
complete()
assert(state.running and stops == lastStop and views.projectPath.text == state.projectRoot)
click(panel.getButton(-3))
complete()
assert(not state.running and stops == lastStop + 1 and not views.primary.enabled)
Bean.Path.this_dir = "/projects/beta"
complete()
assert(views.projectPath.text == "/projects/alpha" and views.primary.enabled and started == lastStart)
assert(views.permissionValue.text == S.mcp_access_read and views.authenticationValue.text == S.mcp_auth_on)
click(views.primary)
complete()
assert(started.path == "/projects/alpha" and not started.writable and started.auth)
assert(Bean.Path.this_dir == "/projects/beta" and Bean.Path.this_file == "/projects/beta/main.lua")
Panel.dismiss()

runtime.stop()
Bean.Path.this_dir = "/projects/alpha"
Actions.openMcpConnection()
views = latest().View.ids
assert(not views.primary.enabled and #jobs == 1)
state = { running = true, activationId = "beta-3", projectRoot = "/projects/beta", writable = true, requireToken = false }
complete()
assert(views.projectPath.text == "/projects/beta" and not views.project.enabled and state.running)
Panel.dismiss()
runtime.stop()

scan = { status = "ready", projects = projects }
for _, directory in ipairs({ "/projects", "/projects/alpha" }) do
  Bean.Path.this_dir = directory
  canonicalPaths["/projects/alpha"] = "/other/alpha"
  Actions.openMcpConnection()
  views = latest().View.ids
  if #jobs > 0 then complete() end
  assert(not views.primary.enabled and views.project.enabled and views.projectValue.text == S.home_choose_project)
  click(views.project)
  complete()
  click(latest().View.ids.projects.adapter.bind(2).row)
  assert(views.primary.enabled and views.projectPath.text == "/projects/beta" and not state.running)
  Panel.dismiss()
end
print("PASS the editor connection uses its root snapshot, preserves active authorization, and requires explicit Start and Stop")

-- The action bar and custom run shortcut both pass their actual view to the same action.
local runMode, active, writes, saved, lastRun, sent, notice = "menu", "/projects/beta/screen.lua", 0, true
Bean.Path.this_dir = "/projects/alpha/src"
editor.currentFile = function() return active end
editor.save = function() writes = writes + 1; return saved end
runLauncher.launchScript = function(_, path) lastRun = path; return true end
this.getSharedData = function(key) if key == "run_key_mode" then return runMode end end
this.startActivity = function(value) sent = value end
MainActivity = { Public = { snack = function(value) notice = value end } }
local openedPage
activityUtil.open = function(...) openedPage = { ... } end
local toolbar, shortcut = {}, {}
Actions.pressRun(toolbar)
assert(popupAnchor == toolbar and writes == 0)
assert(menuItems[S.run_code .. ": screen.lua"] and menuItems[S.run_project .. ": beta/main.lua"])
Actions.pressRun(shortcut)
assert(popupAnchor == shortcut)
menuItems[S.run_project .. ": beta/main.lua"].onMenuItemClick()
assert(lastRun == "/projects/beta/main.lua" and writes == 1, "run the project owning the open file")
runMode = "file"
assert(Actions.runButtonText() == S.run_code .. "\nscreen.lua")
Actions.pressRun(toolbar)
assert(lastRun == active and writes == 2)
runMode = "project"
assert(Actions.runButtonText() == S.run_project .. "\nbeta")
Actions.pressRun(shortcut)
assert(lastRun == "/projects/beta/main.lua" and writes == 3)

Actions.openAgentCenter()
assert(openedPage[1] == "agent_center" and openedPage[2] == "/projects/alpha")
openedPage = nil
saved = false
Actions.openJavaAnalysis()
assert(not openedPage and notice == S.save_fail)
saved = true
Actions.openJavaAnalysis()
assert(openedPage[1] == "fix" and openedPage[2] == active)

local buildPath = "com.nekolaska.Builder.extra.PROJECT_PATH"
canonicalPaths["/projects/beta"] = "/physical/Projects/beta"
Actions.openBuild()
assert(sent == intent and sent[buildPath] == "/physical/Projects/beta")
sent, active = nil, "/outside/main.lua"
Actions.openBuild()
assert(not sent and notice == S.editor_build_outside_projects, "do not substitute the browser's unrelated project")
active, canonicalPaths["/projects/beta"] = "/projects/beta/screen.lua", "/physical/Elsewhere/beta"
Actions.openBuild()
assert(not sent and notice == S.editor_build_outside_projects, "do not hand off a canonical path outside Projects")
active, Bean.Path.this_dir = "/projects/standalone.lua", "/projects"
assert(Actions.runButtonText() == S.run_code .. "\nstandalone.lua")
Actions.pressRun(toolbar)
assert(lastRun == active, "a standalone file must not be its own project")
print("PASS run modes, real anchors, agent project root and guarded Builder/import handoffs")
local root = "/projects/beta"
canonicalPaths[root] = "/physical/Projects/beta"
active, configFile, lastRun, openedPage = root .. "/screen.lua", root .. "/nelua.json", nil, nil
local prepared, packed, checked, failure, draft, pendingConfig
local applySettings, settingsEdit
classes["com.nekolaska.editor.NeLuaRun"] = {
  embedded = function() return true end,
  launch = function(_, _, pack) packed = pack; return true end,
}
luajava.createProxy = function(_, proxy) return proxy.accept end
luajava.newInstance = function()
  return { prepare = function(dir, path, text, done)
    assert(dir == root and path == active and text == "dirty")
    prepared = path
    done(failure or {})
  end, settings = function(text, done)
    assert(text == "dirty" and active == configFile)
    done({show = function(_, callback) applySettings = callback end})
  end, checkConfig = function(text, done)
    assert(text == "dirty" and active == configFile)
    if draft == "defer" then pendingConfig = done else done(draft or {}) end
  end, check = function(dir, path, text, done)
    assert(dir == root and path == active and text == "dirty")
    checked = path
    done("OK")
  end }
end
editor.adapter = function()
  return { snapshot = function() return {text = "dirty"} end, isCurrent = function() return true end }
end
MainActivity.Public.openEditorFile = function(path)
  if not saved then return false end
  active = path
  return true
end
assert(Actions.runButtonText() == "NeLua…")
Actions.compileCurrentFile()
assert(checked == active and latest().Message == "OK")
Actions.pressRun(toolbar)
assert(menuItems[S.nelua_pack] and not menuItems[S.run_project .. ": beta/main.lua"])
menuItems[S.nelua_embedded].onMenuItemClick()
assert(not prepared and latest().Message:find(root, 1, true))
click(latest().getButton(-1))
assert(prepared == active and packed == false and not lastRun)
assert(Actions.openProjectSettings() and active == configFile and not openedPage)
editor.replaceBufferRange = function(snapshot, text, start, length, replacement, caret)
  assert(snapshot.text == text and text == "dirty" and start == 2 and length == 3 and caret == start)
  settingsEdit = replacement
  return true
end
local edit = {start = 2, length = 3, replacement = "new"}
active = root .. "/main.lua"
applySettings(edit)
assert(not settingsEdit and notice == S.local_stale)
assert(Actions.openProjectSettings())
applySettings(edit)
assert(settingsEdit == "new" and active == configFile)
saved, prepared = false, nil
Actions.openBuild()
assert(not prepared and not sent and active == configFile)
saved = true
Actions.openBuild()
assert(prepared == root .. "/main.lua" and packed and not sent)
failure = { error = "bad package", configLocation = { path = configFile, version = "v1", line = 3 } }
local located, disk = nil, "v2"
mLuaEditor = { gotoLine = function(line) located = line end }
editor.load = function(path, version)
  assert(path == configFile and version == "v1")
  if version ~= disk then return false end
  active = path
  return true
end
packed = nil
Actions.openBuild()
assert(latest().Message == failure.error and not packed)
click(latest().getButton(-1))
assert(not located and active == root .. "/main.lua" and notice == S.local_stale)
disk = "v1"
Actions.openBuild()
click(latest().getButton(-1))
assert(located == 3 and active == configFile and not packed)
failure = nil
draft = { error = "invalid draft", line = 7 }
Actions.openBuild()
assert(latest().Message == draft.error and active == configFile and located == 7 and not packed)
draft = "defer"
Actions.openBuild()
active = root .. "/screen.lua"
pendingConfig({})
assert(not packed and notice == S.local_stale)
active, draft = configFile, nil
Actions.openBuild()
assert(active == root .. "/main.lua" and packed)
prepared = nil
assert(Actions.runProject(root))
configFile = nil
click(latest().getButton(-1))
assert(not prepared and not lastRun and notice == S.editor_run_target_changed)
print("PASS NeLua configuration takes precedence over init.lua and preserves trust and save gates")
print("ALL-PASS")
