--- 供应商 / 模型 / AI 设置的对话框集合。
--- 本模块不引用 ChatUI；
--- 模型标签刷新经 configure 注入回调。宿主装配处：
---   local SettingsUi = require("mods.agent.SettingsUi")
---   SettingsUi.configure({ updateModelLabel = ... })
local _M = {}

local AgentChat = require("mods.agent.AgentChat")
local MCPClient = require("mods.agent.MCPClient")
local Contracts = require("mods.agent.Contracts")
local ModelRegistry = require("mods.agent.ModelRegistry")
local ProjectContext = require("mods.project.ProjectContext")

local URI = luajava.bindClass("java.net.URI")
local ColorStateList = luajava.bindClass("android.content.res.ColorStateList")
local MaterialAlertDialogBuilder = luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")
local MaterialButton = luajava.bindClass("com.google.android.material.button.MaterialButton")
local MaterialCheckBox = luajava.bindClass("com.google.android.material.checkbox.MaterialCheckBox")
local MaterialCardView = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local MaterialTextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local ScrollView = luajava.bindClass("android.widget.ScrollView")
local EditText = luajava.bindClass("android.widget.EditText")
local Switch = luajava.bindClass("com.google.android.material.materialswitch.MaterialSwitch")

local ColorUtil = this.themeUtil
local ColorPrimary = ColorUtil.primary.main
local ColorOnPrimary = ColorUtil.primary.on
local ColorSecondaryContainer = ColorUtil.secondary.container
local ColorOnSecondaryContainer = ColorUtil.secondary.onContainer
local ColorOnSurface = ColorUtil.surface.on
local ColorText = ColorUtil.surface.onVariant
local ColorSurface = ColorUtil.surface.container
local ColorSurfaceContainerHigh = ColorUtil.surface.containerHigh
local ColorError = ColorUtil.error.main
local ColorErrorContainer = ColorUtil.error.container
local ColorOnErrorContainer = ColorUtil.error.onContainer

local res = res
local S = res.string
local VISIBLE, GONE = 0, 8
local MODEL_PROTOCOLS = { "chat", "responses", "anthropic", "gemini" }

local updateModelLabel = function() end

function _M.configure(options)
  local checked = Contracts.callbacks("SettingsUi", options, { "updateModelLabel" })
  updateModelLabel = checked.updateModelLabel
end

local showProviderEditor, showModelEditor, showFetchedModels, showProviderManager
local showModelPicker, showModelManager, showSettings

local function fieldText(view)
  return (view and view.text or ""):gsub("^%s*(.-)%s*$", "%1")
end

local function protocolLabel(protocol)
  return S["ai_protocol_" .. protocol]
end

local function validatedProviderUrl(url)
  if url == "" then return nil, "need_url" end
  local ok, uri = pcall(function() return URI(url) end)
  if not ok then return nil, "invalid_url" end
  local scheme = tostring(uri.getScheme() or ""):lower()
  local port = uri.getPort()
  if (scheme ~= "http" and scheme ~= "https") or not uri.getHost() or uri.getRawFragment() or uri.getRawUserInfo()
      or port == 0 or port > 65535 then
    return nil, "invalid_url"
  end
  -- 保留输入的路径和查询参数；API 版本由模型协议处理。
  return (url:gsub("^[^:]+", scheme))
end

local function fetchError(kind, detail)
  if kind == "need_key" then return S.ai_need_api_key end
  if kind == "need_url" then return S.ai_need_url end
  if kind == "invalid_url" then return S.ai_invalid_api_url end
  if kind == "empty" then return S.ai_fetch_models_empty end
  if kind == "unsupported" then return S.ai_balance_unsupported end
  return tostring(detail or kind or "")
end

