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
