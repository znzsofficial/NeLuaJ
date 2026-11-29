--- Anthropic Messages request encoding and model discovery.
local Support = require("mods.agent.NativeProtocolSupport")
local M = {}

local function endpoint(apiUrl, path)
  local stem = tostring(apiUrl or ""):match("^[^?#]*"):gsub("/+$", "")
  local terminal = stem:match("/v%d[%w]*/models$") and "/models$" or "/messages$"
  local base, query = Support.versionedBase(apiUrl, terminal, "v1")
  return base .. path .. query
end

function M.endpoint(apiUrl, model, stream)
  return endpoint(apiUrl, "/messages")
end

function M.modelsEndpoint(apiUrl)
  return endpoint(apiUrl, "/models")
end

function M.requestHeaders(apiUrl, key)
  return {
    ["Content-Type"] = "application/json",
    ["x-api-key"] = key,
    ["anthropic-version"] = "2023-06-01",
  }
end

local function nonBlank(value)
  return type(value) == "string" and value:find("%S") ~= nil
end

local function isArray(value)
  if type(value) ~= "table" then return false end
  local length, count = #value, 0
  for key in pairs(value) do
    if type(key) ~= "number" or key % 1 ~= 0 or key < 1 or key > length then return false end
    count = count + 1
  end
  return count == length
end

function M.parseModelIds(decoded)
  if type(decoded) ~= "table" or decoded.error ~= nil or decoded.type == "error" or not isArray(decoded.data) then
    return nil
  end
  local ids, seen = {}, {}
  for _, model in ipairs(decoded.data) do
    local id = type(model) == "table" and model.id
    if nonBlank(id) and not seen[id] then
      ids[#ids + 1] = id
      seen[id] = true
    end
  end
  if #ids == 0 and #decoded.data > 0 then return nil end
  table.sort(ids)
  return ids
end

function M.isResponse(decoded)
  if type(decoded) ~= "table" or decoded.error ~= nil or decoded.type ~= "message" or decoded.role ~= "assistant"
      or not nonBlank(decoded.id) or not nonBlank(decoded.model) or not nonBlank(decoded.stop_reason)
      or not isArray(decoded.content) then return false end
  for _, block in ipairs(decoded.content) do
    if type(block) ~= "table" or not nonBlank(block.type) then return false end
  end
  return true
end

local function isObject(value)
  if type(value) ~= "table" then return false end
  for key in pairs(value) do if type(key) ~= "string" then return false end end
  return true
end

local function equalJson(a, b)
  if type(a) ~= "table" or type(b) ~= "table" then return a == b end
  for key, value in pairs(a) do if not equalJson(value, b[key]) then return false end end
  for key in pairs(b) do if a[key] == nil then return false end end
  return true
end

local function replayInput(input, arguments)
  if not isObject(input) or type(arguments) ~= "string" or not arguments:match("^%s*{.*}%s*$") then return nil end
  if type(json) ~= "table" or type(json.decode) ~= "function" then return nil end
  local ok, decoded = pcall(json.decode, arguments)
  if not ok then return nil end
  if not equalJson(input, decoded) then
    -- A saved Lua projection can turn an array with null slots into an
    -- object with numeric keys. Verify against that representation too.
    local saved, projected = pcall(function() return json.decode(json.encode(decoded)) end)
    if not saved or not equalJson(input, projected) then return nil end
  end
  return Support.argumentObject(arguments, decoded)
end

local function replay(turn)
  if not isArray(turn.output) or #turn.output == 0 then return nil end
  local content, results, seen = {}, {}, {}
  for _, block in ipairs(turn.output) do
    if type(block) ~= "table" then return nil end
    local kind = block.type
    if kind == "text" and type(block.text) == "string" then
      if nonBlank(block.text) then content[#content + 1] = { type = kind, text = block.text } end
    elseif kind == "thinking" and type(block.thinking) == "string" and nonBlank(block.signature) then
      content[#content + 1] = { type = kind, thinking = block.thinking, signature = block.signature }
    elseif kind == "redacted_thinking" and nonBlank(block.data) then
      content[#content + 1] = { type = kind, data = block.data }
    elseif kind == "tool_use" then
      local id, name, position = block.id, block.name, #results + 1
      local result = turn.results and turn.results[position]
      if type(id) ~= "string" or not id:match("^[a-zA-Z0-9_%-]+$") or seen[id] or not nonBlank(name)
          or not result or result.id ~= id or result.name ~= name then return nil end
      local input = replayInput(block.input, result.arguments)
      if not input then return nil end
      seen[id] = true
      content[#content + 1] = { type = kind, id = id, name = name, input = input }
      results[position] = {
        type = "tool_result",
        tool_use_id = id,
        content = result.content ~= "" and result.content or nil,
        is_error = result.ok == false and true or nil,
      }
    else
      return nil
    end
  end
  if #content == 0 or #results ~= #(turn.results or {}) then return nil end
  return content, results
end

local function temperatureFor(cfg, model)
  local name = tostring(model or ""):lower():match("[^/]+$") or ""
  local major, minor = name:match("^claude%-%a+%-(%d+)%-?(%d*)")
  major = tonumber(major)
  -- Claude's newer models no longer expose sampling temperature. Date-only
  -- suffixes on the original Claude 4 models are not minor versions.
  if name:match("^claude%-mythos") or (major and major >= 5)
      or (major == 4 and #minor < 8 and (tonumber(minor) or 0) >= 7) then return nil end
  local temperature = tonumber(cfg.getTemperature())
  if temperature and temperature == temperature then return math.max(0, math.min(1, temperature)) end
end

function M.buildRequest(cfg, messages, callbacks, origin)
  messages, callbacks = messages or {}, callbacks or {}
  local model = cfg.getModel()
  local allowReplay = nonBlank(origin) and not callbacks.disableTools
  local system, turns = Support.turns(messages, origin, allowReplay)
  local body = {
    model = model,
    stream = true,
    max_tokens = callbacks.maxTokens or cfg.getMaxTokens(),
    temperature = temperatureFor(cfg, model),
    system = system ~= "" and system or nil,
    messages = {},
  }

  local function append(role, content)
    body.messages[#body.messages + 1] = { role = role, content = content }
  end
  for _, turn in ipairs(turns) do
    local content, results = replay(turn)
    if content then
      append("assistant", content)
      if #results > 0 then append("user", results) end
    else
      if nonBlank(turn.text) then append(turn.role, turn.text) end
      if nonBlank(turn.evidence) then append("user", turn.evidence) end
    end
  end
  if #body.messages == 0 or body.messages[1].role ~= "user" then
    table.insert(body.messages, 1, { role = "user", content = "..." })
  end
  if body.messages[#body.messages].role == "assistant" then
    append("user", "Continue from where you stopped. Do not repeat the previous content.")
  end

  local tools = {}
  for _, fn in ipairs(Support.tools(cfg, callbacks)) do
    tools[#tools + 1] = { name = fn.name, description = fn.description, input_schema = fn.parameters }
  end
  if #tools > 0 then body.tools = tools end
  return body
end

return M
