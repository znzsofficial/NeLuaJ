-- Real home host/layout modules; only Android/native shell and page IO boundaries are doubled.
local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
package.loaded["mods.bootstrap"] = true
_G["import"] = function() end
local permission, prepareCount, permissionRequests = false, 0, 0
local builds, refreshes, pauses, disposes, loads = {}, {}, {}, {}, {}
local function increment(t, key) t[key] = (t[key] or 0) + 1 end
local keys = { "projects", "conversations", "help", "settings" }
local names = { "ProjectsPage", "ConversationsPage", "HelpPage", "SettingsPage" }
for i, name in ipairs(names) do
  local key = keys[i]
  package.preload["activities.home." .. name] = function()
    increment(loads, key)
    return {
      build = function() increment(builds, key); return { key = key } end,
      refresh = function() increment(refreshes, key) end,
      pause = function() increment(pauses, key) end,
      dispose = function() increment(disposes, key) end,
    }
  end
end
package.loaded["mods.utils.AppInit"] = {
  prepareDirs = function() prepareCount = prepareCount + 1 end,
}
package.loaded["mods.utils.SystemBars"] = { apply = function() end }
local dialogCount, backCallbacks = 0, 0
MaterialAlertDialogBuilder = function()
  dialogCount = dialogCount + 1
  local d = {}
  for _, method in ipairs({"setTitle", "setMessage", "setPositiveButton", "setNegativeButton", "setCancelable", "show"}) do
    d[method] = function() return d end
  end
  return d
end
package.loaded["com.google.android.material.dialog.MaterialAlertDialogBuilder"] = MaterialAlertDialogBuilder
local colors = { getColorSurface = function() return 1 end,
  getColorSurfaceContainer = function() return 2 end }
local shared, editorLaunch = {}, nil
this = {
  themeUtil = colors,
  checkStoragePermission = function() return permission end,
  requestStoragePermission = function() permissionRequests = permissionRequests + 1 end,
  addOnBackPressedCallback = function() backCallbacks = backCallbacks + 1 end,
  getSharedData = function(key) return shared[key] end,
  setSharedData = function(key, value) shared[key] = value return true end,
}
R = { style = { Theme_NeLuaJ_Material3_DynamicColors_NoActionBar = 1 } }
android = { R = { string = { ok = "OK", cancel = "Cancel" } } }
res = { layout = { home_layout = "home" },
  string = { home_tab_projects = "Projects", home_tab_conversations = "Conversations",
    home_tab_help = "Help", home_tab_settings = "Settings", tip = "Tip",
    need_manage_permission = "Permission" }, drawable = function(icon) return icon end }
