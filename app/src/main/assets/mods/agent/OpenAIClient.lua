--- Model request lifecycle: streaming, retries and request-scoped cancellation.
local _M = {}
local Protocol = require("mods.agent.OpenAIProtocol")
local ModelProtocol = require("mods.agent.ModelProtocol")
local TaskRuntime = require("mods.agent.TaskRuntime")
local config
local pendingRequest

function _M.configure(options)
  config = options or {}
end

local function requireConfig()
  if not config then error("OpenAIClient 未配置") end
  return config
end

local function finishOnce(callbacks)
  local finished = false
  return function(callback, ...)
    if finished then return end
    finished = true
    if callback then callback(...) end
  end
end

local withoutKey = ModelProtocol.redactKey

local function formatError(text, detail, model, requestUrl, key)
  detail = withoutKey(detail, key)
  if #detail > 500 then detail = detail:sub(1, 500) .. "…" end
  local url = requestUrl:gsub("[?#].*$", ""):gsub("^(https?://)[^/]*@", "%1")
  return withoutKey(text, key) .. (detail ~= "" and "\n响应: " .. detail or "")
    .. "\n模型: " .. model .. "\n地址: " .. withoutKey(url, key)
end

local function cancelTransport(handle)
  if handle then pcall(function() handle.cancel() end) end
end

function _M.sendStream(messages, callbacks)
  callbacks = callbacks or {}
  local finish = finishOnce(callbacks)
  local cfg = requireConfig()
  -- 模型路由：辅助任务（压缩摘要/标题生成）经 callbacks.modelOverride 指定
  -- 其他供应商/模型；未指定或字段不全时维持当前主模型。
  local override = callbacks.modelOverride
  if type(override) == "table" and override.model and override.model ~= "" then
    local wrapped = {}
    for key, value in pairs(cfg) do wrapped[key] = value end
    wrapped.getModel = function() return tostring(override.model) end
    wrapped.getApiUrl = function() return tostring(override.url or "") end
    wrapped.getApiKey = function() return tostring(override.key or "") end
    wrapped.getProtocol = function() return override.protocol end
    wrapped.getProviderId = function() return override.providerId end
    local getMaxTokens = cfg.getMaxTokens
    wrapped.getMaxTokens = function() return tonumber(override.maxTokens) or getMaxTokens() end
    wrapped.useResponses = function() return override.responses == true end
    cfg = wrapped
  end
  local key = cfg.getApiKey()
  if key == "" then finish(callbacks.onError, "请先设置 API Key") return end

  local prepared, body, target = pcall(ModelProtocol.request, cfg, messages, callbacks, true)
  if not prepared then finish(callbacks.onError, "请求参数无效: " .. withoutKey(body, key)) return end
  local encoded, bodyStr = pcall(json.encode, body)
  if not encoded or not bodyStr or bodyStr == "" then finish(callbacks.onError, "请求体编码失败") return end

  local model = cfg.getModel()
  local httpClient = cfg.getHttpClient()
  local retries, attempt = cfg.getRetryCount(), 0
  local requestState = { cancelled = false }
  pendingRequest = requestState
  local function finishRequest(callback, ...)
    requestState.finished = true
    if pendingRequest == requestState then pendingRequest = nil end
    finish(callback, ...)
  end
  function requestState.cancel()
    if requestState.cancelled or requestState.finished then return end
    requestState.cancelled = true
    if requestState.cancelRetry then pcall(requestState.cancelRetry) end
    requestState.cancelRetry = nil
    cancelTransport(requestState.transport)
    requestState.transport = nil
    finishRequest(callbacks.onError, "cancelled")
  end

  local function request()
    if requestState.cancelled or requestState.finished then return end
    requestState.cancelRetry = nil
    attempt = attempt + 1
    local serial, settled = attempt, false
    local function live()
      return not settled and serial == attempt and not requestState.cancelled and not requestState.finished
    end
    local function onComplete(arg1, arg2, explicitError, incomplete, rawResponseOutput, rawReasoningContent)
      if not live() then return end
      settled = true
      requestState.transport = nil
      local text = tostring(arg1 or "")
      local streamedReasoning = rawReasoningContent and tostring(rawReasoningContent) or nil
      if streamedReasoning == "" then streamedReasoning = nil end
      local isError = explicitError == true
        or (explicitError == nil and (text:match("^HTTP %d%d%d$") or text:match("^ERROR:")))
      if isError then
        if attempt <= retries and Protocol.isRetryable(text) then
          local scheduled, cancelRetry = pcall(TaskRuntime.scheduleTimeout, math.min(1200, attempt * 300), request)
          if scheduled then
            requestState.cancelRetry = cancelRetry
            if callbacks.onRetry then callbacks.onRetry() end
            return
          end
        end
        finishRequest(callbacks.onError, formatError(text, arg2, model, target.url, key))
        return
      end
      if incomplete == true then
        if text ~= "" then finishRequest(callbacks.onDone, text, true, nil, nil, streamedReasoning)
        else finishRequest(callbacks.onError, "模型响应在完成前中断，未执行工具") end
        return
      end
      local output = ModelProtocol.parseReplay(rawResponseOutput, target)
      if arg2 and arg2 ~= "" then
        -- Native result replay uses the provider's name verbatim. Both tool
        -- runners normalize later, after recording the provider's history.
        local normalize = target.native and function(name) return type(name) == "string" and name or "" end
          or cfg.normalizeToolName
        local parsed, reasoningContent = Protocol.parseToolCalls(arg2, normalize)
        if parsed and #parsed > 0 then
          if callbacks.disableTools or not callbacks.onToolCalls then
            finishRequest(callbacks.onError, "模型在无需工具的请求中返回了工具调用")
          elseif target.native and (not output or (target.native.canContinueToolCalls
              and not target.native.canContinueToolCalls(model, output))) then
            finishRequest(callbacks.onError, "模型工具调用缺少可回传的响应数据")
          else
            finishRequest(callbacks.onToolCalls, parsed, text, reasoningContent or streamedReasoning, output, target.origin)
          end
          return
        end
      end
      if text ~= "" and type(body.tools) == "table" and #body.tools > 0 and Protocol.hasUnstructuredToolIntent(text) then
        finishRequest(callbacks.onError, formatError("模型表示将调用工具，但未返回结构化工具调用。", text, model, target.url, key))
        return
      end
      if text == "" then
        if target.afterTools and callbacks.onEmptyAfterTools then finishRequest(callbacks.onEmptyAfterTools)
        else finishRequest(callbacks.onError, "AI 未返回内容\n模型: " .. model) end
        return
      end
      finishRequest(callbacks.onDone, text, false, output, target.origin, streamedReasoning)
    end
    local opened, handle = pcall(function()
      return httpClient.openModelStream(target.url, bodyStr, target.headers, target.protocol, function(text)
        if live() and callbacks.onChunk then callbacks.onChunk(tostring(text)) end
      end, onComplete)
    end)
    if not opened then onComplete("ERROR: " .. tostring(handle), nil, true)
    elseif requestState.cancelled then cancelTransport(handle)
    elseif live() then requestState.transport = handle end
  end
  if callbacks.onPrepared then callbacks.onPrepared(cfg.estimateRequestUsage(body)) end
  request()
  return requestState
