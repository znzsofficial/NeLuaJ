--- Model request lifecycle: streaming, retries and request-scoped cancellation.
local _M = {}
local Protocol = require("mods.agent.OpenAIProtocol")
local ModelProtocol = require("mods.agent.ModelProtocol")
local TaskRuntime = require("mods.agent.TaskRuntime")
local config
local pendingRequest
local DEFAULT_CONTEXT_LENGTH = 1024576
local DEFAULT_MAX_TOKENS = 65536

function _M.configure(options)
  config = options or {}
end

local function requireConfig()
  if not config then error("OpenAIClient 未配置") end
  return config
end

local function finishOnce()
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

function _M.captureRequest(options)
  options = options or {}
  local cfg = requireConfig()
  local override = options.modelOverride
  local model, url, key, protocol, providerId
  if type(override) == "table" and override.model and override.model ~= "" then
    model, url, key = override.model, override.url, override.key
    protocol, providerId = override.protocol, override.providerId
  else
    override = nil
    model, url, key = cfg.getModel(), cfg.getApiUrl(), cfg.getApiKey()
    protocol = cfg.getProtocol and cfg.getProtocol()
    providerId = cfg.getProviderId and cfg.getProviderId()
  end
  if protocol ~= "chat" and protocol ~= "responses" and protocol ~= "anthropic" and protocol ~= "gemini" then
    local responses
    if override then responses = override.responses == true
    else responses = cfg.useResponses and cfg.useResponses() == true end
    protocol = responses and "responses" or "chat"
  end
  return {
    model = tostring(model or ""), url = tostring(url or ""), key = tostring(key or ""),
    providerId = providerId, protocol = protocol,
    contextLength = (override and tonumber(override.contextLength))
      or (cfg.getContextLength and tonumber(cfg.getContextLength())) or DEFAULT_CONTEXT_LENGTH,
    maxTokens = tonumber(options.maxTokens) or (override and tonumber(override.maxTokens))
      or (cfg.getMaxTokens and tonumber(cfg.getMaxTokens())) or DEFAULT_MAX_TOKENS,
    temperature = cfg.getTemperature and cfg.getTemperature(),
    retries = (cfg.getRetryCount and tonumber(cfg.getRetryCount())) or 0,
    httpClient = cfg.getHttpClient and cfg.getHttpClient(),
    disableTools = not not options.disableTools, tools = Protocol.configuredTools(cfg, options),
    -- The caller owns this routing object. Only the wire schemas are copied here.
    mcpSnapshot = options.mcpSnapshot,
    estimateTokens = cfg.estimateTokens, normalizeToolName = cfg.normalizeToolName,
  }
end