local function formatBalance(parsed)
  if type(parsed) ~= "table" then return nil end
  if parsed.kind == "deepseek" then
    local lines = {}
    for _, info in ipairs(parsed.infos or {}) do
      lines[#lines + 1] = S.ai_balance_deepseek:format(info.currency, info.total, info.topped_up, info.granted)
    end
    if parsed.available == false then lines[#lines + 1] = S.ai_balance_unavailable end
    return #lines > 0 and table.concat(lines, "\n") or nil
  end
  if parsed.kind == "siliconflow" then
    return S.ai_balance_siliconflow:format(parsed.total, parsed.charge, parsed.gift)
  end
  if parsed.kind == "moonshot" then
    return S.ai_balance_moonshot:format(parsed.available, parsed.cash, parsed.voucher)
  end
  if parsed.kind == "openrouter" then
    return S.ai_balance_openrouter:format(parsed.remaining, parsed.total, parsed.used)
  end
  if parsed.kind == "subscription" then
    return S.ai_balance_subscription:format(parsed.amount)
  end
end

local function isActivityAlive()
  if not activity then return false end
  local okFinishing, finishing = pcall(function() return activity.isFinishing() end)
  if okFinishing and finishing then return false end
  local okDestroyed, destroyed = pcall(function() return activity.isDestroyed() end)
  if okDestroyed and destroyed then return false end
  return true
end

local function queryBalance(url, key, onDone)
  AgentChat.fetchBalance(url, key, function(ok, payload, detail)
    if onDone then onDone() end
    if not isActivityAlive() then return end
    if not ok then
      print(fetchError(payload, detail))
      return
    end
    local text = formatBalance(payload)
    if not text then
      print(S.ai_balance_unsupported)
      return
    end
    MaterialAlertDialogBuilder(activity)
      .setTitle(S.ai_balance_title)
      .setMessage(text)
      .setPositiveButton(S.ai_ok, nil)
      .show()
  end)
end

local function fetchModels(url, key, onDone, onIds, protocol)
  local function complete(ok, payload, detail)
    if onDone then onDone() end
    if not isActivityAlive() then return end
    if not ok then
      print(fetchError(payload, detail))
      return
    end
    onIds(payload)
  end
  if ModelRegistry.trim(key) == "" then
    complete(false, "need_key")
    return
  end
  local apiUrl, urlError = validatedProviderUrl(ModelRegistry.trim(url))
  if not apiUrl then
    complete(false, urlError)
    return
  end
  AgentChat.fetchProviderModels(apiUrl, key, complete, protocol)
end

local function providerLabel(provider)
  if not provider then return S.ai_missing_provider end
  local name = provider.name ~= "" and provider.name or provider.url
  return name
end

showFetchedModels = function(ids, ensureProvider)
  local rows = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "8dp",
  }
  for index, modelId in ipairs(ids) do
    rows[#rows + 1] = {
      MaterialCheckBox,
      id = "pick" .. index,
      text = modelId,
      layout_width = "match",
      layout_height = "wrap",
    }
  end
  local dialogViews = {}
  local content = loadlayout({
    ScrollView,
    layout_width = "match",
    layout_height = "360dp",
    rows,
  }, dialogViews)
  MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_pick_models)
    .setView(content)
    .setPositiveButton(S.ai_add, function()
      local provider = ensureProvider and ensureProvider() or nil
      if not provider then return end
      local selected = {}
      for index, modelId in ipairs(ids) do
        local box = dialogViews["pick" .. index]
        if box and box.isChecked() and not AgentChat.findModel(provider.id, modelId) then
          selected[#selected + 1] = modelId
        end
      end
      if #selected == 0 then
        print(S.ai_select_one)
        return
      end
      local indexes = AgentChat.addModels(provider.id, selected)
      if #indexes == 0 then
        print(S.ai_fetch_models_empty)
        return
      end
      if AgentChat.getCurrentModelIndex() == 0 then
        AgentChat.setCurrentModel(indexes[1])
      end
      updateModelLabel()
      print(S.ai_fetch_models_ok:format(#indexes))
      showModelManager()
    end)
    .setNegativeButton(S.ai_cancel, nil)
    .show()
end

showProviderEditor = function(existing, onSaved)
  local providerId = existing and existing.id or nil
  local inputLayout = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "16dp",
    {
      MaterialTextView,
      text = S.ai_name,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
    },
    {
      EditText, id = "nameInput",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", singleLine = true, hint = "DeepSeek",
      layout_marginTop = "8dp",
    },
    {
      MaterialTextView,
      text = S.ai_api_key,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp",
    },
    {
      EditText, id = "keyInput",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", inputType = "textPassword", hint = "sk-...",
      layout_marginTop = "8dp",
    },
    {
      MaterialTextView,
      text = S.ai_api_url,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp",
    },
    {
      EditText, id = "urlInput",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", singleLine = true,
      hint = "https://api.deepseek.com/v1",
      layout_marginTop = "8dp",
    },
    {
      MaterialButton, id = "fetchButton",
      text = S.ai_fetch_models,
      textSize = "13sp",
      layout_width = "match", layout_marginTop = "12dp",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorPrimary),
      textColor = ColorOnPrimary,
    },
    {
      MaterialButton, id = "balanceButton",
      text = S.ai_fetch_balance,
      textSize = "13sp",
      layout_width = "match", layout_marginTop = "8dp",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorSecondaryContainer),
      textColor = ColorOnSecondaryContainer,
    },
  }
  local dialogViews = {}
  local content = loadlayout({
    ScrollView,
    layout_width = "match",
    layout_height = "wrap",
    fillViewport = true,
    inputLayout,
  }, dialogViews)
  local function ensureProvider()
    local name = fieldText(dialogViews.nameInput)
    local key = fieldText(dialogViews.keyInput)
    if key == "" then print(S.ai_need_api_key) return nil end
    local url, urlError = validatedProviderUrl(fieldText(dialogViews.urlInput))
    if not url then print(fetchError(urlError)) return nil end
    if providerId then AgentChat.updateProvider(providerId, name, url, key)
    else
      local provider = AgentChat.addProvider(name, url, key)
      providerId = provider.id
    end
    return AgentChat.findProvider(providerId)
  end
  local providerDialog = MaterialAlertDialogBuilder(activity)
    .setTitle(existing and S.ai_edit_provider or S.ai_add_provider)
    .setView(content)
    .setPositiveButton(S.ai_save, nil)
    .setNegativeButton(S.ai_cancel, nil)
    .create()

  providerDialog.setOnShowListener(function()
    local positive = providerDialog.getButton(-1) -- BUTTON_POSITIVE
    if not positive then return end
    positive.onClick = function()
      local provider = ensureProvider()
      if not provider then return end -- 校验失败不关闭弹窗，保留用户草稿
      providerDialog.dismiss()
      print(S.ai_saved)
      if onSaved then onSaved(provider) else showProviderManager() end
    end
  end)
  providerDialog.show()
  dialogViews.nameInput.setText(existing and existing.name or "")
  dialogViews.keyInput.setText(existing and existing.key or "")
  dialogViews.urlInput.setText(existing and existing.url or "")
  dialogViews.fetchButton.onClick = function()
    local url = fieldText(dialogViews.urlInput)
    local key = fieldText(dialogViews.keyInput)
    local button = dialogViews.fetchButton
    local previous = button.text
    button.setEnabled(false)
    button.setText(S.ai_fetching)
    fetchModels(url, key, function()
      pcall(function()
        button.setEnabled(true)
        button.setText(previous)
      end)
    end, function(ids)
      if not providerDialog.isShowing() or url ~= fieldText(dialogViews.urlInput)
          or key ~= fieldText(dialogViews.keyInput) then return end
      showFetchedModels(ids, ensureProvider)
    end)
  end
  dialogViews.balanceButton.onClick = function()
    local url = fieldText(dialogViews.urlInput)
    local key = fieldText(dialogViews.keyInput)
    local button = dialogViews.balanceButton
    local previous = button.text
    button.setEnabled(false)
    button.setText(S.ai_fetching)
    queryBalance(url, key, function()
      pcall(function()
        button.setEnabled(true)
        button.setText(previous)
      end)
    end)
  end
end

showProviderManager = function()
  local providers = AgentChat.loadProviders()
  if #providers == 0 then
    showProviderEditor()
    return
  end
  local labels = {}
  for index, provider in ipairs(providers) do
    labels[index] = providerLabel(provider) .. "  (" .. S.ai_model_count:format(AgentChat.countModels(provider.id)) .. ")"
  end
  MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_providers)
    .setItems(labels, function(_, which)
      local provider = providers[which + 1]
      local extra = AgentChat.countModels(provider.id) > 0
        and ("\n" .. S.ai_provider_models:format(AgentChat.countModels(provider.id)))
        or ""
      MaterialAlertDialogBuilder(activity)
        .setTitle(providerLabel(provider))
        .setMessage(S.ai_api_url .. ": " .. provider.url .. extra)
        .setPositiveButton(S.ai_edit, function()
          showProviderEditor(provider)
        end)
        .setNegativeButton(S.ai_delete, function()
          MaterialAlertDialogBuilder(activity)
            .setTitle(S.ai_delete)
            .setMessage(S.ai_confirm_delete_provider:format(providerLabel(provider))
              .. (AgentChat.countModels(provider.id) > 0
                and ("\n" .. S.ai_provider_models:format(AgentChat.countModels(provider.id)))
                or ""))
            .setPositiveButton(S.ai_delete, function()
              AgentChat.removeProvider(provider.id)
              print(S.ai_deleted_name:format(providerLabel(provider)))
              updateModelLabel()
              showProviderManager()
            end)
            .setNegativeButton(S.ai_cancel, nil)
            .show()
        end)
        .setNeutralButton(S.ai_fetch_balance, function()
          queryBalance(provider.url, provider.key)
        end)
        .show()
    end)
    .setPositiveButton(S.ai_add, function()
      showProviderEditor()
    end)
    .setNegativeButton(S.ai_close, nil)
    .show()
end