end

function _M.cancelPending()
  local request = pendingRequest
  pendingRequest = nil
  if request and request.cancel then request.cancel() end
end

function _M.testConnection(onResult)
  local cfg = requireConfig()
  local key = cfg.getApiKey()
  if key == "" then if onResult then onResult(false, "请先设置 API Key") end return end
  local model = cfg.getModel()
  local prepared, body, target = pcall(ModelProtocol.request, cfg, {{ role = "user", content = "ping" }},
    { disableTools = true, maxTokens = 64 }, false)
  if not prepared then if onResult then onResult(false, "请求参数无效: " .. withoutKey(body, key)) end return end
  local opened, err = pcall(function()
    cfg.getHttpClient().postJson(target.url, json.encode(body), target.headers, function(code, payload)
      if not onResult then return end
      local status = tonumber(tostring(code or ""))
      if status == 200 then
        local ok = ModelProtocol.isConnectionResponse(target, payload)
        onResult(ok, ok and "连接成功，模型 " .. model or "HTTP 200，但返回内容不符合所选请求协议")
      else
        local message = status and ("HTTP " .. status) or tostring(code or "网络错误")
        onResult(false, formatError(message, payload, model, target.url, key))
      end
    end)
  end)
  if not opened and onResult then onResult(false, formatError(err, nil, model, target.url, key)) end
end

return _M