local function prepareRequest(messages, snapshot)
  local cfg = {
    getModel = function() return snapshot.model end,
    getApiUrl = function() return snapshot.url end,
    getApiKey = function() return snapshot.key end,
    getProtocol = function() return snapshot.protocol end,
    getProviderId = function() return snapshot.providerId end,
    getTemperature = function() return snapshot.temperature end,
    getMaxTokens = function() return snapshot.maxTokens end,
  }
  local prepared, body, target = pcall(ModelProtocol.request, cfg, messages, {
    disableTools = snapshot.disableTools, builtinTools = snapshot.tools,
  }, true)
  if not prepared then return nil, "请求参数无效: " .. withoutKey(body, snapshot.key) end
  local encoded, bodyStr = pcall(function() return json.encode(body) end)
  if not encoded or type(bodyStr) ~= "string" or bodyStr == "" then return nil, "请求体编码失败" end

  local maxTokens, advertisedTools = ModelProtocol.requestLimits(body)
  maxTokens = maxTokens or snapshot.maxTokens
  local used = snapshot.estimateTokens and snapshot.estimateTokens(bodyStr) or math.ceil(#bodyStr / 4)
  local usage = {
    used = used, budget = math.max(0, snapshot.contextLength - maxTokens),
    contextLength = snapshot.contextLength, maxTokens = maxTokens,
    protocol = target.protocol, advertisedTools = advertisedTools,
  }
  return { bodyStr = bodyStr, body = body, target = target, usage = usage }
end

function _M.estimateRequestUsage(messages, snapshot)
  local request, err = prepareRequest(messages, snapshot or _M.captureRequest())
  return request and request.usage, err
end

local function wireToolName(name)
  return type(name) == "string" and name or ""
end

function _M.sendStream(messages, callbacks)
  callbacks = callbacks or {}
  local finish = finishOnce()
  local snapshot = callbacks.requestSnapshot or _M.captureRequest(callbacks)
  local key = snapshot.key
  if key == "" then finish(callbacks.onError, "请先设置 API Key") return end
  local prepared, err = prepareRequest(messages, snapshot)
  if not prepared then finish(callbacks.onError, err) return end

  local bodyStr, body, target, usage = prepared.bodyStr, prepared.body, prepared.target, prepared.usage
  local advertisedTools = usage.advertisedTools
  local model, httpClient, retries = snapshot.model, snapshot.httpClient, snapshot.retries
  local disableTools = snapshot.disableTools
  -- Native replay requires the provider's name verbatim. Keep the existing
  -- normalization of names returned by Chat Completions and Responses.
  local normalize = not target.native and snapshot.normalizeToolName or wireToolName

  local attempt = 0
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
    if callbacks.validateRequest then
      local checked, valid = pcall(callbacks.validateRequest)
      if not checked or not valid then
        finishRequest(callbacks.onError, "请求作用域已变化", { code = "context_changed" })
        return
      end
    end
    attempt = attempt + 1
    if attempt == 1 and callbacks.onPrepared then
      usage.advertisedTools = {}
      for name in pairs(advertisedTools) do usage.advertisedTools[name] = true end
      callbacks.onPrepared(usage)
      if requestState.cancelled or requestState.finished then return end
    end
    local serial, settled = attempt, false
    local function live()
      return not settled and serial == attempt and not requestState.cancelled and not requestState.finished
    end
    local function processResponse(arg1, arg2, explicitError, incomplete, rawResponseOutput, rawReasoningContent, wireMetadata)
      local text = tostring(arg1 or "")
      local streamedReasoning = rawReasoningContent and tostring(rawReasoningContent) or nil
      if streamedReasoning == "" then streamedReasoning = nil end
      local isError = explicitError == true
        or (explicitError == nil and (text:match("^HTTP %d%d%d$") or text:match("^ERROR:")))
      if isError then
        local overflow = ModelProtocol.isContextOverflow(text, arg2, wireMetadata)
        if not overflow and attempt <= retries and Protocol.isRetryable(text) then
          local scheduled, cancelRetry = pcall(TaskRuntime.scheduleTimeout, math.min(1200, attempt * 300), request)
          if scheduled then
            requestState.cancelRetry = cancelRetry
            if callbacks.onRetry then callbacks.onRetry() end
            return
          end
        end
        local message = formatError(text, arg2, model, target.url, key)
        if overflow then finishRequest(callbacks.onError, message, { code = "context_overflow" })
        else finishRequest(callbacks.onError, message) end
        return
      end
      if callbacks.onUsage and wireMetadata then
        local reported = ModelProtocol.parseUsage(wireMetadata, target.protocol)
        if reported then pcall(callbacks.onUsage, reported) end
        if requestState.finished then return end
      end
      if incomplete == true then
        if text ~= "" then finishRequest(callbacks.onDone, text, true, nil, nil, streamedReasoning)
        else finishRequest(callbacks.onError, "模型响应在完成前中断，未执行工具") end
        return
      end
      local output = ModelProtocol.parseReplay(rawResponseOutput, target)
      if arg2 and arg2 ~= "" then
        local parsed, reasoningContent, invalid = Protocol.parseToolCalls(arg2, normalize)
        if invalid then
          finishRequest(callbacks.onError, "模型返回了无效的工具参数，未执行工具")
          return
        end
        if parsed and #parsed > 0 then
          if disableTools or not callbacks.onToolCalls then
            finishRequest(callbacks.onError, "模型在无需工具的请求中返回了工具调用")
          elseif target.native and (not output or (target.native.canContinueToolCalls
              and not target.native.canContinueToolCalls(model, output))) then
            finishRequest(callbacks.onError, "模型工具调用缺少可回传的响应数据")
          else
            finishRequest(callbacks.onToolCalls, parsed, text, reasoningContent or streamedReasoning, output,
              target.origin, advertisedTools)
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
    local function onComplete(...)
      if not live() then return end
      settled = true
      requestState.transport = nil
      local ok, err = pcall(processResponse, ...)
      if not ok then
        -- A consumer exception after delivery is not a second model result.
        if requestState.finished or requestState.cancelRetry or serial ~= attempt then error(err, 0) end
        finishRequest(callbacks.onError, "模型响应解析失败，未执行工具")
      end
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