local shell
local createdDir = "/Projects/Created # %20"
local function nativeShell()
  local nav = { setBackgroundColor = function() end }
  local value = { destinations = {}, requests = 0, disposed = false, selected = 1 }
  value.setBackgroundColor = function() end
  value.getBottomNav = function() return nav end
  value.getRail = function() return nav end
  value.getPager = function() return { getCurrentItem = function() return value.selected - 1 end } end
  value.addDestination = function(key, title, icon)
    value.destinations[#value.destinations + 1] = { key, title, icon }
  end
  value.bindPages = function() value.bound = true end
  value.requestVisibleRefresh = function() value.requests = value.requests + 1 end
  value.selectPage = function(key) for i, k in ipairs(keys) do if k == key then value.selected = i end end end
  value.selectTab = function(index) value.selected = index end
  value.pageContentReady = function(key) value.contentReady = key end
  value.dispose = function() value.disposed = true end
  shell = value
  return value
end
luajava = { bindClass = function(name)
  if name == "java.io.File" then return function(path)
    return { isDirectory = function() return path == createdDir end,
      isFile = function() return path == createdDir .. "/main.lua" end }
  end end
  assert(name == "com.nekolaska.home.HomeShellView")
  return nativeShell
end }
bindClass = function() return {} end
activity = {
  isFinishing = function() return false end, isDestroyed = function() return false end,
  setTheme = function() end, dynamicColor = function() end,
  getWindow = function() return { setSoftInputMode = function() end } end,
  setContentView = function() assert(loadfile(assets .. "res/layout/home_layout.lua"))() end,
  getLuaDir = function() return "/assets" end,
  newActivity = function(_, path, args) editorLaunch = { path = path, args = args } end,
}

assert(loadfile(assets .. "activities/home/HomeActivity.lua"))()
onCreate()
assert(dialogCount == 0 and prepareCount == 0, "Home does not prompt for storage on entry")
assert(next(loads) == nil and next(refreshes) == nil, "shell creation must not load/scan offscreen pages")
assert(shell.bound and #shell.destinations == 4)
for i, key in ipairs(keys) do
  assert(shell.destinations[i][1] == key and shell.destinations[i][2] ~= "")
end
assert(backCallbacks == 0, "root Back must fall through to system")
assert(__homeBuildPage("projects").key == "projects")
assert(builds.projects == 1 and not refreshes.projects)
__homeRefreshPage("projects")
assert(refreshes.projects == 1 and prepareCount == 0)
__homeUi.requestStoragePermission()
assert(permissionRequests == 1)
onStorageRequestResult(false)
assert(dialogCount == 0, "denial must not immediately open a dialog")
permission = true
onStorageRequestResult(true)
onResume()
assert(prepareCount == 1, "directory preparation must be once per host")
assert(not refreshes.conversations and not loads.conversations)
local nav = require "mods.utils.ActivityUtil"
assert(nav.setPending("open_project", createdDir))
local created = nav.peekPending()
assert(onResult("creator", created.action, created.payload, created.id) and not nav.peekPending())
assert(editorLaunch.path == nav.path("editor") and editorLaunch.args[1] == createdDir
  and editorLaunch.args[2] == createdDir .. "/main.lua")
assert(nav.setPending("open_agent_new", createdDir))
local conversation = nav.peekPending()
assert(onResult("creator", conversation.action, conversation.payload, conversation.id))
assert(editorLaunch.path == nav.path("editor") and editorLaunch.args[1] == createdDir and #editorLaunch.args == 1)
assert(nav.peekPending().token == conversation.token, "the editor owns completion of new-chat navigation")
assert(nav.ackPending(conversation))
__homeUi.selectPage("settings")
assert(shell.selected == 4)
__homeUi.selectTab(2)
assert(shell.selected == 2)
__homeUi.pageContentReady("projects")
assert(shell.contentReady == "projects")
__homePausePage("projects")
__homeDisposePage("projects")
assert(pauses.projects == 1 and disposes.projects == 1)
local oldRefresh, oldVisible = __homeRefreshPage, __homePageVisible
onDestroy()
local destroyedShell = shell
assert(destroyedShell.disposed and __homeUi == nil)
oldRefresh("projects")
oldVisible("projects")
assert(refreshes.projects == 1, "late callbacks cannot refresh destroyed host")
assert(__homeBuildPage("projects") == nil)

-- A recreated host rebinds named factories; no creator from the old instance is reused.
assert(loadfile(assets .. "activities/home/HomeActivity.lua"))()
onCreate()
assert(shell ~= destroyedShell and __homeBuildPage("settings").key == "settings")
onResume()
assert(prepareCount == 2)
assert(not pcall(__homeBuildPage, "unknown"))

-- Real static page modules must release cached Views when their Fragment view dies.
local helpAdapters = {}
local function helpClass(name)
  if name == "com.androlua.adapter.LuaRecyclerAdapter" then return function(_, data, layout)
    local adapter = { data = data, layout = layout, notifications = 0 }
    local function notify() adapter.notifications = adapter.notifications + 1 end
    adapter.notifyItemRangeInserted, adapter.notifyItemRangeRemoved, adapter.notifyItemRangeChanged = notify, notify, notify
    helpAdapters[#helpAdapters + 1] = adapter
    return adapter
  end end
  if name == "androidx.recyclerview.widget.LinearLayoutManager" then return function() return {} end end
  if name == "android.text.TextWatcher" then return function(implementation) return implementation end end
  if name == "android.view.View" then return { VISIBLE = 0, GONE = 8 } end
  if name == "android.view.inputmethod.EditorInfo" then return { IME_ACTION_SEARCH = 3 } end
  if name == "com.google.android.material.R" then return { style = {} } end
  return name
end
luajava.bindClass = helpClass
colors.getColorOnSurface = function() return 3 end
colors.getColorOnSurfaceVariant = function() return 4 end
colors.getColorPrimary = function() return 5 end
local wiringCount, inflateCount = 0, 0
local mcpShown, mcpDismissed, recycled = 0, 0, 0
package.loaded["mods.mcp.ServerUi"] = {
  show = function() mcpShown = mcpShown + 1 end,
  dismiss = function() mcpDismissed = mcpDismissed + 1 end,
}
-- Resource layout tables and styled attributes are supplied by the Android host.
local originalHeader, originalSettings = { "header" }, { "settings" }
local settingsSource = { "ScrollView", { "LinearLayout", originalHeader, originalSettings } }
res.layout.setting_layout = settingsSource
android.R.attr = { selectableItemBackground = 42 }
activity.obtainStyledAttributes = function(attrs)
  assert(attrs[1] == 42)
  return { getResourceId = function(index, fallback)
    assert(index == 0 and fallback == 0)
    return 73
  end, recycle = function() recycled = recycled + 1 end }
end
package.loaded["mods.settings.SettingsWiring"] = {
  apply = function() wiringCount = wiringCount + 1 end,
}
loadlayout = function(layout)
  inflateCount = inflateCount + 1
  return { generation = inflateCount, layout = layout }
end
local settingsPage = assert(loadfile(assets .. "activities/home/SettingsPage.lua"))()
AboutItem = {}
local settingsView = settingsPage.build()
assert(settingsPage.build() == settingsView and wiringCount == 1)
local mcpRow = settingsView.layout[2][3][2]
assert(mcpRow.clickable and mcpRow.focusable and mcpRow.backgroundResource == 73)
mcpRow.onClick()
assert(mcpShown == 1 and recycled == 1)
assert(settingsView.layout[2][2] == originalHeader and settingsView.layout[2][4] == originalSettings)
assert(#settingsSource[2] == 3 and settingsSource[2][3] == originalSettings,
  "MCP composition must not mutate the cached resource layout")
settingsPage.dispose()
assert(mcpDismissed == 1, "disposing Settings must dismiss its MCP dialog")
assert(settingsPage.build() ~= settingsView and wiringCount == 2,
  "re-created Settings fragment must rewire new controls")
assert(recycled == 2 and #settingsSource[2] == 3, "rebuild must not accumulate MCP rows")

do
  -- The About dialog stays open if its QQ deep link fails; show feedback in that window.
  local previousLoad, previousBind, previousStart = loadlayout, luajava.bindClass, activity.startActivity
  local dialogViews, openFails = {}, true
  this.getVersionName = function() return "73" end
  res.string.please_install_qq = "QQ isn't installed"
  for _, name in ipairs({ "android.widget.LinearLayout", "com.google.android.material.textview.MaterialTextView" }) do
    package.loaded[name] = helpClass(name)
  end
  res.layout.dialog_about = assert(loadfile(assets .. "res/layout/dialog_about.lua"))()
  loadlayout = function(layout, binding)
    assert(layout == res.layout.dialog_about)
    for _, child in ipairs(layout) do
      if type(child) == "table" and child.id then
        local view = { text = child.text, visibility = child.visibility }
        view.setVisibility = function(value) view.visibility = value end
        binding[child.id] = view
      end
    end
    dialogViews = binding
    return {}
  end
  luajava.bindClass = function(name)
    if name == "com.google.android.material.dialog.MaterialAlertDialogBuilder" then
      local dialog = {}
      for _, method in ipairs({ "setTitle", "setView", "setPositiveButton", "setNegativeButton", "setNeutralButton", "show" }) do
        dialog[method] = function() return dialog end
      end
      return function() return dialog end
    end
    if name == "android.content.Intent" then
      return setmetatable({ ACTION_VIEW = "view" }, { __call = function(_, _, url) return url end })
    end
    if name == "android.net.Uri" then return { parse = function(url) return url end } end
    error("Unexpected class in About feedback: " .. name)
  end
  activity.startActivity = function(url)
    assert(url:match("^mqqapi://"))
    if openFails then error("No activity for QQ") end
  end
  AboutItem.onClick()
  assert(dialogViews.qqUnavailable.visibility == "gone")
  dialogViews.author.onClick()
  assert(dialogViews.qqUnavailable.text == res.string.please_install_qq and dialogViews.qqUnavailable.visibility == 0)
  openFails = false
  dialogViews.author.onClick()
  assert(dialogViews.qqUnavailable.visibility == 8)
  loadlayout, luajava.bindClass, activity.startActivity = previousLoad, previousBind, previousStart
end

-- Actual Help keeps card/section data but only inflates a constant-size shell.
local openedDoc
package.loaded["mods.utils.ActivityUtil"] = { open = function(route, file) openedDoc = route .. ":" .. file end }
res.string.clear = "Clear"
res.string.help_search_hint = "Search help docs"
res.string.help_category_all = "All topics"
res.string.help_no_results = "No matching articles"
res.string.help_result_count = "%s · Results: %d"
local sampleCatalog = {
  { title = "Start", items = {
    { title = "Projects", desc = "A longer guide description", file = "home_en.html" },
    { title = "Config", desc = "Project settings", file = "init_lua_en.html", tags = "SDK" },
  } },
  { title = "Code", items = { { title = "Layouts", desc = "Layout reference", file = "module_loadlayout.html" } } },
}
package.loaded["mods.help.DocCatalog"] = sampleCatalog
local helpInflations = 0
loadlayout = function(node, target)
  helpInflations = helpInflations + 1
  local v = { node = node, children = {}, text = node.text, visibility = node.visibility }
  v.addView = function(child)
    if node.id == "categories" then assert(child.id, "chip ID must be assigned before adding it") end
    v.children[#v.children + 1] = child
  end
  v.setId = function(id) v.id = id end
  v.setVisibility = function(value) v.visibility = value end
  v.setOnClickListener = function(listener) v.onClick = listener end
  v.setLayoutManager = function(manager) v.manager = manager end
  v.setAdapter = function(adapter) v.adapter = adapter end
  v.getHeight = function() return v.height or 0 end
  v.scrollToPosition = function(position) v.position = position end
  v.setExpanded = function(expanded) v.expanded = expanded end
  v.setFreezesText = function() end
  v.addTextChangedListener = function(watcher) v.watcher = watcher end
  v.removeTextChangedListener = function(watcher) assert(v.watcher == watcher) v.watcher = nil end
  v.setOnEditorActionListener = function(listener) v.editorListener = listener end
  v.setText = function(text)
    v.text = text
    if v.watcher then v.watcher.afterTextChanged(text) end
  end
  v.hasFocus = function() return false end
  v.setOnCheckedStateChangeListener = function(listener) v.checkedListener = listener end
  v.check = function(id)
    v.checked = id
    if v.checkedListener then
      v.checkedListener(v, { size = function() return 1 end, get = function() return id end })
    end
  end
  for i = 2, #node do v.addView(loadlayout(node[i], target)) end
  if node.id and target then target[node.id] = v end
  return v
end
local function findView(view, id)
  if view.node.id == id then return view end
  for _, child in ipairs(view.children) do
    local found = findView(child, id)
    if found then return found end
  end
end
local helpPage = assert(loadfile(assets .. "activities/home/HelpPage.lua"))()
local populatedHelp = helpPage.build()
assert(helpPage.build() == populatedHelp)
local docList = findView(populatedHelp, "docList")
assert(populatedHelp.children[1] == docList, "Home must keep its existing saved-state slot for the list")
assert(docList.node.paddingLeft == "20dp")
local docs, docLayout = docList.adapter.data, docList.adapter.layout
assert(#docs == 3 and docs[1].section.visibility == 0 and docs[2].section.visibility == 8 and docs[3].section.text == "Code")
local docCard = docLayout[3]
assert(docCard.minHeight == "72dp" and docCard.radius == "16dp" and docLayout.layout_marginBottom == "12dp",
  "help articles keep their rounded card and row spacing")
assert(docCard[2][3].maxLines == 2, "help descriptions retain their two-line space")
local shellInflations = helpInflations
local search = findView(populatedHelp, "docSearch")
local categories = findView(populatedHelp, "categories")
assert(categories.children[1].node.styleAttr == "?attr/chipStyle" and categories.children[1].node.checkable)
local empty = findView(populatedHelp, "docEmpty")
local docResults = findView(populatedHelp, "docResults")
local resetCategory = findView(populatedHelp, "resetCategory")
search.setText("  config ")
assert(#docs == 1 and docs[1].title == "Config" and docs[1].section.text == "Start")
search.setText(" LONGER GUIDE ")
assert(#docs == 1 and docs[1].title == "Projects")
search.setText(" sdk ")
assert(#docs == 1 and docs[1].title == "Config", "search matches tags after trim and ASCII case-folding")
categories.check(categories.children[3].id)
assert(#docs == 0 and empty.visibility == 0 and search.text == " sdk ", "category and query intersect")
assert(docResults.text == "Code · Results: 0" and resetCategory.visibility == 0)
resetCategory.onClick()
assert(#docs == 1 and docs[1].title == "Config" and docResults.text == "All topics · Results: 1")
categories.check(categories.children[3].id)
findView(populatedHelp, "clearSearch").onClick()
assert(#docs == 1 and docs[1].title == "Layouts" and empty.visibility == 8, "clear retains category")
categories.check(categories.children[1].id)
search.setText("Code")
assert(#docs == 1 and docs[1].section.text == "Code", "category names are searchable")
search.setText("[%")
assert(#docs == 0, "search terms are literal")
search.setText("  ")
assert(#docs == 3, "a whitespace-only search is empty")

categories.check(categories.children[2].id)
search.setText("projects")
docList.position = 11
local notificationsBeforeOpen = docList.adapter.notifications
docs[1].docRow.onClick()
assert(openedDoc == "help:home_en.html")
assert(helpPage.build() == populatedHelp and search.text == "projects" and docList.position == 11
  and docList.adapter.notifications == notificationsBeforeOpen, "opening an article leaves the calling list intact")
helpPage.dispose()
assert(search.watcher == nil and categories.checkedListener == nil and docList.adapter == nil)
local rebuiltHelp = helpPage.build()
assert(rebuiltHelp ~= populatedHelp, "re-created Help fragment must get a fresh, unparented View")
local rebuiltSearch, rebuiltCategories = findView(rebuiltHelp, "docSearch"), findView(rebuiltHelp, "categories")
assert(rebuiltSearch.text == "projects" and rebuiltCategories.checked == rebuiltCategories.children[2].id)
assert(#findView(rebuiltHelp, "docList").adapter.data == 1, "restored controls and rows agree before scroll restoration")
rebuiltSearch.setText("")
rebuiltCategories.check(rebuiltCategories.children[1].id)
helpPage.dispose()
local items = sampleCatalog[1].items
for i = 1, 2000 do items[#items + 1] = { title = "Doc " .. i, desc = "Reference", file = "doc" .. i .. ".html" } end
local beforeLargeCatalog = helpInflations
helpPage.build()
assert(helpInflations - beforeLargeCatalog == shellInflations, "catalog size must not increase shell View inflation count")
assert(#helpAdapters[#helpAdapters].data == 2003)
helpPage.dispose()
print("PERF Help: 3 vs 2003 documents -> identical shell View inflation count (row inflation remains RecyclerView-owned)")

-- Real reader and bilingual resolution; launching Help is a separate Activity.
local title, content, loaded, client, keyListener, external
local finishes, stops, listLoads = 0, 0, 0
local window = { setSoftInputMode = function(mode) assert(mode == 0x10) end }
activity.getWindow = function() return window end
activity.setTitle = function(value) title = value end
activity.setContentView = function(view) content = view end
activity.getSupportActionBar = function() return function(props) assert(props.DisplayHomeAsUpEnabled) end end
activity.startActivity = function(intent) external = intent end
activity.finish = function() finishes = finishes + 1 end
this.dynamicColor = function() end
colors.getColorBackground = function() return 6 end
android.R.id = { home = 1 }
local classes = {
  ["android.graphics.drawable.ColorDrawable"] = function(color) return color end,
  ["android.content.Intent"] = setmetatable({ ACTION_VIEW = "view" }, { __call = function(_, action, uri)
    assert(action == "view")
    return uri
  end }),
  ["android.net.Uri"] = { parse = function(uri) return uri end },
  ["android.view.KeyEvent"] = { KEYCODE_BACK = 4, ACTION_UP = 1 },
  ["com.androlua.LuaWebView$LuaWebViewClient"] = function(callbacks) return callbacks end,
}
luajava.bindClass = function(name) return classes[name] or helpClass(name) end
res.language = "en"
local english = {}
assert(loadfile(assets .. "res/string/en.lua", "t", english))()
res.string = english
res.layout.help_layout = assert(loadfile(assets .. "res/layout/help_layout.lua"))()
local inflate = loadlayout
local settings, removed, detached = {}, {}, 0
loadlayout = function(layout, views)
  local view = inflate(layout, views)
  if views and views.webView then
    local web = views.webView
    web.getSettings = function()
      return setmetatable({}, { __index = function(_, name)
        return function(value) settings[name] = value end
      end })
    end
    web.removeJavascriptInterface = function(name) removed[name] = true end
    web.setWebViewClient = function(value) client = value end
    web.setOnKeyListener = function(value) keyListener = value end
    web.loadUrl = function(url) loaded = url end
    web.stopLoading = function() stops = stops + 1 end
    web.getParent = function()
      return { removeView = function(child) assert(child == web); detached = detached + 1 end }
    end
  end
  return view
end
package.loaded["mods.help.DocCatalog"] = nil
package.loaded["mods.help.DocList"] = nil
package.preload["mods.help.DocList"] = function()
  listLoads = listLoads + 1
  return assert(loadfile(assets .. "mods/help/DocList.lua"))()
end

local openHelp = assert(loadfile(assets .. "activities/help/HelpActivity.lua"))
local docRoot = "file:///android_asset/res/doc/"
local up = { getItemId = function() return android.R.id.home end }
openHelp("agent")
assert(title == "AI Chat" and loaded == docRoot .. "agent_en.html" and listLoads == 0)
assert(settings.setAllowFileAccess == false and settings.setAllowContentAccess == false
  and settings.setBlockNetworkLoads and removed.lua and removed.java_obj)
assert(client.shouldOverrideUrlLoading(nil, docRoot .. "agent_en.html#configuration") == false)
assert(client.shouldOverrideUrlLoading(nil, docRoot .. "home_zh.html#项目") == false)
assert(client.shouldOverrideUrlLoading(nil, "file:///other/home_en.html") == true)
assert(client.shouldOverrideUrlLoading(nil, docRoot .. "doc.js") == true and not external)
assert(client.shouldOverrideUrlLoading(nil, "https://example.org/guide") == true and external == "https://example.org/guide")
client.onPageStarted(nil, docRoot .. "home_zh.html#项目")
client.onReceivedError(nil, -1, "missing", docRoot .. "doc.js")
assert(findView(content, "webFailure").visibility == 8, "subresource errors do not cover the article")
client.onReceivedError(nil, -2, "missing", docRoot .. "home_zh.html")
client.onPageFinished(nil, docRoot .. "home_zh.html#项目")
assert(findView(content, "webFailure").visibility == 0, "a finish callback does not clear a main document error")
findView(content, "retryArticle").onClick()
assert(loaded == docRoot .. "home_zh.html#项目" and findView(content, "webLoading").visibility == 0)
client.onPageFinished(nil, loaded)
assert(findView(content, "webLoading").visibility == 8)
keyListener(nil, 4, { getAction = function() return 1 end, isCanceled = function() return false end })
assert(finishes == 1, "article Back finishes even after following links")
onDestroy()
assert(stops == 1 and detached == 1 and keyListener == nil)

openHelp("home_zh.html#项目")
assert(loaded == docRoot .. "home_zh.html#项目" and listLoads == 0)
onOptionsItemSelected(up)
assert(finishes == 2 and listLoads == 0, "article Up finishes without constructing a catalog")
onDestroy()
res.language = "zh-rTW"
local chineseCatalog = assert(loadfile(assets .. "mods/help/DocCatalog.lua"))()
assert(select(2, chineseCatalog.resolve("agent")) == "agent_zh.html")
assert(select(2, chineseCatalog.resolve("NeLua 布局属性")) == "nelua_layout.html")
assert(select(2, chineseCatalog.resolve("LuaJ++")) == "LuaJ++.html", "monolingual articles keep their original file")
res.language = "en"

loaded = nil
openHelp()
local standaloneSearch = findView(content, "docSearch")
local categoryStrip = findView(content, "categoryStrip")
assert(title == "Help" and loaded == nil and standaloneSearch and listLoads == 1, "editor Help uses the same catalog")
standaloneSearch.setText(" asynchronous http ")
local standaloneRows = findView(content, "docList").adapter.data
assert(#standaloneRows == 1 and standaloneRows[1].title == "okhttp")
standaloneSearch.setText("コンポーネント")
assert(#standaloneRows == 0, "Japanese categories do not change English search results")
onOptionsItemSelected(up)
assert(finishes == 3, "catalog Up finishes without a result or replacement editor")
onDestroy()
assert(standaloneSearch.watcher == nil)
openHelp("../main.lua")
assert(loaded == nil and findView(content, "docSearch"), "unknown routes safely show the catalog")
local recreatedStrip = findView(content, "categoryStrip")
assert(categoryStrip ~= recreatedStrip and categoryStrip.id and categoryStrip.id == recreatedStrip.id,
  "standalone Help keeps a stable category scroller ID across view recreation")
onDestroy()

local japanese = {}
assert(loadfile(assets .. "res/string/ja.lua", "t", japanese))()
res.language, res.string = "ja", japanese
res.layout.help_layout = assert(loadfile(assets .. "res/layout/help_layout.lua"))()
package.loaded["mods.help.DocCatalog"] = nil
package.loaded["mods.help.DocList"] = nil
openHelp()
assert(title == "ヘルプ", "the Japanese catalog has a localized title")
local japaneseSearch = findView(content, "docSearch")
assert(japaneseSearch.node.hint == japanese.help_search_hint)
local japaneseRows = findView(content, "docList").adapter.data
japaneseSearch.setText("コンポーネント")
local foundComponents = false
for _, row in ipairs(japaneseRows) do
  if row.section.text == "コンポーネント" then foundComponents = true end
end
assert(foundComponents, "Japanese category names are searchable")
japaneseSearch.setText("非同期の HTTP")
assert(#japaneseRows == 1 and japaneseRows[1].title == "okhttp", "Japanese descriptions are searchable")
onDestroy()
openHelp("agent")
assert(title == "AI チャット" and loaded == docRoot .. "agent_en.html",
  "Japanese UI uses the English article when there is no Japanese document")
onDestroy()

print("ALL-PASS Home shell, shared help catalog, article routes and view disposal")
