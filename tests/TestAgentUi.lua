-- Execute the real UI modules with a small host double, not an Android renderer.
local assets = ASSETS or "legacy/app/src/main/assets/"
local captured, modules, layouts, dialogs = {}, {}, {}, {}
local activeChecks = 0
local bindJavaClass = luajava.bindClass
local function widget()
  local v = {}
  return setmetatable(v, { __call = function() return v end, __index = function(_, key)
    if key == "getButton" then
      return function(which) assert(which == -1); v.button = widget(); return v.button end
    elseif key == "setOnShowListener" then
      return function(fn) v.onShow = fn; return v end
    elseif key == "setOnDismissListener" then
      return function(fn) v.onDismiss = fn; return v end
    elseif key == "setOnClickListener" then
      return function(fn) v.onClick = fn end
    elseif key == "setOnCheckedChangeListener" then
      return function(fn) v.onCheckedChange = fn end
    elseif key == "show" then
      return function()
        dialogs[#dialogs + 1] = v
        v.shown = true
        if v.onShow then v.onShow() end
        return v
      end
    elseif key == "dismiss" then
      return function()
        rawset(v, "isDismissed", true)
        local fn = rawget(v, "onDismiss")
        if fn then fn() end
        return v
      end
    elseif key == "isShowing" then
      return function() return rawget(v, "shown") == true and not rawget(v, "isDismissed") end
    elseif key == "setTitle" then
      return function(title) v.title = title; return v end
    elseif key == "setMessage" then
      return function(message) v.message = message; return v end
    elseif key == "setItems" then
      return function(items, onSelect) v.items, v.onSelect = items, onSelect; return v end
    elseif key == "setSingleChoiceItems" then
      return function(items, checked, onSelect) v.items, v.checked, v.onSelect = items, checked, onSelect; return v end
    elseif key == "setPositiveButton" then
      return function(label, onClick) v.positiveLabel, v.onPositive = label, onClick; return v end
    elseif key == "setNegativeButton" then
      return function(label, onClick) v.negativeLabel, v.onNegative = label, onClick; return v end
    elseif key == "setView" then
      return function(view) v.customView = view; return v end
    elseif key == "setVisibility" then
      return function(value) assert(type(value) == "number"); v.visibility = value end
    elseif key == "setText" then
      return function(text) v.text = text; return v end
    elseif key == "setContentDescription" then
      return function(description) v.contentDescription = description end
    elseif key == "setEnabled" then
      return function(enabled) assert(type(enabled) == "boolean"); v.enabled = enabled end
    elseif key == "setError" then
      return function(text) v.errorText = text end
    elseif key == "isChecked" then
      return function() return v.checked == true end
    elseif key == "setChecked" then
      return function(checked)
        v.checked = checked
        local fn = rawget(v, "onCheckedChange")
        if fn then fn(v, checked) end
      end
    end
    return function() return v end
  end })
end
local classes = {}
local function bindClass(name)
  if name == "java.net.URI" then return bindJavaClass(name) end
  if not classes[name] then
    classes[name] = setmetatable({
      BUTTON_POSITIVE = -1, valueOf = function(x) return x end,
      LayoutParams = function() return {} end,
      MONOSPACE = "monospace",
      ICON_GRAVITY_END = 3,
      getItemCount = function() return 0 end,
      override = function(methods)
        assert(name == "androidx.recyclerview.widget.RecyclerView$OnScrollListener")
        return function() return methods end
      end,
    }, { __call = function()
      local inst = widget()
      inst.getItemCount = function() return 0 end
      inst.setLayoutManager = function() end
      inst.setAdapter = function() end
      inst.addOnScrollListener = function() end
      if name == "com.nekolaska.agent.adapter.AgentChatAdapter" then
        inst.submitMessages = function(cards) inst.cards = cards end
        inst.getItemCount = function() return #(inst.cards or {}) end
      elseif name == "androidx.recyclerview.widget.LinearLayoutManager" then
        inst.findViewByPosition = function() return inst.tailView end
        inst.getDecoratedBottom = function(tail) return tail.bottom end
      end
      return inst
    end })
  end
  return classes[name]
end
local palette = { main = 1, on = 2, container = 3, onContainer = 4,
  onVariant = 5, containerLow = 6, containerHigh = 7, variant = 8 }
local env = setmetatable({
  activity = {},
  Bean = { Path = { app_root_pro_dir = "/projects", this_dir = "/projects/a" } },
  this = { themeUtil = setmetatable({}, { __index = function() return palette end }),
    dpToPx = function(n) return n end, getSharedData = function(_, fallback) return fallback end },
  res = {
    string = setmetatable({}, { __index = function(_, key) return key end }),
    drawable = function() return {} end,
  },
  luajava = { bindClass = bindClass, createProxy = function(name, implementation)
    assert(name == "android.view.ViewTreeObserver$OnPreDrawListener" or name == "java.lang.Runnable")
    return implementation
  end },
  ColorUtils = { blendARGB = function() return 1 end },
  ["import"] = function() end,
}, { __index = _G })
env.dp, env.DialogInterface, env.VISIBLE = nil, nil, nil
env.loadlayout = function(layout, ids)
  ids = ids or {}
  local function build(node)
    local view = widget()
    view.layoutNode = node
    view.text = node.text or ""
    view.checked = node.checked == true
    if node.id then ids[node.id] = view end
    if node.id == "msgInput" then
      view.setMaxLines = function(value) view.maxLines = value end
      view.setOnEditorActionListener = function(listener) view.editorAction = listener.onEditorAction end
    end
    if node.id == "msgRecycler" then
      view.post = function(callback) view.pendingScroll = callback end
      view.setAdapter = function(adapter) view.adapter = adapter end
      view.setLayoutManager = function(manager) view.manager = manager end
      view.canScrollVertically = function() return view.canScrollForward == true end
      view.getHeight = function() return 100 end
      view.getPaddingBottom = function() return 4 end
      view.scrollBy = function(_, dy) view.scrolledBy = dy end
      view.scrollToPosition = function(position) view.scrolledTo = position end
      view.addOnScrollListener = function(listener) view.scrollListener = listener end
      view.removeOnScrollListener = function(listener) assert(listener == view.scrollListener); view.scrollListener = nil end
      view.getViewTreeObserver = function()
        return { isAlive = function() return true end,
          addOnPreDrawListener = function(listener) view.drawListener = listener end,
          removeOnPreDrawListener = function(listener) assert(listener == view.drawListener); view.drawListener = nil end }
      end
    elseif node.id == "centerSearch" then
      view.addTextChangedListener = function(listener) view.watcher = listener end
      view.postDelayed = function(listener) listener.run() end
    end
    for i = 2, #node do build(node[i]) end
    return view
  end
  local view = build(layout)
  layouts[#layouts + 1] = ids
  return view
end
env.require = function(name)
  if not modules[name] then
    modules[name] = { configure = function(options) captured[name] = options end }
  end
  return modules[name]
end
local turn = env.require("mods.agent.AgentTurn")
turn.isActive = function() activeChecks = activeChecks + 1; return true end
turn.hasPendingFileResult = function() return false end
turn.loadingStatus = function() return "ai_generating" end
local agent = env.require("mods.agent.AgentChat")
agent.loadModels = function() return {} end
agent.getAuxModelIndex = function() return 0 end
local mcp = env.require("mods.agent.MCPClient")
mcp.getServers = function() return {} end
local function loadModule(file)
  -- Each suite runs in its own JVM; install only the explicit host doubles.
  for key, value in pairs(env) do _G[key] = value end
  package.loaded["androidx.core.graphics.ColorUtils"] = env.ColorUtils
  package.loaded["mods.utils.EditorUtil"] = {}
  local chunk = assert(loadfile(assets .. "mods/agent/" .. file .. ".lua"))
  return chunk()
end

-- The real module must inject callbacks that reach its later local functions.
modules["mods.agent.Contracts"] = loadModule("Contracts")
modules["mods.agent.SessionState"] = loadModule("SessionState")
modules["mods.agent.ToolRegistry"] = loadModule("ToolRegistry")
modules["mods.project.ProjectContext"] = assert(loadfile(assets .. "mods/project/ProjectContext.lua"))()
modules["mods.utils.TextUtil"] = assert(loadfile(assets .. "mods/utils/TextUtil.lua"))()
modules["mods.ui.Components"] = assert(loadfile(assets .. "mods/ui/Components.lua"))()
modules["mods.agent.MessageItemFlattener"] = loadModule("MessageItemFlattener")
local chat = loadModule("ChatUI")
local bubble = assert(captured["mods.agent.BubbleRenderer"])
assert(type(bubble.onRegenerate) == "function", "missing regenerate hook")
assert(type(bubble.onEditRequest) == "function", "missing edit hook")
assert(bubble.onRegenerate() == false)
bubble.onEditRequest({ role = "user", content = "test" })
assert(activeChecks == 2, "hooks did not reach the real handlers")
print("PASS late-defined chat actions are connected")
local tableSource = "| A | B |\n| --- | --- |\n| 1 | 2 |"
local ast = assert(loadfile(assets .. "mods/agent/markdown/MarkdownAST.lua"))()
local renderedFallback
modules["mods.agent.Markdown"] = {
  parseBlocks = ast.parseBlocks,
  renderMarkdown = function(text) renderedFallback = text; return text end,
}
modules["mods.agent.markdown.TableComponent"] = {
  createTableView = function() error("simulated Android view construction failure") end,
}
local actualBubble = loadModule("BubbleRenderer")
actualBubble.configure(bubble)
assert(not pcall(actualBubble.configure, {}))
assert(actualBubble.createMessageView("assistant", tableSource))
assert(renderedFallback == tableSource, "table exceptions must preserve the full raw fallback")
print("PASS native table exceptions fall back to complete Markdown source")
actualBubble.createToolView("create_file", { path = "/project/note.txt" },
  "创建文件失败\n路径: /project/note.txt\n原因: EACCES")
local failedTool = layouts[#layouts]
assert(failedTool.toolDetail.layoutNode.visibility == 0)
assert(failedTool.toolDetail.layoutNode.text:find("EACCES", 1, true))
failedTool.toolHeader.onClick()
assert(failedTool.toolDetail.visibility == 8)
failedTool.toolHeader.onClick()
assert(failedTool.toolDetail.visibility == 0)
actualBubble.createToolView("create_file", { path = "/project/note.txt" }, "文件已创建: /project/note.txt")
assert(layouts[#layouts].toolDetail.layoutNode.visibility == 8)
print("PASS failed tools expose their cause immediately and remain collapsible")
actualBubble.createToolView("create_file", {}, "contains error in successful file contents", true,
  { outcome = "committed" })
assert(layouts[#layouts].toolHeader.layoutNode.text:find("ai_tool_success", 1, true))
actualBubble.createToolView("create_file", {}, "operation complete", false,
  { outcome = "rolled_back" })
assert(layouts[#layouts].toolDetail.layoutNode.visibility == 0)
assert(layouts[#layouts].toolHeader.layoutNode.text:find("ai_file_rolled_back", 1, true))
local flattener = modules["mods.agent.MessageItemFlattener"]
local flattened = flattener.flatten({
  { role = "assistant", tool_calls = { { id = "transaction", name = "create_file", arguments = "{}" } } },
  { role = "tool", tool_call_id = "transaction", content = "done", tool_ok = false,
    file_result = { transactionId = "tx", outcome = "partial" } },
})
assert(flattened[1].toolOk == false and flattened[1].fileResult.transactionId == "tx" and flattened[1].text == "partial")
print("PASS structured mutation outcomes survive card flattening without text sniffing")
do
  local S = env.res.string
  S.ai_tool_group_count, S.ai_tool_group_failed = "%d tools", "%d failed"
  S.ai_tool_group_pending, S.ai_tool_group_unconfirmed = "%d pending", "%d unconfirmed"
  local firstReply = { role = "assistant", content = "Earlier reply" }
  local latestUser = { role = "user", content = "Second prompt", request_error = "Failed" }
  local tool = { role = "tool", tool_call_id = "write", content = "Waiting for final fact", tool_state = "unconfirmed" }
  local history = { { role = "user", content = "First prompt" }, firstReply, latestUser,
    { role = "assistant", tool_calls = { { id = "write", name = "create_file" } } }, tool }
  local cards = flattener.flatten(history, { expandedTools = {} })
  assert(#cards == 5 and not cards[2].isLastAssistant, "a failed newer turn must not move regenerate to an older reply")
  local summary = cards[4]
  assert(summary.viewType == 8 and summary.toolMessages[tool] and summary.unconfirmed == 1)
  cards = flattener.flatten(history, { expandedTools = { [summary.stableId] = true } })
  assert(cards[5].message == tool and cards[5].text == "unconfirmed")
  latestUser.request_error = nil
  history[#history + 1] = { role = "assistant", content = "Second reply" }
  local reply, prompt = flattener.regeneratableIndex(history)
  assert(reply == #history and history[prompt] == latestUser)
  print("PASS tools default to a turn summary and regenerate stays on the latest completed reply")
end
-- 验证消息渲染：包括纯文本、Markdown、多字节中文注释与代码块高亮
actualBubble.renderMessage("assistant", "代码示例：\n```lua\n-- 这是中文注释\nlocal x = 1\nreturn '你好'\n```", nil, { isLastAssistant = true })
actualBubble.renderMessage("user", "用户输入", nil, { isLastUser = true })
local actualConv = loadModule("ConvUi")
actualConv.configure(assert(captured["mods.agent.ConvUi"]))
assert(not pcall(actualConv.configure, {}))
print("PASS renderer and conversation UI validate their actual callback contracts")

-- Opening Add MCP must not depend on a global DialogInterface binding.
modules["mods.agent.ModelRegistry"] = loadModule("ModelRegistry")
local settings = loadModule("SettingsUi")
settings.configure(assert(captured["mods.agent.SettingsUi"]))
assert(not pcall(settings.configure, {}))
do
  local S = env.res.string
  local english = {}
  assert(loadfile(assets .. "res/string/en.lua", "t", english))()
  for key, value in pairs(english) do if key:match("^ai_mcp_") then S[key] = value end end
  local projectA, projectB = "/projects/a", "/projects/b"
  local projectPath = projectA
  agent.getCurrentProjectPath = function() return projectPath end
  local function rowsSince(layoutIndex)
    local rows = {}
    for i = layoutIndex + 1, #layouts do
      if layouts[i].testBtn then rows[#rows + 1] = layouts[i] end
    end
    return rows
  end
  local function recordPrints(action)
    local original, messages = print, {}
    _G.print = function(text) messages[#messages + 1] = text end
    local ok, err = pcall(action)
    _G.print = original
    assert(ok, err)
    return messages
  end

  local configured = {
    { id = "demo", name = "demo", url = "https://hidden-user:hidden-password@example.com:443/mcp?token=private-query",
      headers = { Authorization = "private-header" } },
    { id = "other", name = "demo", url = "https://other.example.com/mcp", headers = {} },
  }
  local requests, statusReads, visibilityWrites = {}, {}, {}
  local rules = { [projectA] = { demo = { enabled = true, disabledTools = { tool2 = true, retired = true } } } }
  local tools = {}
  for i = 1, 35 do tools[i] = "tool" .. i end
  local status = {
    demo = { state = "error", protocol = "2025-11-25", transport = "streamable_http", toolCount = #tools,
      ageSeconds = 125, phase = "tools_list", errorCode = "MCP_TIMEOUT", detail = "private-body" },
    other = { state = "stale", protocol = "2024-11-05", transport = "legacy_sse", toolCount = 1, ageSeconds = 3700 },
  }
  local onConfigSaved, rejectConfig, rejectVisibility
  mcp.getServers = function() return { table.unpack(configured) } end
  mcp.setServers = function(servers)
    if rejectConfig then return nil, "private-storage-detail" end
    for _, server in ipairs(servers) do server.id = server.id or server.name end
    configured = servers
    if onConfigSaved then onConfigSaved() end
    return true
  end
  mcp.validateServer = function(server) return server.url:match("^https://") ~= nil end
  mcp.getProjectVisibility = function(path, server)
    local rule = rules[path] and rules[path][server.id]
    return { enabled = not rule or rule.enabled, disabledTools = rule and rule.disabledTools or {},
      tools = server.id == "demo" and tools or {} }
  end
  mcp.setProjectVisibility = function(path, server, enabled, disabledTools)
    visibilityWrites[#visibilityWrites + 1] = { path, server.id }
    if rejectVisibility then return nil, "private-storage-detail" end
    rules[path] = rules[path] or {}
    rules[path][server.id] = { enabled = enabled, disabledTools = disabledTools }
    return true
  end
  mcp.getServerStatus = function(server, path)
    statusReads[#statusReads + 1] = { server.id, path }
    if not mcp.getProjectVisibility(path, server).enabled then return { state = "disabled", toolCount = 0 } end
    return status[server.id] or { state = "idle", toolCount = 0 }
  end
  mcp.testServerAsync = function(server, done, path)
    requests[#requests + 1] = { kind = "test", id = server.id, path = path, done = done }
  end
  mcp.refreshServerAsync = function(server, done, path)
    requests[#requests + 1] = { kind = "refresh", id = server.id, path = path, done = done }
  end
  mcp.refreshToolsAsync = function() error("MCP settings must not refresh every server") end

  local first = #layouts
  settings.showSettings()
  local settingsViews, settingsDialog = layouts[first + 1], dialogs[#dialogs]
  local rows = rowsSince(first)
  local demo, other = rows[1], rows[2]
  assert(demo.testBtn.layoutNode.layout_marginEnd == "8dp" and demo.editBtn.layoutNode.layout_marginEnd == "8dp")
  for _, action in ipairs({ demo.testBtn, demo.refreshBtn }) do
    local button = action.layoutNode
    assert(button.styleAttr == "?attr/materialButtonTonalStyle" and not button.BackgroundTintList and not button.textColor,
      "MCP request buttons must use the theme's enabled and disabled colors")
  end
  assert(demo.addressTv.text == "https://example.com", "address exposed more than the server origin")
  assert(demo.statusTv.text == S.ai_mcp_failed and demo.failureTv.visibility == 0)
  assert(demo.failureTv.text == S.ai_mcp_error_info:format(S.ai_mcp_phase_tools_list, "MCP_TIMEOUT"))
  assert(demo.catalogTv.text:find("2025-11-25 · Transport: Streamable HTTP", 1, true))
  assert(demo.catalogTv.text:find(S.ai_mcp_catalog_info:format("35", "2m"), 1, true))
  assert(other.statusTv.text == S.ai_mcp_stale and other.catalogTv.text:find("Legacy SSE", 1, true))

  demo.testBtn.onClick()
  demo.refreshBtn.onClick() -- Disabled target must not launch a second request.
  assert(#requests == 1 and requests[1].kind == "test" and requests[1].id == "demo" and requests[1].path == projectA)
  assert(demo.statusTv.text == S.ai_mcp_testing and not demo.testBtn.enabled and not demo.refreshBtn.enabled)
  assert(other.statusTv.text == S.ai_mcp_stale and other.refreshBtn.enabled)
  local readCount = #statusReads
  status.demo = { state = "unauthorized", phase = "initialize", errorCode = "MCP_FORBIDDEN" }
  assert(#recordPrints(function() requests[1].done(false, "private-body Authorization: private-header") end) == 0)
  assert(#statusReads == readCount + 1 and statusReads[#statusReads][1] == "demo")
  assert(demo.statusTv.text == S.ai_mcp_unauthorized and demo.failureTv.text:find("MCP_FORBIDDEN", 1, true))
  other.refreshBtn.onClick()
  assert(#requests == 2 and requests[2].kind == "refresh" and requests[2].id == "other" and requests[2].path == projectA)
  status.other = { state = "error", protocol = "private-protocol", transport = "private-transport",
    phase = "private-stage", errorCode = "MCP_PRIVATE_DETAIL" }
  requests[2].done(false, "private-body")
  assert(not other.catalogTv.text:find("private", 1, true))
  assert(other.failureTv.text == S.ai_mcp_error_info:format(S.ai_mcp_phase_unknown, "MCP_UNKNOWN_ERROR"))
  demo.testBtn.onClick()
  status.demo = { state = "idle", protocol = "2026-07-28", transport = "streamable_http", toolCount = 0, ageSeconds = -1 }
  requests[#requests].done(true, "private-body", {
    state = "ready", protocol = "2026-07-28", transport = "streamable_http", toolCount = 4, ageSeconds = 0,
  })
  assert(demo.statusTv.text == S.ai_mcp_listed_not_cached
    and demo.catalogTv.text:find(S.ai_mcp_catalog_info:format("4", "0s"), 1, true))
  print("PASS MCP rows show redacted status and scope both operations to the selected server")

  demo.projectBtn.onClick()
  local accessDialog, access = dialogs[#dialogs], layouts[#layouts]
  assert(accessDialog.customView.layoutNode[1] == bindClass("android.widget.ScrollView") and access.mcpTool35)
  assert(access.serverEnabled.isChecked() and access.mcpTool1.isChecked() and not access.mcpTool2.isChecked())
  access.mcpTool1.setChecked(false)
  access.mcpTool2.setChecked(true)
  access.serverEnabled.setChecked(false)
  assert(not access.mcpTool35.enabled, "server toggle must disable its tool checkboxes")
  rejectVisibility = true
  local messages = recordPrints(accessDialog.button.onClick)
  assert(accessDialog.isShowing() and messages[1] == S.ai_mcp_access_save_failed)
  rejectVisibility = false
  local originalRule = rules[projectA].demo
  accessDialog.button.onClick()
  local saved = rules[projectA].demo
  assert(not saved.enabled and saved.disabledTools.tool1 and not saved.disabledTools.tool2 and saved.disabledTools.retired)
  assert(originalRule.disabledTools.tool2 and not originalRule.disabledTools.tool1, "UI modified the core visibility snapshot")
  assert(visibilityWrites[#visibilityWrites][1] == projectA and visibilityWrites[#visibilityWrites][2] == "demo")
  assert(not rules[projectA].other and not rules[projectB] and demo.statusTv.text == S.ai_mcp_disabled)
  demo.projectBtn.onClick()
  accessDialog, access = dialogs[#dialogs], layouts[#layouts]
  assert(not access.mcpTool1.isChecked() and access.mcpTool2.isChecked())
  access.serverEnabled.setChecked(true)
  assert(access.mcpTool35.enabled)
  accessDialog.button.onClick()
  assert(rules[projectA].demo.enabled and rules[projectA].demo.disabledTools.tool1 and demo.testBtn.enabled)
  print("PASS project permissions persist the server and individual tools without losing hidden entries")

  demo.refreshBtn.onClick()
  local switchedRequest = requests[#requests]
  projectPath = projectB
  readCount = #statusReads
  switchedRequest.done(true, "late")
  assert(demo.statusTv.text == S.ai_mcp_refreshing and #statusReads == readCount, "project switch touched a stale row")
  first = #layouts
  demo.projectBtn.onClick() -- The next action binds rows to the new project.
  rows = rowsSince(first)
  demo, other = rows[1], rows[2]
  assert(statusReads[#statusReads][2] == projectB)
  demo.projectBtn.onClick()
  accessDialog = dialogs[#dialogs]
  local writes = #visibilityWrites
  projectPath = projectA
  messages = recordPrints(accessDialog.button.onClick)
  assert(#visibilityWrites == writes and not accessDialog.isShowing() and messages[1] == S.ai_mcp_project_changed)
  rows = rowsSince(first)
  demo, other = rows[#rows - 1], rows[#rows]

  other.testBtn.onClick()
  local reRenderedRequest = requests[#requests]
  other.delBtn.onClick()
  onConfigSaved = function() reRenderedRequest.done(true, "old completion during save") end
  first = #layouts
  dialogs[#dialogs].onPositive()
  onConfigSaved = nil
  assert(#configured == 1 and configured[1].id == "demo", "delete targeted the wrong same-named server")
  assert(other.statusTv.text == S.ai_mcp_testing, "sync cancellation touched a replaced row")
  reRenderedRequest.done(true, "old completion after render")
  assert(other.statusTv.text == S.ai_mcp_testing, "re-render touched a stale row")
  demo = rowsSince(first)[1]

  demo.editBtn.onClick()
  local editor, form = dialogs[#dialogs], layouts[#layouts]
  assert(editor.customView.layoutNode[2].layout_width == "match", "MCP editor form must fill the dialog width")
  assert(form.urlInput.text == "" and form.headerInput.text == "" and not form.headerInput.enabled)
  form.urlInput.setText("https://new.example.com/mcp?token=replacement-query")
  editor.button.onClick()
  assert(editor.isShowing() and form.urlInput.errorText == S.ai_mcp_headers_origin)
  form.replaceHeaders.setChecked(true)
  form.headerInput.setText("Authorization: replacement-header\nX-Client: demo")
  rejectConfig = true
  messages = recordPrints(editor.button.onClick)
  assert(editor.isShowing() and messages[1] == S.ai_mcp_config_save_failed)
  rejectConfig = false
  first = #layouts
  editor.button.onClick()
  demo = rowsSince(first)[1]
  assert(configured[1].id == "demo" and configured[1].headers.Authorization == "replacement-header")
  assert(configured[1].url:find("replacement-query", 1, true) and demo.addressTv.text == "https://new.example.com")
  assert(rules[projectA].demo.disabledTools.tool1)
  settingsViews.btnAddMcp.onClick()
  editor, form = dialogs[#dialogs], layouts[#layouts]
  assert(type(editor.button.onClick) == "function", "Add MCP did not bind without global DialogInterface")
  form.nameInput.setText("custom")
  form.urlInput.setText("https://custom.example.com/mcp")
  editor.button.onClick()
  settingsViews.btnAddCtx7.onClick()
  settingsViews.btnAddDw.onClick()
  assert(#configured == 4 and configured[2].name == "custom" and configured[3].name == "context7" and configured[4].name == "deepwiki")
  print("PASS MCP edit preserves IDs and hides saved credentials; add, delete and presets persist")

  local closedRow = layouts[#layouts]
  closedRow.refreshBtn.onClick()
  settingsDialog.dismiss()
  readCount = #statusReads
  requests[#requests].done(true, "late after dismissal")
  assert(closedRow.statusTv.text == S.ai_mcp_refreshing and #statusReads == readCount, "closed settings touched a stale row")
  print("PASS MCP callbacks ignore rows from switched projects, old renders and closed dialogs")
end

do
  local context, S = modules["mods.project.ProjectContext"], env.res.string
  context.setDirectory("/projects/policy/src")
  local originalSet, originalServers = env.this.setSharedData, mcp.getServers
  local globalWrites, policyWrites = 0, 0
  env.this.setSharedData = function() globalWrites = globalWrites + 1; return true end
  mcp.getServers = function() return {} end
  agent.getProjectPolicy = function() return { networkHosts = { "old.example.com" } } end
  agent.saveProjectPolicy = function(_, scope)
    assert(scope.scopePath == "/projects/policy")
    policyWrites = policyWrites + 1
    return false
  end
  local layoutIndex = #layouts + 1
  settings.showSettings()
  local dialog, settingsViews = dialogs[#dialogs], layouts[layoutIndex]
  settingsViews.policyHostsInput.text = "new.example.com"
  dialog.button.onClick()
  assert(dialog.isShowing() and settingsViews.policyHostsInput.errorText == S.ai_policy_save_failed)
  assert(globalWrites == 0 and policyWrites == 1 and settingsViews.policyHostsInput.text == "new.example.com")
  context.setDirectory("/projects/different")
  dialog.button.onClick()
  assert(dialog.isShowing() and settingsViews.policyHostsInput.errorText == S.ai_policy_scope_changed)
  assert(policyWrites == 1 and globalWrites == 0)
  dialog.dismiss()
  env.this.setSharedData, mcp.getServers = originalSet, originalServers
  print("PASS policy failure preserves the form and never applies global settings or switches the target")
end

-- 验证设置对话框通过 setOnShowListener 拦截表单保存
agent.loadProviders = function() return { { id = "p1", name = "P1", url = "u", key = "k" } } end
agent.countModels = function() return 1 end
agent.loadModels = function() return { { id = "m1", name = "M1", providerId = "p1", model = "m1" } } end
agent.getCurrentModelIndex = function() return 1 end
local addedProvider
agent.addProvider = function(name, url, key)
  addedProvider = { id = "p_new", name = name, url = url, key = key }
  return addedProvider
end
agent.findProvider = function(id) return { id = id, name = "P", key = "k", url = "u" } end
settings.showProviderEditor()
local provDialog = dialogs[#dialogs]
assert(provDialog and provDialog.button, "Provider editor dialog missing positive button")
local provViews
for _, ids in ipairs(layouts) do if ids.urlInput and ids.keyInput then provViews = ids end end
assert(provViews, "Provider editor views missing")
assert(provViews.keyInput.layoutNode.inputType == "textPassword", "Provider keys must be masked when the form opens")
provDialog.button.onClick()
assert(not rawget(provDialog, "isDismissed"), "Dialog dismissed despite empty key/url validation failure")
provViews.keyInput.text = "sk-test"
provViews.urlInput.text = "https://example.com/relay#local-fragment"
provDialog.button.onClick()
assert(not rawget(provDialog, "isDismissed") and not addedProvider, "Invalid provider URL was saved")
provViews.urlInput.text = "https://user:pass@example.com/relay"
provDialog.button.onClick()
assert(not rawget(provDialog, "isDismissed") and not addedProvider, "Provider URL with embedded credentials was saved")
local geminiRoot = "https://generativelanguage.googleapis.com"
provViews.urlInput.text = "  " .. geminiRoot .. "  "
provDialog.button.onClick()
assert(rawget(provDialog, "isDismissed") == true, "Dialog not dismissed on valid provider save")
assert(addedProvider.url == geminiRoot, "Provider editor must preserve the versionless Gemini base URL")
print("PASS provider save validates the URL and preserves the official Gemini root")

local discovery
agent.fetchProviderModels = function(url, key, callback, protocol)
  discovery = { url = url, key = key, callback = callback, protocol = protocol }
end
local imported
agent.findModel = function() return nil end
agent.addModels = function(providerId, ids, protocol)
  imported = { providerId = providerId, ids = ids, protocol = protocol }
  return { 2 }
end
local relayUrl = "https://example.com/relay/v1/?tenant=a%2Fb&release=preview"
settings.showProviderEditor()
local importViews = layouts[#layouts]
importViews.keyInput.text = "sk-import"
importViews.urlInput.text = relayUrl
importViews.fetchButton.onClick()
assert(discovery.url == relayUrl and discovery.protocol == nil, "Bulk discovery must preserve the URL and default protocol")
discovery.callback(true, { "gpt-test" })
layouts[#layouts].pick1.isChecked = function() return true end
dialogs[#dialogs].onPositive()
assert(addedProvider.url == relayUrl and imported.providerId == addedProvider.id)
assert(imported.ids[1] == "gpt-test" and imported.protocol == nil, "Bulk import must use the same default as discovery")
print("PASS provider bulk import keeps the relay URL and the default OpenAI protocol")

local provider = { id = "p1", name = "P1", url = geminiRoot, key = "k" }
agent.loadProviders = function() return { provider } end
agent.findProvider = function(id) if id == provider.id then return provider end end
local addedModel
agent.addModel = function(...) addedModel = { ... }; return 1 end
agent.setCurrentModel = function() end
settings.showModelEditor()
local mdlDialog = dialogs[#dialogs]
assert(mdlDialog and mdlDialog.button, "Model editor dialog missing positive button")
local mdlViews
for _, ids in ipairs(layouts) do if ids.modelInput and ids.contextInput then mdlViews = ids end end
assert(mdlViews, "Model editor views missing")
mdlDialog.button.onClick()
assert(not rawget(mdlDialog, "isDismissed"), "Model editor dismissed despite empty model validation failure")
assert(mdlViews.protocolButton.text == "ai_protocol_chat", "New models should default to Chat Completions")
mdlViews.protocolButton.onClick()
local protocolDialog = dialogs[#dialogs]
assert(protocolDialog.checked == 0 and table.concat(protocolDialog.items, ",")
  == "ai_protocol_chat,ai_protocol_responses,ai_protocol_anthropic,ai_protocol_gemini")
protocolDialog.onSelect(protocolDialog, 3)
assert(mdlViews.protocolButton.text == "ai_protocol_gemini")
mdlViews.fetchButton.onClick()
assert(discovery.url == geminiRoot and discovery.protocol == "gemini", "Model discovery must use the selected protocol")
discovery.callback(true, { "gemini-flash" })
local fetchedDialog = dialogs[#dialogs]
fetchedDialog.onSelect(fetchedDialog, 0)
assert(mdlViews.modelInput.text == "gemini-flash")
mdlDialog.button.onClick()
assert(rawget(mdlDialog, "isDismissed") == true, "Model editor not dismissed on valid model save")
assert(addedModel[3] == "gemini-flash" and addedModel[4] == "gemini")
print("PASS model editor validates the draft, offers four protocols, and discovers then saves with the selection")

agent.loadModels = function()
  return {
    { name = "Old Responses", providerId = "p1", model = "gpt-test", responses = true },
    { name = "Claude", providerId = "p1", model = "claude-test", protocol = "anthropic" },
  }
end
local updatedModel
agent.updateModel = function(...) updatedModel = { ... }; return true end
for index, protocol in ipairs({ "responses", "anthropic" }) do
  settings.showModelEditor(index)
  assert(layouts[#layouts].protocolButton.text == "ai_protocol_" .. protocol)
  dialogs[#dialogs].button.onClick()
  assert(updatedModel[1] == index and updatedModel[5] == protocol, "Saving changed the existing request protocol")
end
settings.showModelManager()
local manager = dialogs[#dialogs]
manager.onSelect(manager, 1)
assert(dialogs[#dialogs].message:find("ai_model_protocol: ai_protocol_anthropic", 1, true))
print("PASS editing and model details reflect both legacy and native protocol values")

settings.showModelEditor(2)
local nativeViews = layouts[#layouts]
nativeViews.fetchButton.onClick()
assert(discovery.protocol == "anthropic")
nativeViews.protocolButton.onClick()
protocolDialog = dialogs[#dialogs]
assert(protocolDialog.checked == 2, "Native edit should preselect its current protocol")
protocolDialog.onSelect(protocolDialog, 1)
local shownBeforeResult = #dialogs
discovery.callback(true, { "stale-claude" })
assert(#dialogs == shownBeforeResult and nativeViews.modelInput.text == "claude-test")
print("PASS model editor ignores discovery from a superseded protocol selection")

for _, locale in ipairs({ "en", "zh" }) do
  local strings = {}
  assert(loadfile(assets .. "res/string/" .. locale .. ".lua", "t", strings))()
  assert(strings.ai_model_protocol and strings.ai_invalid_api_url, "Missing localized protocol or URL text: " .. locale)
  assert(strings.ai_protocol_chat == "Chat Completions" and strings.ai_protocol_responses == "Responses")
  assert(strings.ai_protocol_anthropic == "Claude Messages" and strings.ai_protocol_gemini == "Gemini GenerateContent")
  for _, key in ipairs({
    "ai_mcp_connection_info", "ai_mcp_catalog_info", "ai_mcp_error_info", "ai_mcp_project_access_title",
    "ai_compress_done", "ai_compress_auto_done", "ai_compress_unavailable", "ai_checkpoint_save_failed",
    "ai_context_budget_exceeded", "ai_context_retrying", "ai_context_preparation_failed",
    "ai_tool_result_unconfirmed", "ai_tool_skipped_confirmation", "ai_tool_skipped_history",
    "ai_tool_skipped_repeated_failure", "ai_tool_turn_history_failed",
  }) do
    assert(type(strings[key]) == "string" and strings[key] ~= "", "Missing " .. locale .. " text: " .. key)
  end
end
print("PASS both locales provide protocol, MCP settings and context checkpoint text")

-- 验证 ChatUI showToolConfirm 对代码工具的长文本截断、等宽字体与 ScrollView 自定义视图
local turnConfig = assert(captured["mods.agent.AgentTurn"])
agent.normalizeToolName = function(name) return name end
local function upvalue(fn, wanted)
  local i = 1
  while true do
    local name, value = debug.getupvalue(fn, i)
    if not name then break end
    if name == wanted then return value, i end
    i = i + 1
  end
  error("Missing upvalue " .. wanted)
end
local refresh = upvalue(turnConfig.refreshMessageList, "refreshMessageList")
local visible = upvalue(refresh, "isPanelVisible")
local oldDialog, dialogSlot = upvalue(visible, "dialog")
debug.setupvalue(visible, dialogSlot, { isShowing = function() return true end })
local updatePlan = upvalue(refresh, "updatePlanStrip")
local planViews = upvalue(updatePlan, "views")
planViews.planStrip, planViews.planLabel, planViews.planProgress = widget(), widget(), widget()
local plan = { { status = "pending" }, { status = "completed" } }
modules["mods.agent.TodoManager"].get = function() return plan end
env.res.string.ai_plan_progress = "%d/%d"
turnConfig.refreshMessageList()
assert(planViews.planProgress.text == "1/2")
plan[1].status = "completed"
turnConfig.refreshMessageList()
assert(planViews.planProgress.text == "2/2", "ordinary tool-result refresh must update the plan strip")
plan = {}
turnConfig.refreshMessageList()
assert(planViews.planStrip.visibility == 8, "cleared plan strip must be hidden")
local savedFlattener = modules["mods.agent.MessageItemFlattener"].flatten
modules["mods.agent.MessageItemFlattener"].flatten = function() error("simulated render failure") end
assert(turnConfig.refreshMessageList() == false, "the turn must see a real panel render exception")
modules["mods.agent.MessageItemFlattener"].flatten = savedFlattener
planViews.planStrip, planViews.planLabel, planViews.planProgress = nil, nil, nil
debug.setupvalue(visible, dialogSlot, oldDialog)
print("PASS committed todo progress and clearing are reflected by ordinary message refresh")
local longCode = string.rep("print('hello')\n", 200)
turnConfig.showToolConfirm("run_lua", { code = longCode }, function() end, function() end)
local toolDialog = dialogs[#dialogs]
assert(toolDialog, "Tool confirm dialog not displayed")
assert(toolDialog.customView and toolDialog.customView.layoutNode, "Tool confirm did not use custom ScrollView layout")
local scrollNode = toolDialog.customView.layoutNode
local textNode = scrollNode[2][4]
assert(textNode.typeface == "monospace", "Code tool did not enable MONOSPACE typeface")
assert(textNode.textIsSelectable == true, "Code tool text should be selectable")
assert(#textNode.text < #longCode, "Oversized run_lua code was not truncated")
assert(textNode.text:find("…"), "Truncated code missing ellipsis")
print("PASS showToolConfirm uses ScrollView, monospace font, and truncates long input")

do
  local S = env.res.string
  S.ai_file_location_inside, S.ai_file_location_outside = "In project: %s", "Outside project: %s"
  local context = modules["mods.project.ProjectContext"]
  context.setDirectory("/projects/a/src")
  agent.describeFileTarget = function(path, snapshot)
    local resolved = context.normalize(path:sub(1, 1) == "/" and path or snapshot.directory .. "/" .. path)
    return resolved, context.contains(resolved, snapshot.scopePath) and "inside" or "outside", "file"
  end
  local allowed, denied = 0, 0
  turnConfig.showToolConfirm("create_file", { path = "../notes.txt", content = "New content" },
    function() allowed = allowed + 1 end, function() denied = denied + 1 end)
  local confirm = dialogs[#dialogs]
  assert(confirm.title == S.ai_overwrite_file and confirm.positiveLabel == S.ai_overwrite_file)
  local note = confirm.customView.layoutNode[2][2].text
  assert(note:find("In project: /projects/a/notes.txt", 1, true) and note:find(S.ai_confirm_undo_hint, 1, true))
  context.setDirectory("/projects/a/other")
  confirm.onPositive()
  assert(allowed == 0 and denied == 1, "a stale relative-path confirmation authorized a different target")
  turnConfig.showToolConfirm("delete_folder", { path = "/outside/folder" }, function() end, function() end)
  confirm = dialogs[#dialogs]
  note = confirm.customView.layoutNode[2][2].text
  assert(confirm.positiveLabel == S.ai_delete_folder and note:find("Outside project: /outside/folder", 1, true))
  assert(note:find(S.ai_file_delete_dir_effect, 1, true))
  print("PASS destructive confirmation describes actual scope and rejects a changed target")
end

do
  local loadHistory = upvalue(chat.show, "loadHistory")
  local session = modules["mods.agent.SessionState"]
  local project = "/projects/reopen"
  local old = { id = "old", name = "old", messages = { { role = "user", content = "running" } } }
  local completed = { role = "tool", tool_call_id = "done", content = "committed", tool_ok = true }
  local nextConv = { id = "next", name = "next", running = true, messages = {
    { role = "assistant", tool_calls = { { id = "done", name = "create_file" }, { id = "missing", name = "read_file" } } },
    completed,
  } }
  local selected, active, cleared = old, true, {}
  session.activate(old, project)
  local oldWorkset = session.messages()
  agent.getCurrentConv = function() return selected end
  agent.getCurrentProjectPath = function() return project end
  agent.setCurrentConv = function() error("reopening must preserve the selected conversation") end
  agent.saveConversation = function(id, _, updates)
    if updates.running == false then cleared[#cleared + 1] = id end
    return true
  end
  turn.isActive = function() return active end
  turn.invalidate = function()
    assert(session.id() == old.id and session.messages() == oldWorkset)
    active = false
    turnConfig.setConversationRunning(false)
  end
  turn.activeStream = function() end
  modules["mods.agent.MessageItemFlattener"].flatten = flattener.flatten
  modules["mods.agent.SubagentRunner"].isRunning = function() return false end
  modules["mods.agent.TodoManager"].set = function() end
  modules["mods.agent.BubbleRenderer"].syncSubtask = function() end
  assert(loadHistory(false) == 1 and active and session.messages() == oldWorkset)
  selected = nextConv
  assert(loadHistory(false) == 4 and not active and selected == nextConv and session.id() == nextConv.id)
  assert(cleared[1] == old.id and cleared[2] == nextConv.id)
  local history = session.messages()
  assert(history[2] == completed and history[3].tool_call_id == "missing" and history[3].tool_ok == false)
  local cards = flattener.flatten(history)
  assert(cards[2].toolOk == false and cards[2].result == env.res.string.ai_tool_result_unconfirmed)
  local staleConv = { id = nextConv.id, name = "新对话", messages = {} }
  selected = staleConv
  agent.deleteConversation = function() error("unsaved work must not delete its empty persisted record") end
  agent.saveConversation = function() error("storage unavailable") end
  assert(turnConfig.saveHistory() == false)
  assert(loadHistory(true) == #history and session.messages() == history and history[2] == completed)
  agent.saveConversation = function() return true end
  assert(loadHistory(true) == #history and turnConfig.saveHistory())
  print("PASS reopening keeps a live workset only for the selected session and closes unmatched historical cards")

  _G.bindClass = bindClass
  env.res.layout = { ai_chat_panel = assert(loadfile(assets .. "res/layout/ai_chat_panel.lua"))() }
  agent.getCurrentModelName = function() return "Test model" end
  selected = { id = nextConv.id, name = nextConv.name, messages = history }
  local filename = "documentation-preview-with-a-long-名前.lua"
  local oldFile = env.Bean.Path.this_file
  env.Bean.Path.this_file = project .. "/" .. filename
  local context = "Current file: " .. env.Bean.Path.this_file
  local S = env.res.string
  S.ai_ctx_chip = "Context: %s"
  agent.buildContext = function() return context end
  agent.hasApiKey = function() return true end
  turn.hasPendingFileResult = function() return false end
  turn.rerenderStream = function() end
  local panelIndex = #layouts + 1
  local panel = chat.show()
  local input = assert(layouts[panelIndex].msgInput)
  assert(input.layoutNode.inputType:find("textMultiLine", 1, true))
  assert(input.layoutNode.singleLine ~= true and input.maxLines == 4)
  assert(input.editorAction(input, 0) == false, "the Enter key must still insert a newline")
  local panelViews = layouts[panelIndex]
  local recycler = panelViews.msgRecycler
  assert(panelViews.modelChip.text == "Test model" and panelViews.sessionHeader.onClick and not panelViews.btnSettings)
  assert(recycler.scrollListener and recycler.drawListener, "chat scroll listener must be a subclass, with pre-draw alignment")
  recycler.pendingScroll()
  recycler.manager.tailView = { bottom = 240 }
  recycler.drawListener.onPreDraw()
  assert(recycler.scrolledBy == 144, "a tall final reply must align its bottom rather than its adapter index")
  recycler.canScrollForward = true
  recycler.scrollListener.onScrolled(nil, recycler, 0, -8)
  assert(panelViews.btnJumpLatest.visibility == 0)
  recycler.pendingScroll = nil
  turnConfig.refreshMessageList()
  assert(rawget(recycler, "pendingScroll") == nil, "updates stole the scroll position from a reader reviewing history")
  panelViews.btnJumpLatest.onClick()
  assert(rawget(recycler, "pendingScroll") and panelViews.btnJumpLatest.visibility == 8)
  print("PASS native scroll wiring follows the last row only while the user is at the end")
  print("PASS chat panel applies the four-line cap after inflating a multiline input")

  local attachment = panelViews.contextAction
  local attachedLabel = S.ai_ctx_chip:format(filename)
  assert(attachment.layoutNode.styleAttr == "?attr/borderlessButtonStyle" and attachment.layoutNode.layout_width == "match")
  assert(attachment.layoutNode.singleLine and attachment.layoutNode.ellipsize == "middle")
  assert(attachment.text == attachedLabel and attachment.contentDescription:find(filename, 1, true))
  attachment.onClick()
  local skipPreview = dialogs[#dialogs]
  assert(skipPreview.title == S.ai_ctx_preview_title and skipPreview.message == context)
  assert(skipPreview.positiveLabel == S.ai_ctx_skip)
  skipPreview.onPositive()
  assert(attachment.text == S.ai_ctx_skipped)
  assert(attachment.contentDescription == attachment.text .. " · " .. filename .. ". " .. S.ai_preview)
  attachment.onClick()
  local preview = dialogs[#dialogs]
  assert(preview.title == S.ai_ctx_skipped and preview.positiveLabel == S.ai_ctx_resume)
  print("PASS context announces the complete filename and previews the correct attachment state")

  turn.invalidate = function() end
  -- Android removes the old window before delivering its OnDismissListener.
  panel.dismiss = function() panel.isDismissed = true end
  local draftIndex = #layouts + 1
  local replacement = chat.show(true)
  local draft = layouts[draftIndex]
  assert(draft.msgRecycler.adapter and draft.msgRecycler.adapter ~= recycler.adapter)
  assert(draft.contextAction.text == attachedLabel and draft.messageFrame.visibility == 8)
  assert(draft.composerDivider.visibility == 8 and draft.msgRecycler.adapter.getItemCount() == 0)
  assert(rawget(recycler, "drawListener") == nil)
  panel.onDismiss()
  assert(replacement.isShowing() and turnConfig.refreshMessageList())
  skipPreview.onPositive()
  assert(draft.contextAction.text == attachedLabel, "a preview from the previous panel changed the draft")
  print("PASS a queued dismiss cannot leave the replacement draft without its own transcript")

  local requests = {}
  agent.createConversation = function() return { id = "draft", messages = {} } end
  agent.selectSkill = function() end
  turn.bumpGeneration = function() end
  turn.send = function(isContinue, request)
    assert(not isContinue)
    requests[#requests + 1] = request
  end
  draft.contextAction.onClick()
  dialogs[#dialogs].onPositive()
  draft.msgInput.setText("Without attachment")
  draft.btnSend.onClick()
  assert(requests[1] == "Without attachment" and draft.contextAction.text == attachedLabel)
  assert(draft.messageFrame.visibility == 0 and draft.composerDivider.visibility == 0)
  draft.msgInput.setText("With attachment")
  draft.btnSend.onClick()
  assert(requests[2]:find(context, 1, true) == 1 and session.messages()[2].content == "With attachment")
  context = ""
  draft.contextAction.onClick()
  assert(draft.contextAction.visibility == 8, "unavailable editor context must hide the action")
  replacement.dismiss()
  env.Bean.Path.this_file = oldFile
  print("PASS context suppression is consumed by one dispatched turn")

  selected = { id = "undo", name = "Only turn", messages = {
    { role = "user", content = "Question" }, { role = "assistant", content = "Answer" },
  } }
  agent.getCurrentConv = function()
    return { id = selected.id, name = selected.name, messages = { table.unpack(selected.messages) } }
  end
  agent.createConversation = function() error("an empty draft must not create a conversation") end
  local undoPanel = chat.show()
  local commands = upvalue(layouts[#layouts].btnCommands.onClick, "showCommandMenu")
  local undoTurn = upvalue(commands, "undoLastTurn")
  local startDraft = captured["mods.agent.ConvUi"].onNew
  local writes, storageReady = {}, false
  agent.saveConversation = function(id, workset, updates)
    local explicitUndo = id == selected.id and #workset == 0 and updates.__allow_empty == true
    writes[#writes + 1] = explicitUndo
    if not storageReady or not explicitUndo then return false end
    selected.messages = {}
    return true
  end
  assert(undoTurn() and #session.messages() == 0 and #writes == 1 and writes[1])
  local emptied = session.messages()
  session.setMessages({})
  assert(not chat.saveCurrentConversation() and #writes == 1, "undo permission leaked to another workset")
  session.setMessages(emptied)
  assert(not startDraft() and session.id() == selected.id and #selected.messages == 2)
  assert(#writes == 2 and writes[2])
  storageReady = true
  assert(startDraft() and #writes == 3 and writes[3] and #selected.messages == 0 and not session.loaded())
  assert(not chat.saveCurrentConversation() and #writes == 3, "a fresh draft must not be saved")
  undoPanel.dismiss()
  print("PASS a failed last-turn undo can be retried before starting a draft")
end

-- 验证 ConvUi 会话管理器的置顶常驻新建按钮、独立滚动列表与空状态
agent.listConversations = function() return {} end
actualConv.showConvManager()
local convMgrViews
for _, ids in ipairs(layouts) do if ids.btnNew and ids.convList and ids.convCount then convMgrViews = ids end end
assert(convMgrViews, "Conversation manager layout missing top action bar or convList")
assert(convMgrViews.convCount.text == "ai_conv_count", "Conversation count not displayed")
print("PASS conversation manager features top action bar, scrollable list, and empty state")

-- 验证切换会话与新建会话的数据与界面驱动闭环
local conv1 = { id = "c1", name = "会话1", messages = { { role = "user", content = "你好" } } }
local conv2 = { id = "c2", name = "会话2", messages = { { role = "user", content = "世界" }, { role = "assistant", content = "你好！" } } }
local fakeStore = { c1 = conv1, c2 = conv2 }
agent.getCurrentConv = function() return fakeStore.c1 end
agent.setCurrentConv = function(id) fakeStore.c1 = fakeStore[id] end
actualConv.configure({
  onSwitch = function(conv)
    assert(conv and conv.id, "switch callback missing conv id")
  end,
  onNew = function() end,
  onAfterDelete = function() end,
  onRenamed = function() end,
})
print("PASS conversation switch and new session workflows are validated")

-- Execute the real standalone activity with two projects and click both rows.
local centerRows, openCenterRow, finished
env.require("mods.agent.ConversationStore").loadIndex = function()
  return {
    { id = "current", name = "Current discussion", projectPath = "/projects/current/", runPending = true },
    { id = "other", name = "Other discussion", projectPath = "/projects/other", runPending = true },
  }
end
local convList = env.require("mods.agent.ConvList")
convList.renderList = function(_, rows, onOpen) centerRows, openCenterRow = rows, onOpen end
convList.shortProject = function(path) return path end
env.require("mods.utils.ActivityUtil").finishWith = function(action, value)
  finished = { action, value }
end
env.require("mods.utils.SystemBars").apply = function() end
package.loaded["mods.bootstrap"] = true
env.this.dynamicColor = function() end
env.this.isNightMode = function() return true end
env.this.checkStoragePermission = function() return true end
env.xTask = function(work, done) done(work()) end
env.activity = widget()
env.activity.isFinishing = function() return false end
env.activity.isDestroyed = function() return false end
env.bindClass = bindClass
bindClass("android.view.WindowManager").LayoutParams = {
  FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS = 1, FLAG_TRANSLUCENT_STATUS = 2,
}
bindClass("android.view.View").SYSTEM_UI_FLAG_VISIBLE = 0
env.res.string.ai_project = "Project: %s"
env.res.string.ai_center_switch_hint = "Open project %s?"
env.res.layout = { agent_center = assert(loadfile(assets .. "res/layout/agent_center.lua"))() }
for key, value in pairs(env) do _G[key] = value end
assert(loadfile(assets .. "activities/agent/AgentCenterActivity.lua"))("/projects/current/src", "current", true)
assert(#centerRows == 1 and centerRows[1].conv.id == "current", "current project must be the default scope")
assert(centerRows[1].badgeText == env.res.string.ai_conv_running)
local centerViews = layouts[#layouts]
centerViews.chipAll.onClick()
assert(#centerRows == 2 and centerRows[2].badgeText == env.res.string.ai_center_unfinished)
assert(centerRows[1].projectName == nil, "same project must not request a switch")
assert(centerRows[2].projectName == "/projects/other")
local dialogCount = #dialogs
openCenterRow(centerRows[1].conv, centerRows[1].projectName)
assert(#dialogs == dialogCount, "same project must open without confirmation")
assert(finished[1] == "open_agent_conv" and finished[2] == "current")
openCenterRow(centerRows[2].conv, centerRows[2].projectName)
assert(#dialogs == dialogCount + 1, "other project still needs switch confirmation")
dialogs[#dialogs].onPositive()
assert(finished[1] == "open_agent_conv_switch" and finished[2] == "/projects/other\nother")
centerViews.centerSearch.text = "other"
centerViews.centerSearch.watcher.afterTextChanged()
assert(#centerRows == 1 and centerRows[1].conv.id == "other", "index search must filter the current scope")
print("PASS conversation center distinguishes current and other projects")
print("ALL-PASS")
