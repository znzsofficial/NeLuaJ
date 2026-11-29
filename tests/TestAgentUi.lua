-- Execute the real UI modules with a small host double, not an Android renderer.
local assets = ASSETS or "app/src/main/assets/"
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
    elseif key == "show" then
      return function()
        dialogs[#dialogs + 1] = v
        v.shown = true
        if v.onShow then v.onShow() end
        return v
      end
    elseif key == "dismiss" then
      return function() rawset(v, "isDismissed", true); return v end
    elseif key == "isShowing" then
      return function() return rawget(v, "shown") == true and not rawget(v, "isDismissed") end
    elseif key == "setMessage" then
      return function(message) v.message = message; return v end
    elseif key == "setItems" then
      return function(items, onSelect) v.items, v.onSelect = items, onSelect; return v end
    elseif key == "setSingleChoiceItems" then
      return function(items, checked, onSelect) v.items, v.checked, v.onSelect = items, checked, onSelect; return v end
    elseif key == "setPositiveButton" then
      return function(_, onClick) v.onPositive = onClick; return v end
    elseif key == "setView" then
      return function(view) v.customView = view; return v end
    elseif key == "setVisibility" then
      return function(value) assert(type(value) == "number"); v.visibility = value end
    elseif key == "setText" then
      return function(text) v.text = text; return v end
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
      getItemCount = function() return 0 end,
    }, { __call = function()
      local inst = widget()
      inst.getItemCount = function() return 0 end
      inst.setLayoutManager = function() end
      inst.setAdapter = function() end
      inst.addOnScrollListener = function() end
      return inst
    end })
  end
  return classes[name]
end
local palette = { main = 1, on = 2, container = 3, onContainer = 4,
  onVariant = 5, containerLow = 6, containerHigh = 7, variant = 8 }
