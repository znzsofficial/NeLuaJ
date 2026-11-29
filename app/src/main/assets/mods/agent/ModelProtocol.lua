--- Wire-format selection. Portable conversation/tool state is owned by AgentTurn.
local OpenAI = require("mods.agent.OpenAIProtocol")
local Support = require("mods.agent.NativeProtocolSupport")
local _M = {}

function _M.redactKey(value, key)
  local text = tostring(value or "")
  if not key or key == "" then return text end
  return (text:gsub(key:gsub("(%W)", "%%%1"), "[redacted]"))
end

local function nativeAdapter(protocol)
  if protocol == "anthropic" then return require("mods.agent.AnthropicProtocol") end
  if protocol == "gemini" then return require("mods.agent.GeminiProtocol") end
end

function _M.request(cfg, messages, callbacks, streaming)
  local protocol = cfg.getProtocol and cfg.getProtocol()
  local native = nativeAdapter(protocol)
  local apiUrl, key = cfg.getApiUrl(), cfg.getApiKey()
  if native then
    local model = cfg.getModel()
    local url = native.endpoint(apiUrl, model, streaming)
    local origin = Support.replayOrigin(protocol, url, model, cfg.getProviderId and cfg.getProviderId(), key)
    local body = native.buildRequest(cfg, messages, callbacks, origin)
    if not streaming then body.stream = nil end
    return body, {
      protocol = protocol, url = url, headers = native.requestHeaders(apiUrl, key),
      origin = origin, native = native, afterTools = messages[#messages] and messages[#messages].role == "tool",
    }
  end

  local body, useResponses, last, profile = OpenAI.buildRequest(cfg, messages, callbacks)
  if not streaming then body.stream = false end
  return body, {
    protocol = useResponses and "responses" or "chat",
    url = OpenAI.endpoint(apiUrl, useResponses), headers = OpenAI.requestHeaders(apiUrl, key),
    origin = profile.nativeResponsesHistory and profile.responsesOrigin or nil,
    afterTools = last and last.role == "tool",
  }
end

function _M.requestLimits(body)
  local names = {}
  local function add(tool)
    if type(tool.name) == "string" and tool.name ~= "" then names[tool.name] = true end
  end
  for _, tool in ipairs(body.functions or body.tools or {}) do
    if tool.functionDeclarations then
      for _, declaration in ipairs(tool.functionDeclarations) do add(declaration) end
    else
      add(tool["function"] or tool)
    end
  end
  local maxTokens = body.max_output_tokens or body.max_completion_tokens or body.max_tokens
    or (body.generationConfig and body.generationConfig.maxOutputTokens)
  return maxTokens, names
end

local function decodeObject(value)
  local encoded = tostring(value or "")
  if not encoded:match("^%s*{.*}%s*$") then return nil end
  local ok, decoded = pcall(function() return json.decode(encoded) end)
  if ok and type(decoded) == "table" then return decoded end
end

local overflowCodes = {
  context_length_exceeded = true, context_window_exceeded = true,
  model_context_window_exceeded = true, context_window_overflow = true, context_overflow = true,
  max_context_length_exceeded = true, input_token_limit_exceeded = true, prompt_token_limit_exceeded = true,
}

local function isOverflowCode(code)
  return type(code) == "string" and overflowCodes[code:lower()] == true
end

local overflowMessages = {
  ["context length exceeded"] = true, ["maximum context length exceeded"] = true,
  ["context window exceeded"] = true, ["maximum context window exceeded"] = true,
}

local function explicitContextMessage(message)
  if type(message) ~= "string" then return false end
  message = message:lower():gsub("^%s*", ""):gsub("^error:%s*", ""):gsub("^the%s+", ""):gsub("^your%s+", "")
  local prefix = message:match("^([a-z ]+ exceeded)%f[^a-z]")
  local subject = message:match("^(%a+)%s")
  local input = subject == "input" or subject == "prompt" or subject == "request"
  local contextLimit = message:match("^this [^%.\n]*maximum context length is [%d,]+ tokens")
    or message:match("^maximum context length is [%d,]+ tokens")
  return overflowMessages[prefix] == true
    or (input and (message:match("^[^%.\n]* exceeds? [^%.\n]*context length") ~= nil
      or message:match("^[^%.\n]* exceeds? [^%.\n]*context window") ~= nil))
    or (contextLimit ~= nil
      and (message:find("you requested", 1, true) ~= nil or message:find("your messages resulted", 1, true) ~= nil))
    or message:match("^prompt is too long:%s*[%d,]+ tokens%s*>%s*[%d,]+") ~= nil
    or message:match("^input token count[^%.\n]* exceeds the maximum [^%.\n]*tokens") ~= nil
end

function _M.isContextOverflow(text, detail, streamError)
  local status = tonumber(text:match("^HTTP (%d%d%d)$"))
  if status == 401 or status == 403 then return false end
  -- SSE errors pass only the provider error fields; ordinary streamed text
  -- and transport exceptions never enter this structured fallback.
  if not status and not streamError then return false end
  local payload = decodeObject(streamError or detail)
  local problem = payload and (type(payload.error) == "table" and payload.error or payload)
  if problem and (isOverflowCode(problem.code) or isOverflowCode(problem.type)) then return true end
  if not status then return problem and explicitContextMessage(problem.message) or false end
  if status ~= 400 and status ~= 413 and status ~= 422 then return false end

  if problem then
    return explicitContextMessage(problem.message or problem.error)
  end
  local first = type(detail) == "string" and detail:match("^%s*(.)")
  return first ~= "{" and first ~= "[" and first ~= "<" and explicitContextMessage(detail)
end

local usageFields = {
  chat = { input_tokens = "prompt_tokens", output_tokens = "completion_tokens", total_tokens = "total_tokens" },
  responses = { input_tokens = "input_tokens", output_tokens = "output_tokens", total_tokens = "total_tokens" },
  -- Anthropic reports uncached input and the cache creation/read counts separately.
  anthropic = { input_tokens = "input_tokens", output_tokens = "output_tokens",
    cache_creation_input_tokens = "cache_creation_input_tokens", cache_read_input_tokens = "cache_read_input_tokens" },
  gemini = { input_tokens = "promptTokenCount", output_tokens = "candidatesTokenCount",
    total_tokens = "totalTokenCount", cache_read_input_tokens = "cachedContentTokenCount", reasoning_tokens = "thoughtsTokenCount" },
}

function _M.parseUsage(value, protocol)
  local source = decodeObject(value)
  if not source or not usageFields[protocol] then return nil end
  local usage = {}
  for name, field in pairs(usageFields[protocol]) do
    local count = source[field]
    if type(count) == "number" and count >= 0 and count % 1 == 0 then usage[name] = count end
  end
  if not next(usage) then return nil end
  usage.protocol = protocol
  return usage
end

function _M.parseReplay(encoded, target)
  if not target.origin or not encoded or encoded == "" then return nil end
  if not target.native then return OpenAI.parseResponseOutput(encoded) end
  local ok, output = pcall(json.decode, tostring(encoded))
  if ok and type(output) == "table" and #output > 0 then return output end
end

function _M.isConnectionResponse(target, body)
  local ok, decoded = pcall(json.decode, tostring(body or ""))
  if not ok or type(decoded) ~= "table" or decoded.error ~= nil then return false end
  if target.native then return target.native.isResponse(decoded) end
  if target.protocol == "responses" then
    return type(decoded.output) == "table" and decoded.status ~= "failed"
  end
  return type(decoded.choices) == "table" and type(decoded.choices[1]) == "table"
    and type(decoded.choices[1].message) == "table"
end

function _M.modelsEndpoint(apiUrl, protocol)
  local native = nativeAdapter(protocol)
  if native then return native.modelsEndpoint(apiUrl) end
  return OpenAI.modelsEndpoint(apiUrl)
end

function _M.modelListHeaders(apiUrl, key, protocol)
  local native = nativeAdapter(protocol)
  if native then return native.requestHeaders(apiUrl, key) end
  return OpenAI.authHeaders(apiUrl, key)
end

function _M.parseModelIds(body, protocol)
  local native = nativeAdapter(protocol)
  if native then
    local ok, decoded = pcall(json.decode, tostring(body or ""))
    if not ok or type(decoded) ~= "table" or decoded.error ~= nil or decoded.type == "error" then return nil end
    local ids = native.parseModelIds(decoded)
    if ids then return ids end
    -- Some relays return an OpenAI-style catalog on the native models route.
    if type(decoded.data) ~= "table" or (next(decoded.data) ~= nil and decoded.data[1] == nil) then return nil end
  end
  return OpenAI.parseModelIds(body)
end

return _M
