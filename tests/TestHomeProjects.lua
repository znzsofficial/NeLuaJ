local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local memory, refs, serial = {}, {}, 0
-- Native storage, merge and bounds are exercised by HomeProjectHistoryTest.
-- Feed snapshots back through the actual Lua bridge and homepage renderer here.
local history, historyError, recorded, renamed = {}, nil, nil, nil
local realOpen = io.open
io.open = function(path, mode)
  if mode ~= "rb" then return realOpen(path, mode) end
  if not memory[path] then return nil, "not found", 2 end
  return { read = function() return memory[path] end, close = function() end }
end
local background, reads, permission, denied = false, 0, true, 0
local rootType, scanFails = "directory", false
local entries = { { name = "Older", isDir = true, mtime = 9000 }, { name = "Newer", isDir = true, mtime = 1 } }
local manifests = {}
local metadata = {
  ["/Projects/Older"] = { app_name = "Reader", package_name = "com.example.reader" },
  ["/Projects/Newer"] = { app_name = "Writer", package_name = "com.example.writer" },
}
local util = {
  replaceText = function(path, content) memory[path] = content return true end,
  listMeta = function() assert(background, "scan must run off UI") if scanFails then error("EIO") end return entries end,
  lastModified = function() return 100 end,
}
local allViews, jobs, adapters, notices, nav = {}, {}, {}, {}, {}
local deferred = {}
local inflations, drawables = 0, 0
local createDeps, shownDialog
local function view()
  local v = { text = "", visibility = 0, children = {} }
  v.setText = function(t) v.text = t if v.watcher then v.watcher.afterTextChanged(t) end end
  v.setError = function(t) v.error = t end
  v.getText = function() return v.text end
  v.setVisibility = function(x) v.visibility = x end
  v.getVisibility = function() return v.visibility end
  v.postDelayed = function(callback, delay)
    assert(delay == 180)
    deferred[callback] = true
    return true
  end
  v.removeCallbacks = function(callback) deferred[callback] = nil end
  v.setEnabled = function(x) v.enabled = x end
  v.setChecked = function(x) v.checked = x end
  v.setIcon = function(x) v.icon = x end
  v.setContentDescription = function(x) v.description = x end
  v.setHint = function() end
  v.setTextSize = function() end
  v.setSingleLine = function() end
  v.setId = function(id) v.id = id end
  v.setSaveEnabled = function(enabled) v.saveEnabled = enabled end
  v.setFreezesText = function(enabled) v.freezesText = enabled end
  v.addView = function(child, params) child.params = params v.children[#v.children + 1] = child end
  v.removeAllViews = function() v.children = {} end
  v.setLayoutManager = function() end
  v.setAdapter = function(a) v.adapter = a end
  v.addTextChangedListener = function(w) v.watcher = w end
  return v
end
local classCache = {}
local function makeDialog()
  local d = {}
  for _, name in ipairs({ "setTitle", "setMessage", "setView", "setNegativeButton" }) do d[name] = function() return d end end
  d.setPositiveButton = function(_, callback) d.positive = callback return d end
  d.create = function() return d end
  d.setView = function(content) d.content = content return d end
  d.setOnShowListener = function(callback) d.onShow = callback end
  d.getButton = function() return d.button end
  d.button = view()
  d.show = function() shownDialog = d if d.onShow then d.onShow() end end
  d.isShowing = function() return not d.dismissed end
  d.dismiss = function() d.dismissed = true end
  return d
end
luajava = {
  createProxy = function(_, object) return object.run end,
  kotlinObject = function(name)
    if name ~= "com.nekolaska.data.ProjectInitEditor" then return util end
    local function summary(path)
      assert(background, "init.lua metadata reads must stay off UI")
      reads = reads + 1
      return { ok = metadata[path] ~= nil, values = metadata[path] }
    end
    return { summary = summary, explicitMetadata = summary }
  end,
  bindClass = function(name)
    if name == "com.nekolaska.home.HomeProjectHistory" then return function(path)
      assert(path == "/kv/home/recent-projects.json", "preserve the configured LuaKV location")
      return {
        list = function() return { count = #history, error = historyError,
          recordAt = function(index) return history[index + 1] end } end,
        record = function(key, time) recorded = {key, time} return historyError end,
        rename = function(old, new) renamed = {old, new} return historyError end,
      }
    end end
    if name == "com.nekolaska.home.HomeProjectDirectory" then return {
      scan = function(root)
        assert(background, "inventory scan must stay off UI")
        if rootType == "file" then return { status = "root_not_directory" } end
        if rootType ~= "directory" then return { status = "error" } end
        local rows = {}
        for _, item in ipairs(util.listMeta(root)) do
          if not item.staging then table.insert(rows, 1, item) end
        end
        local function recentSelection()
          return { include = function(path)
            for i, item in ipairs(rows) do
              if path == root .. "/" .. item.name then return { index = i - 1, name = item.name } end
            end
            if path:match("^/Other/") then return { name = path:match("[^/]+$") } end
          end }
        end
        local function displayOrder()
          local keys, order = {}, {}
          for i, item in ipairs(rows) do keys[i - 1], order[i] = item.name, i - 1 end
          return {
            setLabel = function(index, title) keys[index] = title end,
            indices = function()
              table.sort(order, function(a, b) return keys[a]:lower() < keys[b]:lower() end)
              local result = {}
              for i, index in ipairs(order) do result[i - 1] = index end
              return result
            end,
          }
        end
        return { status = "ready", count = #rows, displayOrder = displayOrder,
          recentSelection = recentSelection, entryAt = function(i)
          local item = rows[i + 1]
          local path = root .. "/" .. item.name
          return { path = path, name = item.name, mtime = item.mtime, modern = manifests[path] ~= nil,
            legacyStamp = item.stamp or tostring(util.lastModified(path .. "/init.lua")), legacyIcon = item.icon }
        end }
      end,
      chooseDirectory = function(path) return path:match("^/.*") end,
    } end
    if name == "com.nekolaska.editor.NeLuaConfig" then return { present = function(path) return manifests[path] ~= nil end, read = function(path)
      assert(background)
      return manifests[path]
    end } end
    if name == "com.google.android.material.R" then return { style = { Widget_Material3_TextInputLayout_OutlinedBox = 123 } } end
    if name == "java.io.File" then return function(path)
      return {
        exists = function()
          return rootType ~= "missing"
        end,
        isDirectory = function() return rootType ~= "file" and rootType ~= "missing" end,
        canRead = function() return rootType ~= "unreadable" end,
        listFiles = function() return rootType == "unreadable" and nil or {} end,
        isFile = function() return metadata[path:match("^(.+)/init%.lua$")] ~= nil end,
        getCanonicalPath = function() return path:gsub("/+$", "") end,
      }
    end end
    if name == "android.text.TextWatcher" then return function(t) return t end end
    if name == "android.graphics.drawable.GradientDrawable" then
      return function() return { setColor = function() end, setCornerRadius = function() end } end
    end
    if name == "com.google.android.material.dialog.MaterialAlertDialogBuilder" then return makeDialog end
    if name == "com.google.android.material.snackbar.Snackbar" then
      return { LENGTH_LONG = 1, make = function(_, msg) notices[#notices + 1] = msg return { show = function() end } end }
    end
    if name == "com.androlua.adapter.LuaRecyclerAdapter" then return function(_, data, layout)
      local a = { data = data, layout = layout, notifications = 0, events = {} }
      for _, kind in ipairs({ "notifyDataSetChanged", "notifyItemRangeChanged", "notifyItemRangeRemoved", "notifyItemRangeInserted" }) do
        a[kind] = function(start, count)
          a.notifications = a.notifications + 1
          a.events[#a.events + 1] = { kind = kind, start = start, count = count }
        end
      end
      adapters[#adapters + 1] = a
      return a
    end end
    if not classCache[name] then
      classCache[name] = setmetatable({ LayoutParams = function(w, h)
        local lp = { width = w, height = h }
        lp.setMarginEnd = function(n) lp.marginEnd = n end
        return lp
      end }, { __call = function() return {} end })
    end
    return classCache[name]
  end,
}
Bean = { Path = { app_root_pro_dir = "/Projects", agent_root_dir = "/agents" } }
local surfaceContainer, surfaceContainerLow = 1, 2
this = { checkStoragePermission = function() return permission end, requestStoragePermission = function() error("use shell permission action") end,
  dpToPx = function(n) return n end,
  themeUtil = setmetatable({
    getColorSurfaceContainer = function() return surfaceContainer end,
    getColorSurfaceContainerLow = function() return surfaceContainerLow end,
  }, { __index = function() return function() return 0 end end }) }
activity = { isFinishing = function() return false end, isDestroyed = function() return false end,
  getDrawable = function(id) return id end,
  obtainStyledAttributes = function() return { getResourceId = function() return 7 end, recycle = function() end } end }
__homeUi = { requestStoragePermission = function() denied = denied + 1 end }
android = { R = { string = { cancel = "cancel" }, attr = { selectableItemBackground = 1 }, drawable = { ic_menu_more = 2 } } }
res = { string = setmetatable({ home_project_results = "Results: %d" }, { __index = function(_, k) return k end }),
  drawable = function() drawables = drawables + 1 return {} end }
loadlayout = function(layout, binding)
  inflations = inflations + 1
  local v = view()
  v.layout = layout
  v.text = layout.text or ""
  v.visibility = layout.visibility or 0
  if layout.id then allViews[layout.id] = v if binding then binding[layout.id] = v end end
  for i = 2, #layout do if type(layout[i]) == "table" then v.addView(loadlayout(layout[i], binding)) end end
  return v
end
xTask = function(work, callback, dispatcher)
  assert(dispatcher == "io")
  local j = { work = work, callback = callback }
  j.cancel = function() j.cancelled = true end
  jobs[#jobs + 1] = j
  return j
end
local function finish(index)
  local job = jobs[index]
  background = true
  local result = job.work()
  background = false
  if job.callback then job.callback(result) end
  return result
end
package.loaded["mods.utils.ActivityUtil"] = {
  setPending = function() error("project list must not change another pending route") end,
  open = function(route, path) nav.route, nav.path = route, path return true end,
}
package.loaded["activities.main.CreateProject"] = { show = function(deps) createDeps = deps end }
local KV = require "mods.utils.LuaKV"
KV.configure({ root = function() return "/kv" end,
  encode = function(value) serial = serial + 1 refs[tostring(serial)] = value return tostring(serial) end,
  decode = function(text) return refs[text] end })
local Recent = require "mods.project.RecentProjects"
assert(Recent.record("/Projects/Older", 100))
assert(recorded[1] == "/Projects/Older" and recorded[2] == 100)
assert(Recent.record("/Projects/Newer"))
assert(recorded[1] == "/Projects/Newer" and recorded[2] == nil)
assert(Recent.rename("/Projects/Older", "/Projects/Newer"))
assert(renamed[1] == "/Projects/Older" and renamed[2] == "/Projects/Newer")
history = { { path = "/Projects/Newer", openedAt = 200 }, { path = "/Projects/Older", openedAt = 100 } }
assert(Recent.list()[1].path == "/Projects/Newer" and Recent.list()[2].openedAt == 100)
local Data = require "mods.project.HomeProjects"
background = true
local first = Data.scan("/Projects")
assert(first.status == "ready" and #first.projects == 2)
assert(Data.filter(first.projects, " ") == first.projects, "empty search need not copy the full project array")
assert(first.projects[1].searchText:find("com.example.reader", 1, true), "scan prepares search text off the UI thread")
assert(first.recent[1].name == "Newer", "history must ignore directory mtime")
assert(first.recent[1].appName == "Writer" and first.recent[2].pkg == "com.example.reader",
  "join by original inventory position before applying display order")
assert(#Data.filter(first.projects, "reader") == 1)
assert(#Data.filter(first.projects, "com.example.writer") == 1)
assert(#Data.filter(first.projects, "newer") == 1)
assert(Data.filter(first.projects, "writer")[1].appName == "Writer", "use the app name from the static reader")
local oldReads = reads
Data.scan("/Projects")
assert(reads == oldReads, "unchanged init files use cache")
entries[1].icon = "/Projects/Older/icon.png"
assert(Data.scan("/Projects").projects[1].icon == entries[1].icon and reads == oldReads)
entries[1].icon, entries[1].stamp = nil, "100:new-size"
assert(not Data.scan("/Projects").projects[1].icon and reads == oldReads + 1)
oldReads = reads
do
  local originalEntries, originalRecent = entries, history
  local stage = ".neluaj-stage-01234567-89ab-4cde-8fab-0123456789ab"
  local ordinary = stage .. "-demo"
  entries = { entries[1], entries[2], { name = stage, isDir = true, staging = true },
    { name = ordinary, isDir = true }, { name = ".neluaj-stage-demo", isDir = true } }
  history = { { path = "/Other/" .. stage, openedAt = 400 }, { path = "/Projects/" .. stage, openedAt = 300 },
    history[1], history[2] }
  local scan = Data.scan("/Projects")
  assert(#scan.projects == 4 and reads == oldReads + 2, "staging entries must stay out of metadata reads")
  assert(#Data.filter(scan.projects, ordinary) == 1 and #Data.filter(scan.projects, ".neluaj-stage-demo") == 1)
  assert(#scan.recent == 3 and scan.recent[1].path == "/Other/" .. stage and scan.recent[2].name == "Newer",
    "only staging entries under the scanned Projects root are excluded from recent cards")
  entries, history = originalEntries, originalRecent
end
do
  local reader = require "mods.project.InitReader"
  local path = "/Projects/Older"
  local initial = reads
  local config = { appName = "Modern", packageName = "org.example.modern",
    versionCode = "3", versionName = "1.2", icon = path .. "/assets/logo.png" }
  manifests[path] = config
  local row = Data.filter(Data.scan("/Projects").projects, "older")[1]
  assert(row.appName == "Modern" and row.pkg == config.packageName and row.icon == config.icon)
  assert(reads == initial, "a new manifest invalidates the legacy cache without reading init.lua")
  local values, issue, modern = reader.load(path, true)
  assert(modern and values.ver_code == "3" and values.ver_name == "1.2")
  assert(issue.detail:find("Modern ≠ Reader", 1, true) and issue.detail:find("package_name", 1, true))
  assert(metadata[path].app_name == "Reader")
  manifests[path] = { error = "invalid", appName = "Partial" }
  row = Data.filter(Data.scan("/Projects").projects, "older")[1]
  assert(not row.appName and not row.pkg and not row.icon)
  values, issue, modern = reader.load(path, true)
  assert(modern and not values.app_name and issue.detail:find("invalid", 1, true))
  assert(reads == initial + 1, "invalid JSON never triggers a legacy read")
  manifests[path] = nil
  assert(Data.filter(Data.scan("/Projects").projects, "older")[1].appName == "Reader")
  manifests["/Projects/Only"] = config
  values, issue, modern = reader.load("/Projects/Only", true)
  assert(modern and values.app_name == "Modern" and not issue)
end
rootType = "file"
assert(Data.scan("/Projects").status == "root_not_directory")
rootType = "unreadable"
assert(Data.scan("/Projects").status == "error")
rootType = "directory"
assert(Data.chooseDirectory("relative") == nil)
background = false
local Page = require "activities.home.ProjectsPage"
Page.build()
assert(allViews.btnNew.layout.text == "home_create_project")
assert(allViews.btnNew.layout.allCaps == false and allViews.btnNew.layout.textAllCaps == nil,
  "use the native setAllCaps property, not the XML-only textAllCaps attribute")
assert(allViews.openDirectory.layout.text == "home_open_directory" and
  allViews.openDirectory.layout.styleAttr == "?attr/borderlessButtonStyle")
assert(allViews.search.layout.backgroundColor == 0 and allViews.search.layout.minHeight == "56dp")
assert(allViews.pageHeader.layout[2].layout_scrollFlags == 5 and allViews.projectList.layout.layout_height == "match",
  "headers must scroll away rather than reducing a short viewport to a zero-height list")
assert(allViews.projectList.layout.layout_behavior == "@string/appbar_scrolling_view_behavior")
local projectCard = adapters[1].layout
local materialCard = classCache["com.google.android.material.card.MaterialCardView"]
assert(projectCard[1] == materialCard and projectCard.radius == "16dp" and
  projectCard.CardBackgroundColor == surfaceContainer and projectCard.layout_marginBottom == "12dp")
assert(projectCard.minHeight == "80dp" and projectCard[2][4].contentDescription == "more")
assert(projectCard[2][3][2].textStyle == "bold" and projectCard[2][3][2].maxLines == 2)
assert(#jobs == 0, "shell owns initial loading")
permission = false
Page.refresh()
assert(#jobs == 0 and allViews.status.text == "need_manage_permission")
assert(allViews.retry.visibility == 0 and allViews.statusBlock.visibility == 0)
allViews.retry.onClick()
assert(denied == 1)
permission = true
Page.refresh()
assert(allViews.status.text == "" and allViews.loadingRows.visibility == 8 and #adapters[1].data == 0)
assert(allViews.retry.visibility == 8, "no retry button while loading")
local reveal = next(deferred)
assert(reveal)
deferred[reveal] = nil
reveal()
assert(allViews.loadingRows.visibility == 0 and allViews.loadingRows.layout.importantForAccessibility == 4)
assert(allViews.allProjects.description == "home_loading" and allViews.allProjects.layout.accessibilityLiveRegion == 1)
finish(1)
assert(#adapters[1].data == 2 and allViews.loadingRows.visibility == 8 and next(deferred) == nil)
assert(allViews.allProjects.description == nil)
assert(allViews.statusBlock.visibility == 8 and allViews.retry.visibility == 8, "successful list has no leftover status/actions")
assert(allViews.continueName.text == "Writer" and allViews.recentBlock.visibility == 0)
assert(allViews.recentToggle.visibility == 0 and allViews.recentRow.visibility == 8 and #allViews.recentRow.children == 0)
allViews.recentToggle.onClick()
assert(allViews.recentRow.visibility == 0 and #allViews.recentRow.children == 1)
local historyCard = allViews.recentRow.children[1].layout
assert(historyCard[1] == materialCard and historyCard.radius == "16dp" and
  historyCard.CardBackgroundColor == surfaceContainerLow and historyCard.minHeight == "48dp" and
  historyCard.layout_marginTop == "8dp")
assert(allViews.continueProject.layout.CardBackgroundColor == surfaceContainer)
for _, more in ipairs({allViews.continueMore.layout, adapters[1].layout[2][4], historyCard[2][3]}) do
  assert(more.styleAttr == "?attr/actionOverflowButtonStyle" and more.contentDescription == "more",
    "all project menus use the native vertical overflow icon with its own accessible label")
end
allViews.search.setText("WRITER")
assert(#adapters[1].data == 1 and adapters[1].data[1].title == "Writer")
assert(allViews.recentBlock.visibility == 8 and allViews.resultCount.text == "Results: 1" and allViews.clear.visibility == 0)
allViews.search.setText("missing")
assert(#adapters[1].data == 0 and allViews.status.text == "home_no_search_results")
assert(allViews.resultCount.text == "Results: 0")
assert(allViews.retry.visibility == 8, "empty search is not a recoverable read failure")
allViews.clear.onClick()
assert(#adapters[1].data == 2)
assert(allViews.recentBlock.visibility == 0 and allViews.recentRow.visibility == 0 and allViews.resultCount.visibility == 8)
scanFails = true
Page.refresh()
finish(2)
assert(#adapters[1].data == 2 and allViews.status.text == "home_scan_failed", "failed refresh retains rows")
assert(allViews.retry.visibility == 0 and allViews.statusBlock.visibility == 0)
scanFails = false
Page.refresh()
Page.refresh()
finish(3)
assert(allViews.status.text == "", "stale result cannot own UI; cached refresh keeps the header height stable")
finish(4)
nav.action, nav.payload = "unrelated", "keep"
adapters[1].data[1].projectRow.onClick()
assert(nav.action == "unrelated" and nav.payload == "keep" and nav.route == "editor",
  "ordinary project without main.lua preserves workspace and unrelated pending")
allViews.btnNew.onClick()
assert(createDeps.snack and not createDeps.openProject and not createDeps.openConversation,
  "creator returns through HomeNavigation; no callback crosses an Activity")
do
  local previousMenu, targets = package.loaded["mods.project.ProjectMenu"], {}
  package.loaded["mods.project.ProjectMenu"] = { show = function(path) targets[#targets + 1] = path end }
  local row = adapters[1].data[1]
  row.projectMore.onClick()
  assert(row.projectRow.onLongClick())
  assert(#targets == 2 and targets[1] == nav.path and targets[1] == targets[2])
  package.loaded["mods.project.ProjectMenu"] = previousMenu
end
Page.refresh()
local pending = #jobs
Page.pause()
assert(jobs[pending].cancelled)
finish(pending)
assert(allViews.status.text == "")
Page.dispose()
Page.build()
assert(#adapters == 2, "destroyed views must be rebuilt")
local stableSearchId = allViews.search.id
assert(stableSearchId and allViews.search.saveEnabled and allViews.search.freezesText)
local Persistence = require "mods.project.ProjectPersistence"
local realResume, realPending = Persistence.resumePending, Persistence.pendingRename
local pendingPresent, repairs, guardAllowed, guardCalls = true, 0, false, 0
Persistence.pendingRename = function()
  return pendingPresent and { oldPath = "/Projects/Older", newPath = "/Projects/Renamed" } or nil
end
Persistence.resumePending = function()
  assert(not background, "explicit recovery must stay on UI with its ownership gate")
  repairs, pendingPresent = repairs + 1, false
  return true, { stage = "complete", completed = true }
end
package.loaded["mods.project.ProjectMenu"] = { resumePendingRename = function()
  assert(not background, "editor ownership guard is UI-only")
  guardCalls = guardCalls + 1
  if not guardAllowed then return false, { stage = "editor", error = "project_in_use" } end
  return Persistence.resumePending()
end }
Page.refresh()
finish(#jobs)
assert(allViews.status.text == "home_rename_pending" and #adapters[2].data == 2)
assert(repairs == 0, "read-only scan cannot silently resume a rename")
allViews.retry.onClick()
shownDialog.positive()
assert(repairs == 0 and notices[#notices] == "project_rename_close_editor", "live editor blocks explicit recovery")
guardAllowed = true
local beforeGuards = guardCalls
allViews.retry.onClick()
shownDialog.positive()
assert(repairs == 1 and guardCalls == beforeGuards + 1, "foreground retry uses the guarded ProjectMenu wrapper")
finish(#jobs)
Persistence.resumePending, Persistence.pendingRename = realResume, realPending
-- New Lua module represents an Activity/process recreation. Native hierarchy restoration
-- addresses the explicitly stable EditText ID and dispatches its restored text watcher.
Page.dispose()
package.loaded["activities.home.ProjectsPage"] = nil
local Recreated = require "activities.home.ProjectsPage"
Recreated.build()
assert(allViews.search.id == stableSearchId)
allViews.search.setText("Writer")
Recreated.refresh()
finish(#jobs)
assert(#adapters[3].data == 1 and adapters[3].data[1].title == "Writer")
historyError = "recent_corrupt"
Recreated.refresh()
local partial = finish(#jobs)
assert(partial.status == "ready" and #partial.projects == 2 and partial.recentError == "recent_corrupt" and partial.recent == nil)
assert(#adapters[3].data == 1 and allViews.historyStatus.visibility == 8, "history errors must not obscure search")
allViews.clear.onClick()
assert(#adapters[3].data == 2 and allViews.continueName.text == "Writer" and allViews.recentBlock.visibility == 0)
assert(allViews.historyStatus.text == "home_recent_read_failed_retained" and allViews.retry.visibility == 0)
allViews.search.setText("Writer")
local migrated, migrationError = Recent.rename("/Projects/Older", "/Projects/Again")
assert(migrated == false and migrationError == "recent_corrupt", "do not discard corrupt history during rename")
historyError = "recent_write_failed"
local saved, writeError = Recent.record("/Projects/Newer")
assert(saved == false and writeError == "recent_write_failed", "native write errors must reach Lua")

allViews.openDirectory.onClick()
local directoryDialog, directoryInput = shownDialog, allViews.directoryInput
assert(directoryDialog.content.layout.paddingLeft == "20dp" and directoryDialog.content.layout.paddingTop == "12dp")
assert(directoryDialog.content.layout.focusableInTouchMode == true)
assert(directoryInput.layout[1] == classCache["vinx.material.textfield.MaterialTextField"])
assert(directoryInput.layout.style == 123 and directoryInput.layout.boxBackgroundMode == 2)
assert(directoryInput.layout.hint == "home_directory_path" and directoryInput.getText() == "/Projects")
directoryInput.setText("relative")
directoryDialog.button.onClick()
assert(directoryDialog.button.enabled == false)
finish(#jobs)
assert(directoryInput.error == "home_invalid_directory" and not directoryDialog.dismissed,
  "invalid path stays in the Material field with an inline error")
assert(directoryDialog.button.enabled == true)
directoryInput.setText("/Projects/Newer")
directoryDialog.button.onClick()
assert(directoryInput.error == nil, "retry clears the previous field error")
finish(#jobs)
assert(directoryDialog.dismissed and nav.route == "editor" and nav.path == "/Projects/Newer")

historyError = nil
Recreated.refresh(); finish(#jobs)
local currentAdapter = adapters[3]
local beforeNotify, beforeInflate, beforeDrawable = currentAdapter.notifications, inflations, drawables
local keptRow = currentAdapter.data[1]
for _ = 1, 20 do Recreated.refresh(); finish(#jobs) end
allViews.search.setText("  WRITER  ")
assert(currentAdapter.notifications == beforeNotify and currentAdapter.data[1] == keptRow,
  "unchanged refreshes and equivalent searches do not rebind project rows")
assert(inflations == beforeInflate, "unchanged recent history creates zero replacement Views")
assert(drawables == beforeDrawable, "unchanged data creates zero replacement placeholder drawables")
assert(allViews.statusBlock.visibility == 8, "cached refresh does not flash a loading header")
print("PERF project: 20 unchanged refreshes -> 0 adapter notifications, 0 View inflations, 0 placeholder drawables")
metadata["/Projects/Newer"].app_name = "Writer revised"
util.lastModified = function() return 101 end
Recreated.refresh(); finish(#jobs)
local changed = currentAdapter.events[#currentAdapter.events]
assert(currentAdapter.data[1].title == "Writer revised" and currentAdapter.data[1] ~= keptRow)
assert(changed.kind == "notifyItemRangeChanged" and changed.start == 0 and changed.count == 1,
  "an edited init.lua must update search results and the single changed row")
print("ALL-PASS TestHomeProjects")