showModelEditor = function(existingIndex)
  local existing = existingIndex and AgentChat.loadModels()[existingIndex] or nil
  local providers = AgentChat.loadProviders()
  if #providers == 0 then
    showProviderEditor(nil, function() showModelEditor(existingIndex) end)
    return
  end
  local selectedId = existing and existing.providerId or providers[1].id
  if not AgentChat.findProvider(selectedId) then selectedId = providers[1].id end
  local selectedProtocol = ModelRegistry.protocolFor(existing)
  local inputLayout = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "16dp",
    {
      MaterialTextView,
      text = S.ai_name,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
    },
    {
      EditText, id = "nameInput",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", singleLine = true, hint = "DeepSeek V4 Flash",
      layout_marginTop = "8dp",
    },
    {
      MaterialTextView,
      text = S.ai_provider,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp",
    },
    {
      MaterialButton, id = "providerButton",
      textSize = "13sp",
      layout_width = "match", layout_marginTop = "8dp",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorSecondaryContainer),
      textColor = ColorOnSecondaryContainer,
    },
    {
      MaterialTextView,
      text = S.ai_model_protocol,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp",
    },
    {
      MaterialButton, id = "protocolButton",
      text = protocolLabel(selectedProtocol),
      textSize = "13sp", allCaps = false,
      layout_width = "match", minHeight = "48dp", layout_marginTop = "8dp",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorSecondaryContainer),
      textColor = ColorOnSecondaryContainer,
    },
    {
      MaterialTextView,
      text = S.ai_model_params,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp",
    },
    {
      EditText, id = "modelInput",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", singleLine = true, hint = "deepseek-v4-flash",
      layout_marginTop = "8dp",
    },
    {
      MaterialButton, id = "fetchButton",
      text = S.ai_fetch_models,
      textSize = "13sp",
      layout_width = "match", layout_marginTop = "8dp",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorPrimary),
      textColor = ColorOnPrimary,
    },
    {
      MaterialTextView,
      text = S.ai_context_len,
      textSize = "13sp", textColor = ColorText,
      layout_marginTop = "12dp",
    },
    {
      EditText, id = "contextInput",
      layout_width = "match", layout_height = "wrap", minHeight = "44dp",
      textSize = "14sp", singleLine = true, inputType = 0x0002,
      hint = S.ai_ctx_hint,
    },
    {
      MaterialTextView,
      text = S.ai_max_tokens,
      textSize = "13sp", textColor = ColorText,
      layout_marginTop = "8dp",
    },
    {
      EditText, id = "maxTokensInput",
      layout_width = "match", layout_height = "wrap", minHeight = "44dp",
      textSize = "14sp", singleLine = true, inputType = 0x0002,
    },
  }

  local dialogViews = {}
  local content = loadlayout({
    ScrollView,
    layout_width = "match",
    layout_height = "wrap",
    fillViewport = true,
    inputLayout,
  }, dialogViews)

  local modelDialog = MaterialAlertDialogBuilder(activity)
    .setTitle(existingIndex and S.ai_edit_model or S.ai_add_model)
    .setView(content)
    .setPositiveButton(S.ai_save, nil)
    .setNegativeButton(S.ai_cancel, nil)
    .create()

  modelDialog.setOnShowListener(function()
    local positive = modelDialog.getButton(-1) -- BUTTON_POSITIVE
    if not positive then return end
    positive.onClick = function()
      local name = fieldText(dialogViews.nameInput)
      local model = fieldText(dialogViews.modelInput)
      local contextLength = fieldText(dialogViews.contextInput)
      local maxTokens = fieldText(dialogViews.maxTokensInput)
      if model == "" then
        print(S.ai_need_model)
        return -- 校验失败不关闭弹窗，保留草稿
      end
      if not AgentChat.findProvider(selectedId) then
        print(S.ai_need_provider)
        return
      end
      if name == "" then name = model end
      if existingIndex then
        AgentChat.updateModel(existingIndex, name, selectedId, model, selectedProtocol, contextLength, maxTokens)
      else
        local hadModel = #AgentChat.loadModels() > 0
        local newIndex = AgentChat.addModel(name, selectedId, model, selectedProtocol, contextLength, maxTokens)
        if not hadModel then AgentChat.setCurrentModel(newIndex) end
      end
      updateModelLabel()
      print(S.ai_saved)
      modelDialog.dismiss()
      showModelManager()
    end
  end)
  modelDialog.show()

  local function refreshProviderButton()
    dialogViews.providerButton.setText(providerLabel(AgentChat.findProvider(selectedId)))
  end
  dialogViews.providerButton.onClick = function()
    local labels = {}
    for index, provider in ipairs(providers) do
      labels[index] = providerLabel(provider)
    end
    MaterialAlertDialogBuilder(activity)
      .setTitle(S.ai_provider)
      .setItems(labels, function(_, which)
        selectedId = providers[which + 1].id
        refreshProviderButton()
      end)
      .setNeutralButton(S.ai_providers, function()
        showProviderManager()
      end)
      .setNegativeButton(S.ai_cancel, nil)
      .show()
  end
  dialogViews.protocolButton.onClick = function()
    local labels, checked = {}, 0
    for index, protocol in ipairs(MODEL_PROTOCOLS) do
      labels[index] = protocolLabel(protocol)
      if protocol == selectedProtocol then checked = index - 1 end
    end
    MaterialAlertDialogBuilder(activity)
      .setTitle(S.ai_model_protocol)
      .setSingleChoiceItems(labels, checked, function(dialog, which)
        selectedProtocol = MODEL_PROTOCOLS[which + 1]
        dialogViews.protocolButton.setText(protocolLabel(selectedProtocol))
        dialog.dismiss()
      end)
      .setNegativeButton(S.ai_cancel, nil)
      .show()
  end
  dialogViews.fetchButton.onClick = function()
    local providerId, protocol = selectedId, selectedProtocol
    local provider = AgentChat.findProvider(providerId)
    if not provider then
      print(S.ai_need_provider)
      return
    end
    local url, key = provider.url, provider.key
    local button = dialogViews.fetchButton
    local previous = button.text
    button.setEnabled(false)
    button.setText(S.ai_fetching)
    fetchModels(url, key, function()
      pcall(function()
        button.setEnabled(true)
        button.setText(previous)
      end)
    end, function(ids)
      if not modelDialog.isShowing() or providerId ~= selectedId or protocol ~= selectedProtocol then return end
      local currentProvider = AgentChat.findProvider(providerId)
      if not currentProvider or currentProvider.url ~= url or currentProvider.key ~= key then return end
      MaterialAlertDialogBuilder(activity)
        .setTitle(S.ai_pick_model)
        .setItems(ids, function(_, which)
          dialogViews.modelInput.setText(ids[which + 1])
          if fieldText(dialogViews.nameInput) == "" then
            dialogViews.nameInput.setText(ids[which + 1])
          end
        end)
        .setNegativeButton(S.ai_cancel, nil)
        .show()
    end, protocol)
  end
  dialogViews.nameInput.setText(existing and existing.name or "")
  dialogViews.modelInput.setText(existing and existing.model or "")
  dialogViews.contextInput.setText(tostring(existing and existing.contextLength or 1024576))
  dialogViews.maxTokensInput.setText(tostring(existing and existing.maxTokens or 65536))
  refreshProviderButton()
end

showModelManager = function()
  local models = AgentChat.loadModels()
  if #models == 0 then
    showModelEditor()
    return
  end

  local labels = {}
  for i, m in ipairs(models) do
    labels[i] = m.name .. "  (" .. m.model .. ") · " .. providerLabel(AgentChat.findProvider(m.providerId))
  end

  MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_manage_model)
    .setItems(labels, function(_, which)
      local m = models[which + 1]
      local provider = AgentChat.findProvider(m.providerId)
      MaterialAlertDialogBuilder(activity)
        .setTitle(m.name)
        .setMessage(S.ai_provider .. ": " .. providerLabel(provider) .. "\n"
          .. S.ai_model .. ": " .. m.model .. "\n"
          .. S.ai_model_protocol .. ": " .. protocolLabel(ModelRegistry.protocolFor(m)) .. "\n"
          .. S.ai_context_len .. ": " .. tostring(m.contextLength or 1024576) .. "\n"
          .. S.ai_max_tokens .. ": " .. tostring(m.maxTokens or 65536))
        .setPositiveButton(S.ai_edit, function()
          showModelEditor(which + 1)
        end)
        .setNegativeButton(S.ai_delete, function()
          AgentChat.removeModel(which + 1)
          print(S.ai_deleted_name:format(m.name))
          updateModelLabel()
          showModelManager()
        end)
        .setNeutralButton(provider and S.ai_fetch_balance or S.ai_cancel, function()
          if provider then queryBalance(provider.url, provider.key) end
        end)
        .show()
    end)
    .setPositiveButton(S.ai_add, function()
      showModelEditor()
    end)
    .setNeutralButton(S.ai_providers, function()
      showProviderManager()
    end)
    .setNegativeButton(S.ai_close, nil)
    .show()