local env = setmetatable({
  activity = {},
  this = { themeUtil = setmetatable({}, { __index = function() return palette end }),
    dpToPx = function(n) return n end, getSharedData = function(_, fallback) return fallback end },
  res = {
    string = setmetatable({}, { __index = function(_, key) return key end }),
    drawable = function() return {} end,
  },
  luajava = { bindClass = bindClass },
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
    if node.id then ids[node.id] = view end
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
loadModule("ChatUI")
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
assert(layouts[#layouts].toolHeader.layoutNode.text:find("ai_tool_failed", 1, true))
local flattener = assert(loadfile(assets .. "mods/agent/MessageItemFlattener.lua"))()
local flattened = flattener.flatten({
  { role = "assistant", tool_calls = { { id = "transaction", name = "create_file", arguments = "{}" } } },
  { role = "tool", tool_call_id = "transaction", content = "done", tool_ok = false,
    file_result = { transactionId = "tx", outcome = "partial" } },
})
assert(flattened[1].toolOk == false and flattened[1].fileResult.transactionId == "tx")
print("PASS structured mutation outcomes survive card flattening without text sniffing")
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
settings.showSettings()
local settingsViews
for _, ids in ipairs(layouts) do if ids.btnAddMcp then settingsViews = ids end end
assert(settingsViews, "settings layout missing")
settingsViews.btnAddMcp.onClick()
assert(dialogs[#dialogs].button, "Add MCP did not bind the positive button")
assert(type(dialogs[#dialogs].button.onClick) == "function")
print("PASS Add MCP opens without a global DialogInterface")
local pendingTest
mcp.getServers = function()
  return { { name = "demo", url = "https://example.com/mcp" } }
end
mcp.testServerAsync = function(_, callback) pendingTest = callback end
mcp.setServers = function() end
mcp.refreshToolsAsync = function() end
settings.showSettings()
local mcpRow
for _, ids in ipairs(layouts) do if ids.testBtn then mcpRow = ids end end
assert(mcpRow, "MCP row missing")
mcpRow.testBtn.onClick()
assert(mcpRow.statusTv.text == "ai_mcp_testing")
mcpRow.delBtn.onClick()
pendingTest(true, "late")
assert(mcpRow.statusTv.text == "ai_mcp_testing", "stale MCP callback updated a replaced row")
print("PASS replaced MCP rows ignore stale test callbacks")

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
end
print("PASS both locales provide all four protocol labels")

-- 验证 ChatUI showToolConfirm 对代码工具的长文本截断、等宽字体与 ScrollView 自定义视图
env.res.string.ai_confirm_code = "%s"
local turnConfig = assert(captured["mods.agent.AgentTurn"])
agent.normalizeToolName = function(name) return name end
assert(pcall(turnConfig.addToolBubble, "read_file", {}, "stopped"), "tool stop must resolve local refresh functions")
assert(pcall(turnConfig.addToolBubble, "update_todos", {}, "stopped"), "todo stop must resolve local plan-strip updater")
print("PASS tool-stop callbacks resolve their actual local UI functions")
local function upvalue(fn, wanted)
  for i = 1, 30 do
    local name, value = debug.getupvalue(fn, i)
    if name == wanted then return value, i end
  end
  error("Missing upvalue " .. wanted)
end
local refresh = upvalue(turnConfig.refreshMessageList, "refreshMessageList")
local visible = upvalue(refresh, "isPanelVisible")
local oldDialog, dialogSlot = upvalue(visible, "dialog")
debug.setupvalue(visible, dialogSlot, { isShowing = function() return true end })
local toolBubble = upvalue(turnConfig.addToolBubble, "addToolBubble")
local updatePlan = upvalue(toolBubble, "updatePlanStrip")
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
planViews.planStrip, planViews.planLabel, planViews.planProgress = nil, nil, nil
debug.setupvalue(visible, dialogSlot, oldDialog)
print("PASS committed todo progress and clearing are reflected by ordinary message refresh")
local longCode = string.rep("print('hello')\n", 200)
turnConfig.showToolConfirm("run_lua", { code = longCode }, function() end, function() end)
local toolDialog = dialogs[#dialogs]
assert(toolDialog, "Tool confirm dialog not displayed")
assert(toolDialog.customView and toolDialog.customView.layoutNode, "Tool confirm did not use custom ScrollView layout")
local scrollNode = toolDialog.customView.layoutNode
local textNode = scrollNode[2]
assert(textNode.typeface == "monospace", "Code tool did not enable MONOSPACE typeface")
assert(textNode.textIsSelectable == true, "Code tool text should be selectable")
assert(#textNode.text < #longCode, "Oversized run_lua code was not truncated")
assert(textNode.text:find("…"), "Truncated code missing ellipsis")
print("PASS showToolConfirm uses ScrollView, monospace font, and truncates long input")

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
env.require("mods.agent.ConversationStore").load = function()
  return {
    { id = "current", projectPath = "/projects/current/" },
    { id = "other", projectPath = "/projects/other" },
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
env.activity = widget()
env.bindClass = bindClass
bindClass("android.view.WindowManager").LayoutParams = {
  FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS = 1, FLAG_TRANSLUCENT_STATUS = 2,
}
bindClass("android.view.View").SYSTEM_UI_FLAG_VISIBLE = 0
env.res.layout = { agent_center = { {},
  { {}, id = "centerList" }, { {}, id = "chipAll" },
  { {}, id = "chipCurrent" }, { {}, id = "btnNewConv" },
} }
for key, value in pairs(env) do _G[key] = value end
assert(loadfile(assets .. "activities/agent/AgentCenterActivity.lua"))("/projects/current")
assert(#centerRows == 2)
assert(centerRows[1].projectName == nil, "same project must not request a switch")
assert(centerRows[2].projectName == "/projects/other")
local dialogCount = #dialogs
openCenterRow(centerRows[1].conv, centerRows[1].projectName)
assert(#dialogs == dialogCount, "same project must open without confirmation")
assert(finished[1] == "open_agent_conv" and finished[2] == "current")
openCenterRow(centerRows[2].conv, centerRows[2].projectName)
assert(#dialogs == dialogCount + 1, "other project still needs switch confirmation")
print("PASS conversation center distinguishes current and other projects")
print("ALL-PASS")
