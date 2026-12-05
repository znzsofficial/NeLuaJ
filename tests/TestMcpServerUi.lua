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

local function javaFile(path)
  return { path = path, getCanonicalFile = function() return javaFile(path) end,
    getParentFile = function() return javaFile(path:match("^(.*)/[^/]+$")) end,
    equals = function(other) return other.path == path end,
    isDirectory = function() return true end, canRead = function() return true end }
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
local state, started, rotations = { recent = {} }, nil, 0
local runtime = {
  status = function() return "current" end,
  start = function(_, path, _, writable, auth)
    started = { path = path, writable = writable, auth = auth }
    state = { running = true, projectRoot = path, writable = writable, requireToken = auth,
      endpoint = "http://127.0.0.1:8765/mcp", recent = { { tool = "read_file", success = true, time = 1000 } } }
    return "current"
  end,
  stop = function() state.running = false end,
  configuration = function() return "OpenCode fixture" end,
  token = function() return "fixture-token" end,
  rotateToken = function() rotations = rotations + 1; return "current" end,
}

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
click(views.authentication)
latest().choose(0)
click(views.primary)
complete()
assert(views.tokenActions.visibility == 0 and views.tokenWarning.visibility == 8)
click(views.token)
assert(clips[2].value == "fixture-token" and clips[2].sensitive)
click(views.rotate)
click(latest().getButton(-1))
complete()
assert(rotations == 1)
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
print("ALL-PASS")