end

showModelPicker = function()
  local models = AgentChat.loadModels()
  local current = AgentChat.getCurrentModelIndex()

  if #models == 0 then
    MaterialAlertDialogBuilder(activity)
      .setTitle(S.ai_switch_model)
      .setMessage(S.ai_need_config)
      .setPositiveButton(S.ai_manage_model, showModelManager)
      .setNegativeButton(S.ai_close, nil)
      .show()
    return
  end

  local labels = {}
  for i, m in ipairs(models) do
    labels[i] = m.name .. "  (" .. m.model .. ") · " .. providerLabel(AgentChat.findProvider(m.providerId))
  end

  MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_switch_model)
    .setSingleChoiceItems(labels, current - 1, function(dialog, which)
      AgentChat.setCurrentModel(which + 1)
      updateModelLabel()
      dialog.dismiss()
    end)
    .setNegativeButton(S.ai_close, nil)
    .show()
end

local MCP_STATE_LABELS = {
  idle = "ai_mcp_unchecked",
  refreshing = "ai_mcp_refreshing",
  ready = "ai_mcp_connected",
  stale = "ai_mcp_stale",
  error = "ai_mcp_failed",
  unauthorized = "ai_mcp_unauthorized",
  disabled = "ai_mcp_disabled",
}
local MCP_TRANSPORT_LABELS = {
  streamable_http = "ai_mcp_transport_streamable_http",
  legacy_sse = "ai_mcp_transport_legacy_sse",
}
local MCP_PHASE_LABELS = {
  validate = "ai_mcp_phase_validate",
  initialize = "ai_mcp_phase_initialize",
  tools_list = "ai_mcp_phase_tools_list",
  tools_call = "ai_mcp_phase_tools_call",
}
local MCP_ERROR_CODES = {
  MCP_BAD_RESPONSE = true,
  MCP_CATALOG_CHANGED = true,
  MCP_CANCELLED = true,
  MCP_CONFIG_CHANGED = true,
  MCP_EXECUTION_UNKNOWN = true,
  MCP_FORBIDDEN = true,
  MCP_HEADER_MISMATCH = true,
  MCP_HTTP_ERROR = true,
  MCP_INTERNAL_ERROR = true,
  MCP_INVALID_ARGUMENTS = true,
  MCP_INVALID_CURSOR = true,
  MCP_INVALID_PARAMS = true,
  MCP_INVALID_SERVER = true,
  MCP_NETWORK_ERROR = true,
  MCP_PAGE_LIMIT = true,
  MCP_PROTOCOL_ERROR = true,
  MCP_RPC_ERROR = true,
  MCP_SESSION_EXPIRED = true,
  MCP_SSE_DISCONNECTED = true,
  MCP_TIMEOUT = true,
  MCP_TOOL_ERROR = true,
  MCP_TOOL_NOT_ALLOWED = true,
  MCP_UNAUTHORIZED = true,
  MCP_UNSUPPORTED_PROTOCOL = true,
}

local function mcpServerName(server)
  local name = tostring(server.name or "")
  return name ~= "" and name or S.ai_unnamed
end

local function mcpServerIndex(servers, id)
  for index, server in ipairs(servers) do
    if server.id == id then return index end
  end
end

local function mcpOrigin(url)
  local ok, uri = pcall(function() return URI(tostring(url or "")) end)
  if not ok then return nil end
  local scheme = tostring(uri.getScheme() or ""):lower()
  local host = uri.getHost()
  if not host or (scheme ~= "https" and scheme ~= "http") then return nil end
  local port = uri.getPort()
  local defaultPort = scheme == "https" and 443 or 80
  local suffix = port >= 0 and port ~= defaultPort and (":" .. port) or ""
  -- 仅由 scheme、host、port 构建摘要，原始地址可能含凭据。
  return scheme .. "://" .. tostring(host):lower() .. suffix
end

local function mcpCatalogAge(seconds)
  if type(seconds) ~= "number" or not (seconds >= 0 and seconds < math.huge) then return S.ai_mcp_unknown_value end
  if seconds < 60 then return S.ai_mcp_age_seconds:format(math.floor(seconds)) end
  if seconds < 3600 then return S.ai_mcp_age_minutes:format(math.floor(seconds / 60)) end
  if seconds < 86400 then return S.ai_mcp_age_hours:format(math.floor(seconds / 3600)) end
  return S.ai_mcp_age_days:format(math.floor(seconds / 86400))
end

local function mcpAction(id, text, background, foreground)
  return {
    MaterialButton, id = id, text = text,
    textSize = "12sp", allCaps = false,
    styleAttr = "?attr/materialButtonTonalStyle",
    minWidth = "48dp", minHeight = "48dp",
    paddingLeft = "8dp", paddingRight = "8dp", includeFontPadding = false,
    layout_width = "match", layout_height = "wrap",
    BackgroundTintList = background and ColorStateList.valueOf(background),
    textColor = foreground,
  }
end

local function mcpActionPair(first, second)
  first.layout_width, first.layout_weight, first.layout_marginEnd = "0dp", 1, "8dp"
  second.layout_width, second.layout_weight = "0dp", 1
  return {
    LinearLayout, orientation = "horizontal", layout_width = "match", layout_height = "wrap",
    first, second,
  }
end

local function showMcpProjectAccess(projectPath, server, isCurrent, onSaved, freshlyListed)
  local visibility = MCPClient.getProjectVisibility(projectPath, server)
  local tools = visibility.tools
  if #tools == 0 and visibility.enabled and freshlyListed
      and MCPClient.getServerStatus(server, projectPath).state ~= "unauthorized" then
    tools = freshlyListed
  end
  local rows = {
    LinearLayout, orientation = "vertical", padding = "16dp",
    layout_width = "match", layout_height = "wrap",
    {
      Switch, id = "serverEnabled", text = S.ai_mcp_project_enable_server,
      checked = visibility.enabled, minHeight = "48dp",
      layout_width = "match", layout_height = "wrap",
    },
    {
      MaterialTextView, text = S.ai_mcp_project_tools,
      textSize = "14sp", textStyle = "bold", textColor = ColorOnSurface,
      layout_marginTop = "12dp", layout_marginBottom = "4dp",
    },
  }
  if #tools == 0 then
    rows[#rows + 1] = {
      MaterialTextView, text = S.ai_mcp_project_tools_empty,
      textSize = "13sp", textColor = ColorText,
    }
  end
  for index, tool in ipairs(tools) do
    rows[#rows + 1] = {
      MaterialCheckBox, id = "mcpTool" .. index, text = tool,
      checked = not visibility.disabledTools[tool], minHeight = "48dp",
      layout_width = "match", layout_height = "wrap",
    }
  end

  local views = {}
  local content = loadlayout({ ScrollView, layout_width = "match", layout_height = "wrap", rows }, views)
  local function setToolsEnabled(enabled)
    for index in ipairs(tools) do views["mcpTool" .. index].setEnabled(enabled) end
  end
  setToolsEnabled(visibility.enabled)
  views.serverEnabled.setOnCheckedChangeListener(function(_, enabled) setToolsEnabled(enabled) end)

  local dialog = MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_mcp_project_access_title:format(mcpServerName(server)))
    .setView(content)
    .setPositiveButton(S.ai_save, nil)
    .setNegativeButton(S.ai_cancel, nil)
    .create()
  dialog.setOnShowListener(function()
    local positive = dialog.getButton(-1)
    if not positive then return end
    positive.setOnClickListener(function()
      if not isCurrent() then
        dialog.dismiss()
        print(S.ai_mcp_project_changed)
        return
      end
      -- 目录可能暂时缺少工具，保留不可见的禁用项，不修改核心返回的快照。
      local latest = MCPClient.getProjectVisibility(projectPath, server)
      local disabledTools = {}
      for tool, disabled in pairs(latest.disabledTools) do disabledTools[tool] = disabled end
      for index, tool in ipairs(tools) do
        local disabled = not views["mcpTool" .. index].isChecked()
        if disabled ~= (visibility.disabledTools[tool] == true) then
          disabledTools[tool] = disabled and true or nil
        end
      end
      local enabled = views.serverEnabled.isChecked()
      if enabled == visibility.enabled then enabled = latest.enabled end
      if not MCPClient.setProjectVisibility(projectPath, server, enabled, disabledTools) then
        print(S.ai_mcp_access_save_failed)
        return
      end
      dialog.dismiss()
      onSaved()
    end)
  end)
  dialog.show()
end

showSettings = function()
  local autoApprove = this.getSharedData("ai_auto_approve", "0") == "1"

  local autoApproveNetwork = this.getSharedData("ai_auto_approve_network", "1") == "1"

  local policyScope = ProjectContext.snapshot()
  local projectPolicy = AgentChat.getProjectPolicy and AgentChat.getProjectPolicy() or nil
  local policyRestricted = type(projectPolicy) == "table" and projectPolicy.autoApprove == false
  local policyHosts = ""
  if type(projectPolicy) == "table" and type(projectPolicy.networkHosts) == "table" then
    policyHosts = table.concat(projectPolicy.networkHosts, " ")
  end
  local autoRunSandbox = this.getSharedData("ai_auto_run_sandbox", "1") == "1"
  local allowSelfSigned = this.getSharedData("ai_allow_selfsigned", "0") == "1"
  local temp = this.getSharedData("ai_temperature", "0.7")
  local retryCount = this.getSharedData("ai_retry_count", "2")
  local maxRounds = this.getSharedData("ai_max_rounds", "0")
  local systemPrompt = this.getSharedData("ai_system_prompt", "")
  local dlgViews = {}
  local settingsDialog
  local mcpRenderGeneration = 0

  local function sectionTitle(text)
    return {
      MaterialTextView,
      text = text,
      textSize = "13sp", textStyle = "bold", textColor = ColorPrimary,
      layout_marginBottom = "8dp",
    }
  end

  local body = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "16dp",
    -- 生成参数
    {
      MaterialCardView,
      layout_width = "match",
      layout_height = "wrap",
      layout_marginBottom = "12dp",
      CardBackgroundColor = ColorSurface,
      CardElevation = 0,
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        padding = "16dp",
        sectionTitle(S.ai_gen_params),
        {
          MaterialTextView,
          text = S.ai_temperature,
          textSize = "13sp", textColor = ColorText,
        },
        {
          EditText,
          id = "tempInput",
          text = tostring(temp),
          layout_width = "match", layout_height = "wrap", minHeight = "40dp",
          textSize = "14sp", singleLine = true,
          inputType = 0x2002,
          layout_marginBottom = "8dp",
        },
        {
          MaterialTextView,
          text = S.ai_retry_count_label,
          textSize = "13sp", textColor = ColorText,
        },
        {
          EditText,
          id = "retryInput",
          text = tostring(retryCount),
          layout_width = "match", layout_height = "wrap", minHeight = "40dp",
          textSize = "14sp", singleLine = true,
          inputType = 0x0002,
          hint = S.ai_retry_hint,
        },
        {
          MaterialTextView,
          text = S.ai_rounds_limit_label,
          textSize = "13sp", textColor = ColorText,
        },
        {
          EditText,
          id = "maxRoundsInput",
          text = tostring(maxRounds),
          layout_width = "match", layout_height = "wrap", minHeight = "40dp",
          textSize = "14sp", singleLine = true,
          inputType = 0x0002,
          hint = S.ai_rounds_limit_hint,
        },
        {
          MaterialTextView,
          text = S.ai_aux_model,
          textSize = "13sp", textColor = ColorText,
          layout_marginTop = "12dp",
        },
        {
          MaterialTextView,
          text = S.ai_aux_model_desc,
          textSize = "11sp", textColor = ColorText,
        },
        {
          MaterialTextView,
          id = "auxModelValue",
          textSize = "14sp", textColor = ColorPrimary,
          padding = "8dp",
        },
      },
    },
    -- 行为
    {
      MaterialCardView,
      layout_width = "match",
      layout_height = "wrap",
      layout_marginBottom = "12dp",
      CardBackgroundColor = ColorSurface,
      CardElevation = 0,
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        padding = "16dp",
        sectionTitle(S.ai_security),
        {
          MaterialTextView,
          text = S.ai_security_desc,
          textSize = "12sp", textColor = ColorText,
          layout_marginBottom = "10dp",
        },
        {
          LinearLayout,
          orientation = "horizontal",
          gravity = "center_vertical",
          layout_width = "match",
          layout_height = "wrap",
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
              MaterialTextView,
              text = S.ai_auto_run_sandbox,
              textSize = "14sp", textColor = ColorOnSurface,
            },
            {
              MaterialTextView,
              text = S.ai_auto_run_sandbox_desc,
              textSize = "12sp", textColor = ColorText,
              layout_marginTop = "2dp",
            },
          },
          {
            Switch,
            id = "autoRunSandboxSwitch",
            checked = autoRunSandbox,
            layout_marginLeft = "12dp",
          },
        },
        {
          LinearLayout,
          orientation = "horizontal",
          gravity = "center_vertical",
          layout_width = "match",
          layout_height = "wrap",
          layout_marginTop = "12dp",
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
              MaterialTextView,
              text = S.ai_auto_approve_network,
              textSize = "14sp", textColor = ColorOnSurface,
            },
            {
              MaterialTextView,
              text = S.ai_auto_approve_network_desc,
              textSize = "12sp", textColor = ColorText,
              layout_marginTop = "2dp",
            },
          },
          {
            Switch,
            id = "autoApproveNetworkSwitch",
            checked = autoApproveNetwork,
            layout_marginLeft = "12dp",
          },
        },
        {
          LinearLayout,
          orientation = "horizontal",
          gravity = "center_vertical",
          layout_width = "match",
          layout_height = "wrap",
          layout_marginTop = "12dp",
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
              MaterialTextView,
              text = S.ai_auto_approve,
              textSize = "14sp", textColor = ColorOnSurface,
            },
            {
              MaterialTextView,
              text = S.ai_auto_approve_desc,
              textSize = "12sp", textColor = ColorText,
              layout_marginTop = "2dp",
            },
          },
          {
            Switch,
            id = "autoApproveSwitch",
            checked = autoApprove,
            layout_marginLeft = "12dp",
          },
        },
        {
          LinearLayout,
          orientation = "horizontal",
          gravity = "center_vertical",
          layout_width = "match",
          layout_height = "wrap",
          layout_marginTop = "12dp",
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
              MaterialTextView,
              text = S.ai_self_signed,
              textSize = "14sp", textColor = ColorOnSurface,
            },
            {
              MaterialTextView,
              text = S.ai_self_signed_desc,
              textSize = "12sp", textColor = ColorText,
              layout_marginTop = "2dp",
            },
          },
          {
            Switch,
            id = "selfSignedSwitch",
            checked = allowSelfSigned,
            layout_marginLeft = "12dp",
          },
        },
      },
    },
    -- 当前工程策略（只能收紧全局授权）
    {
      MaterialCardView,
      layout_width = "match",
      layout_height = "wrap",
      layout_marginBottom = "12dp",
      CardBackgroundColor = ColorSurface,
      CardElevation = 0,
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        padding = "16dp",
        sectionTitle(S.ai_policy_project),
        {
          MaterialTextView,
          text = policyScope.scopePath,
          textSize = "12sp", textColor = ColorText,
          layout_marginBottom = "8dp",
        },
        {
          LinearLayout,
          orientation = "horizontal",
          gravity = "center_vertical",
          layout_width = "match",
          layout_height = "wrap",
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
              MaterialTextView,
              text = S.ai_policy_restrict,
              textSize = "14sp", textColor = ColorOnSurface,
            },
            {
              MaterialTextView,
              text = S.ai_policy_restrict_desc,
              textSize = "12sp", textColor = ColorText,
              layout_marginTop = "2dp",
            },
          },
          {
            Switch,
            id = "policyRestrictSwitch",
            checked = policyRestricted,
            layout_marginLeft = "12dp",
          },
        },
        {
          MaterialTextView,
          text = S.ai_policy_hosts,
          textSize = "14sp", textColor = ColorOnSurface,
          layout_marginTop = "12dp",
          layout_marginBottom = "2dp",
        },
        {
          MaterialTextView,
          text = S.ai_policy_hosts_desc,
          textSize = "12sp", textColor = ColorText,
          layout_marginBottom = "4dp",
        },
        {
          EditText,
          id = "policyHostsInput",
          text = policyHosts,
          layout_width = "match", layout_height = "wrap",
          textSize = "13sp", minLines = 1, maxLines = 4,
          hint = "api.example.com docs.example.org",
        },
      },
    },
    -- 系统提示词
    {
      MaterialCardView,
      layout_width = "match",
      layout_height = "wrap",
      layout_marginBottom = "12dp",
      CardBackgroundColor = ColorSurface,
      CardElevation = 0,
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        padding = "16dp",
        sectionTitle(S.ai_advanced),
        {
          MaterialTextView,
          text = S.ai_system_prompt,
          textSize = "14sp", textColor = ColorOnSurface,
          layout_marginBottom = "2dp",
        },
        {
          MaterialTextView,
          text = S.ai_sys_prompt_desc,
          textSize = "12sp", textColor = ColorText,
          layout_marginBottom = "4dp",
        },
        {
          EditText,
          id = "promptInput",
          text = systemPrompt,
          layout_width = "match", layout_height = "wrap",
          textSize = "13sp", minLines = 3, maxLines = 6,
          gravity = "top",
        },
      },
    },
    -- MCP 服务器
    {
      MaterialCardView,
      layout_width = "match",
      layout_height = "wrap",
      layout_marginBottom = "12dp",
      CardBackgroundColor = ColorSurface,
      CardElevation = 0,
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        padding = "16dp",
        sectionTitle(S.ai_mcp_servers),
        {
          MaterialTextView,
          text = S.ai_mcp_desc,
          textSize = "12sp", textColor = ColorText,
          layout_marginBottom = "6dp",
        },
        {
          LinearLayout,
          id = "mcpList",
          orientation = "vertical",
          layout_width = "match",
          layout_height = "wrap",
        },
        {
          MaterialButton,
          id = "btnAddMcp",
          text = S.ai_add_mcp,
          textSize = "13sp",
          layout_width = "match",
          layout_marginTop = "8dp",
          includeFontPadding = false,
          BackgroundTintList = ColorStateList.valueOf(ColorPrimary),
          textColor = ColorOnPrimary,
        },
        {
          LinearLayout,
          orientation = "horizontal",
          layout_width = "match",
          layout_height = "wrap",
          layout_marginTop = "8dp",
          {
            MaterialButton,
            id = "btnAddCtx7",
            text = S.ai_add_ctx7,
            textSize = "13sp",
            layout_width = "0dp", layout_weight = 1,
            layout_marginRight = "6dp",
            includeFontPadding = false,
            BackgroundTintList = ColorStateList.valueOf(ColorSecondaryContainer),
            textColor = ColorOnSecondaryContainer,
          },
          {
            MaterialButton,
            id = "btnAddDw",
            text = S.ai_add_dw,
            textSize = "13sp",
            layout_width = "0dp", layout_weight = 1,
            layout_marginLeft = "6dp",
            includeFontPadding = false,
            BackgroundTintList = ColorStateList.valueOf(ColorSecondaryContainer),
            textColor = ColorOnSecondaryContainer,
          },
        },
      },
    },
    {
      MaterialButton,
      id = "btnTestConn",
      text = S.ai_test_conn,
      textSize = "13sp",
      layout_width = "match",
      includeFontPadding = false,
      BackgroundTintList = ColorStateList.valueOf(ColorPrimary),
      textColor = ColorOnPrimary,
    },
  }

  local content = loadlayout({
    ScrollView,
    layout_width = "match",
    layout_height = "match",
    fillViewport = true,
    body,
  }, dlgViews)

  dlgViews.btnTestConn.onClick = function()
    AgentChat.testConnection(function(ok, msg)
      print(msg)
    end)
  end

  -- ─── MCP 服务器管理 ──

  local renderMcpList
  local function currentMcpProject()
    local path = AgentChat.getCurrentProjectPath()
    return path ~= "" and path or nil
  end

  local function settingsAreShowing()
    return isActivityAlive() and settingsDialog and settingsDialog.isShowing()
  end

  local function replaceMcpServers(servers)
    -- 保存设置可能同步取消请求；先作废旧行的回调。
    local generation = mcpRenderGeneration
    mcpRenderGeneration = generation + 1
    if not MCPClient.setServers(servers) then
      mcpRenderGeneration = generation
      print(S.ai_mcp_config_save_failed)
      return false
    end
    renderMcpList()
    return true
  end

  local function showMcpEditor(existing)
    local generation = mcpRenderGeneration
    local inViews = {}
    local form = { LinearLayout, orientation = "vertical", padding = "20dp",
      layout_width = "match", layout_height = "wrap" }
    if existing then
      form[#form + 1] = {
        MaterialTextView, text = mcpOrigin(existing.url) or S.ai_mcp_address_unavailable,
        textSize = "13sp", textColor = ColorText,
      }
    else
      form[#form + 1] = {
        EditText, id = "nameInput", hint = S.ai_name_hint,
        layout_width = "match", layout_height = "wrap", minHeight = "48dp",
        textSize = "14sp", singleLine = true,
      }
    end
    form[#form + 1] = {
      EditText, id = "urlInput", hint = existing and S.ai_mcp_edit_url_hint or S.ai_url_hint,
      layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "14sp", singleLine = true, inputType = 0x11,
      layout_marginTop = "8dp",
    }
    if existing then
      form[#form + 1] = {
        MaterialCheckBox, id = "replaceHeaders", text = S.ai_mcp_replace_headers,
        layout_width = "match", layout_height = "wrap", minHeight = "48dp",
        layout_marginTop = "8dp",
      }
    end
    form[#form + 1] = {
      EditText, id = "headerInput", hint = S.ai_headers_hint,
      layout_width = "match", layout_height = "wrap",
      textSize = "13sp", minLines = 2, maxLines = 4,
      gravity = "top", inputType = 0xA0001, -- 多行，不向输入法提供拼写建议。
      layout_marginTop = "8dp",
    }
    local formContent = loadlayout({
      ScrollView, layout_width = "match", layout_height = "wrap", fillViewport = true,
      form,
    }, inViews)
    if existing then
      inViews.headerInput.setEnabled(false)
      inViews.replaceHeaders.setOnCheckedChangeListener(function(_, checked)
        inViews.headerInput.setEnabled(checked)
      end)
    end
    local editor = MaterialAlertDialogBuilder(activity)
      .setTitle(existing and S.ai_mcp_edit_server:format(mcpServerName(existing)) or S.ai_add_mcp)
      .setView(formContent)
      .setPositiveButton(S.ai_save, nil)
      .setNegativeButton(S.ai_cancel, nil)
      .create()
    editor.setOnShowListener(function()
      local positive = editor.getButton(-1)
      if not positive then return end
      positive.setOnClickListener(function()
        if generation ~= mcpRenderGeneration or not settingsAreShowing() then editor.dismiss() return end
        local servers = MCPClient.getServers()
        local serverIndex = existing and mcpServerIndex(servers, existing.id)
        if existing and not serverIndex then
          editor.dismiss()
          renderMcpList()
          return
        end
        local previous = servers[serverIndex]
        local name = previous and previous.name or fieldText(inViews.nameInput)
        local url = fieldText(inViews.urlInput)
        if url == "" and previous then url = previous.url end
        if not previous and (name == "" or url == "") then
          print(S.ai_name_url_required)
          return
        end
        local headers = previous and previous.headers or {}
        local replace = not previous or inViews.replaceHeaders.isChecked()
        if previous and url == previous.url and not replace then editor.dismiss() return end
        if replace then
          headers = {}
          for line in fieldText(inViews.headerInput):gmatch("[^\r\n]+") do
            if line:find("%S") then
              local key, value = line:match("^%s*([^:%s]+)%s*:%s*(.-)%s*$")
              if not key or not key:match("^[!#$%%&'*+.^_`|~%w%-]+$") then
                inViews.headerInput.setError(S.ai_mcp_headers_invalid)
                return
              end
              headers[key] = value
            end
          end
        end
        if not MCPClient.validateServer({ url = url, headers = headers }) then
          inViews.urlInput.setError(S.ai_mcp_url_invalid)
          return
        end
        if previous and not replace and next(headers) and url ~= previous.url then
          local oldOrigin = mcpOrigin(previous.url)
          if not oldOrigin or oldOrigin ~= mcpOrigin(url) then
            inViews.urlInput.setError(S.ai_mcp_headers_origin)
            return
          end
        end
        local server = {}
        for key, value in pairs(previous or {}) do server[key] = value end
        if not previous then server.name = name end
        server.url, server.headers = url, headers
        servers[serverIndex or #servers + 1] = server
        if replaceMcpServers(servers) then editor.dismiss() end
      end)
    end)
    editor.show()
  end

  renderMcpList = function()
    mcpRenderGeneration = mcpRenderGeneration + 1
    local renderGeneration = mcpRenderGeneration
    local projectPath = currentMcpProject()
    local mcpList = dlgViews.mcpList
    mcpList.removeAllViews()
    local servers = MCPClient.getServers()
    if #servers == 0 then
      mcpList.addView(loadlayout({
        MaterialTextView, text = S.ai_mcp_empty,
        textSize = "13sp", textColor = ColorText,
        layout_width = "match", layout_height = "wrap",
      }, {}, LinearLayout.LayoutParams))
    end
    for _, server in ipairs(servers) do
      local serverItem = server
      local rowViews = {}
      -- 第三个参数用 LinearLayout.LayoutParams，根视图的 margin 才会留下。
      local row = loadlayout({
        MaterialCardView,
        layout_width = "match",
        layout_height = "wrap",
        layout_marginBottom = "8dp",
        radius = "12dp",
        CardElevation = 0,
        strokeWidth = "0dp",
        CardBackgroundColor = ColorSurfaceContainerHigh,
        {
          LinearLayout,
          orientation = "vertical",
          layout_width = "match",
          layout_height = "wrap",
          paddingLeft = "12dp",
          paddingTop = "10dp",
          paddingRight = "12dp",
          paddingBottom = "10dp",
          {
            MaterialTextView,
            text = mcpServerName(serverItem),
            textSize = "14sp",
            textStyle = "bold",
            textColor = ColorOnSurface,
          },
          {
            MaterialTextView,
            id = "addressTv",
            text = mcpOrigin(serverItem.url) or S.ai_mcp_address_unavailable,
            textSize = "12sp",
            textColor = ColorText,
          },
          {
            MaterialTextView,
            id = "statusTv",
            textSize = "13sp", textStyle = "bold", textColor = ColorOnSurface,
            layout_marginTop = "8dp",
          },
          {
            MaterialTextView,
            id = "catalogTv",
            textSize = "12sp",
            textColor = ColorText,
          },
          {
            MaterialTextView,
            id = "failureTv",
            textSize = "12sp", textColor = ColorError,
            visibility = "gone",
            layout_marginBottom = "4dp",
          },
          mcpActionPair(mcpAction("testBtn", S.ai_test), mcpAction("refreshBtn", S.ai_mcp_refresh_tools)),
          mcpAction("projectBtn", S.ai_mcp_project_access),
          mcpActionPair(mcpAction("editBtn", S.ai_edit),
            mcpAction("delBtn", S.ai_delete, ColorErrorContainer, ColorOnErrorContainer)),
        },
      }, rowViews, LinearLayout.LayoutParams)

      local pending, canRefresh, freshlyListed
      local function paintStatus(completed)
        local status = MCPClient.getServerStatus(serverItem, projectPath)
        local transient = (status.state == "idle" or status.state == "stale") and not status.errorCode
          and type(completed) == "table" and completed.state == "ready"
          and status.protocol == completed.protocol and status.transport == completed.transport
        local stateLabel = transient and S.ai_mcp_listed_not_cached
          or S[MCP_STATE_LABELS[status.state] or "ai_mcp_unchecked"]
        local disabled = status.state == "disabled"
        local failed = status.state == "error" or status.state == "unauthorized"
        local busy = pending and not disabled
        local showFailure = not busy and not disabled and status.state ~= "refreshing"
          and (failed or type(status.errorCode) == "string" and status.errorCode ~= "")
        rowViews.statusTv.setText(busy and pending.label or stateLabel)
        rowViews.statusTv.setTextColor(not busy and failed and ColorError or ColorOnSurface)
        local protocol = type(status.protocol) == "string" and status.protocol:match("^%d%d%d%d%-%d%d%-%d%d$")
          or S.ai_mcp_unknown_value
        local transport = S[MCP_TRANSPORT_LABELS[status.transport] or "ai_mcp_unknown_value"]
        local listing = transient and completed or status
        local count = listing.ageSeconds and listing.ageSeconds >= 0 and type(listing.toolCount) == "number"
          and listing.toolCount >= 0 and listing.toolCount < math.huge
          and tostring(math.floor(listing.toolCount)) or S.ai_mcp_unknown_value
        rowViews.catalogTv.setText(S.ai_mcp_connection_info:format(protocol, transport) .. "\n"
          .. S.ai_mcp_catalog_info:format(count, mcpCatalogAge(listing.ageSeconds)))
        if showFailure then
          local phase = S[MCP_PHASE_LABELS[status.phase] or "ai_mcp_phase_unknown"]
          local errorCode = MCP_ERROR_CODES[status.errorCode] and status.errorCode or "MCP_UNKNOWN_ERROR"
          rowViews.failureTv.setText(S.ai_mcp_error_info:format(phase, errorCode))
        end
        rowViews.failureTv.setVisibility(showFailure and VISIBLE or GONE)
        canRefresh = not pending and not disabled
        rowViews.testBtn.setEnabled(canRefresh)
        rowViews.refreshBtn.setEnabled(canRefresh)
      end
      local function isCurrentRow(rebind)
        if renderGeneration ~= mcpRenderGeneration or not settingsAreShowing() then return false end
        if projectPath ~= currentMcpProject() then
          if rebind then renderMcpList() end
          return false
        end
        return true
      end
      local function runOperation(operation, label)
        if not isCurrentRow(true) or not canRefresh then return end
        local request = { label = label }
        pending = request
        paintStatus()
        operation(serverItem, function(ok, _, completed, names)
          if pending ~= request or not isCurrentRow() then return end
          -- 只读核心构造的状态快照，忽略回调消息。
          pending = nil
          freshlyListed = ok == true and names or nil
          paintStatus(ok == true and completed or nil)
        end, projectPath)
      end
      rowViews.testBtn.setOnClickListener(function() runOperation(MCPClient.testServerAsync, S.ai_mcp_testing) end)
      rowViews.refreshBtn.setOnClickListener(function() runOperation(MCPClient.refreshServerAsync, S.ai_mcp_refreshing) end)
      rowViews.projectBtn.setOnClickListener(function()
        if not isCurrentRow(true) then return end
        if not projectPath then print(S.ai_mcp_project_required) return end
        local names = freshlyListed
        freshlyListed = nil
        showMcpProjectAccess(projectPath, serverItem, function() return isCurrentRow(true) end, paintStatus, names)
      end)
      rowViews.editBtn.setOnClickListener(function()
        if isCurrentRow(true) then showMcpEditor(serverItem) end
      end)
      rowViews.delBtn.setOnClickListener(function()
        if not isCurrentRow(true) then return end
        MaterialAlertDialogBuilder(activity)
          .setTitle(S.ai_delete)
          .setMessage(S.ai_mcp_confirm_delete:format(mcpServerName(serverItem)))
          .setPositiveButton(S.ai_delete, function()
            if not isCurrentRow(true) then return end
            local latest = MCPClient.getServers()
            local index = mcpServerIndex(latest, serverItem.id)
            if index then
              table.remove(latest, index)
              replaceMcpServers(latest)
            else
              renderMcpList()
            end
          end)
          .setNegativeButton(S.ai_cancel, nil)
          .show()
      end)
      paintStatus()
      mcpList.addView(row)
    end
  end

  dlgViews.btnAddMcp.setOnClickListener(function() showMcpEditor() end)

  local function addPresetServer(name, url)
    local servers = MCPClient.getServers()
    for _, s in ipairs(servers) do
      if tostring(s.name or "") == name then
        print(S.ai_exists:format(name))
        return
      end
    end
    servers[#servers + 1] = { name = name, url = url, headers = {} }
    replaceMcpServers(servers)
  end

  dlgViews.btnAddCtx7.setOnClickListener(function()
    addPresetServer("context7", "https://mcp.context7.com/mcp")
  end)
  dlgViews.btnAddDw.setOnClickListener(function()
    addPresetServer("deepwiki", "https://mcp.deepwiki.com/mcp")
  end)

  local function renderAuxModelValue()
    if not dlgViews.auxModelValue then return end
    local models = AgentChat.loadModels()
    local idx = AgentChat.getAuxModelIndex()
    if idx >= 1 and models[idx] then
      dlgViews.auxModelValue.setText(S.ai_aux_model_set:format(models[idx].name))
    else
      dlgViews.auxModelValue.setText(S.ai_aux_model_follow)
    end
  end
  renderAuxModelValue()

  dlgViews.auxModelValue.onClick = function()
    local models = AgentChat.loadModels()
    if #models == 0 then
      print(S.ai_need_config)
      return
    end
    local currentAux = AgentChat.getAuxModelIndex()
    local labels = {}
    for i, m in ipairs(models) do
      local marker = (i == currentAux) and " ✓ " or "    "
      labels[i] = marker .. m.name .. "  (" .. m.model .. ")"
    end
    labels[#labels + 1] = "    " .. S.ai_aux_model_clear
    MaterialAlertDialogBuilder(activity)
      .setTitle(S.ai_aux_model)
      .setItems(labels, function(_, which)
        if which == #models then
          AgentChat.setAuxModelIndex(0)
        else
          AgentChat.setAuxModelIndex(which + 1)
        end
        renderAuxModelValue()
      end)
      .setNegativeButton(S.ai_close, nil)
      .show()
  end

  renderMcpList()

  settingsDialog = MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_settings)
    .setView(content)
    .setPositiveButton(S.ai_save, nil)
    .setNegativeButton(S.ai_cancel, nil)
    .create()
  settingsDialog.setOnShowListener(function()
    local saveButton = settingsDialog.getButton(-1)
    saveButton.setOnClickListener(function()
      local hosts = {}
      for token in fieldText(dlgViews.policyHostsInput):gmatch("[^,;%s]+") do hosts[#hosts + 1] = token:lower() end
      local restricted = dlgViews.policyRestrictSwitch.isChecked()
      local normalizedHosts = table.concat(hosts, " ")
      if restricted ~= policyRestricted or normalizedHosts ~= policyHosts then
        local failure
        if not ProjectContext.isCurrent(policyScope) then
          failure = S.ai_policy_scope_changed
        else
          local called, saved = pcall(AgentChat.saveProjectPolicy,
            { autoApprove = not restricted, networkHosts = hosts }, policyScope)
          if not called or saved ~= true then failure = S.ai_policy_save_failed end
        end
        if failure then
          dlgViews.policyHostsInput.setError(failure)
          dlgViews.policyHostsInput.requestFocus()
          return
        end
        policyRestricted, policyHosts = restricted, normalizedHosts
      end
      dlgViews.policyHostsInput.setError(nil)
      local tempNum = tonumber(fieldText(dlgViews.tempInput))
      local retryNum = tonumber(fieldText(dlgViews.retryInput))
      local roundsNum = tonumber(fieldText(dlgViews.maxRoundsInput)) or 0
      local values = {
        ai_auto_approve = dlgViews.autoApproveSwitch.isChecked() and "1" or "0",
        ai_auto_approve_network = dlgViews.autoApproveNetworkSwitch.isChecked() and "1" or "0",
        ai_auto_run_sandbox = dlgViews.autoRunSandboxSwitch.isChecked() and "1" or "0",
        ai_allow_selfsigned = dlgViews.selfSignedSwitch.isChecked() and "1" or "0",
        ai_temperature = tempNum and string.format("%.2f", math.max(0.0, math.min(2.0, tempNum))),
        ai_retry_count = retryNum and tostring(math.max(0, math.min(10, math.floor(retryNum)))),
        ai_max_rounds = tostring(math.max(0, math.floor(roundsNum))),
        ai_system_prompt = dlgViews.promptInput.text,
      }
      for key, value in pairs(values) do
        local called, saved = pcall(function() return this.setSharedData(key, value) end)
        if not called or saved ~= true then
          print(S.ai_settings_save_failed)
          return
        end
      end
      settingsDialog.dismiss()
      print(S.ai_settings_saved)
    end)
  end)
  settingsDialog.setOnDismissListener(function()
    mcpRenderGeneration = mcpRenderGeneration + 1
  end)
  settingsDialog.show()
end

-- 公开入口：ChatUI 经 require + configure 装配后按需调用
_M.showProviderEditor = showProviderEditor
_M.showModelEditor = showModelEditor
_M.showProviderManager = showProviderManager
_M.showModelManager = showModelManager
_M.showModelPicker = showModelPicker
_M.showSettings = showSettings

return _M
