--- Shared message and URL handling for the native Messages and GenerateContent formats.
local OpenAIProtocol = require("mods.agent.OpenAIProtocol")
local _M = {}
local JSONObject, MessageDigest

function _M.replayOrigin(protocol, url, model, providerId, key)
  -- Relay query parameters can select different upstreams or contain secrets.
  -- Keep the complete routing identity, but never persist the query verbatim.
  local fields = { protocol, url, model, tostring(providerId or ""), key }
  for i, value in ipairs(fields) do fields[i] = #value .. ":" .. value end
  MessageDigest = MessageDigest or luajava.bindClass("java.security.MessageDigest")
  local input = luajava.newInstance("java.lang.String", table.concat(fields))
  local bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes("UTF-8"))
  local hex = {}
  for i = 0, 31 do hex[i + 1] = string.format("%02x", bytes[i] % 256) end
  return protocol .. ":" .. table.concat(hex)
end

function _M.versionedBase(apiUrl, terminalPattern, defaultVersion)
  local url = tostring(apiUrl or ""):gsub("#.*$", "")
  local base, query = url:match("^([^?]*)(.*)$")
  base = base:gsub("/+$", ""):gsub(terminalPattern, "")
  -- A provider previously configured with a full compatibility endpoint can
  -- keep its proxy prefix when the model switches to the native format.
  base = base:gsub("/chat/completions$", ""):gsub("/responses$", ""):gsub("(/v%d[%w]*)/openai$", "%1")
  if not base:match("/v%d[%w]*$") then base = base .. "/" .. defaultVersion end
  return base, query
end

function _M.tools(cfg, callbacks)
  local functions = {}
  for _, tool in ipairs(OpenAIProtocol.configuredTools(cfg, callbacks)) do
    local fn = tool["function"]
    functions[#functions + 1] = { name = fn.name, description = fn.description, parameters = fn.parameters }
  end
  return functions
end

-- Lua tables do not distinguish an empty JSON array from an object and drop
-- nulls. The original argument string is already in portable tool history.
function _M.argumentObject(arguments, fallback)
  if type(arguments) ~= "string" or not luajava then return fallback end
  local ok, value = pcall(function()
    JSONObject = JSONObject or luajava.bindClass("org.json.JSONObject")
    return JSONObject(arguments)
  end)
  return ok and value or fallback
end

local function textOf(content)
  if type(content) ~= "table" then return tostring(content or "") end
  local parts = {}
  for _, part in ipairs(content) do
    if type(part) == "table" and (part.type == "text" or part.type == "input_text" or part.type == "output_text")
        and type(part.text) == "string" then
      parts[#parts + 1] = part.text
    end
  end
  return table.concat(parts, "\n")
end

local function toolEvidence(result, name)
  local label = result.tool_ok == false and "Failed tool result" or "Tool result"
  return label .. " (" .. tostring(name or result.name or result.tool_call_id or "tool") .. "):\n" .. textOf(result.content)
end

-- Collect only adjacent results that can be paired with every original call.
-- Unpaired and cross-protocol history remains portable text, including the result evidence.
local function collectResults(messages, first, calls)
  local functions, results, evidence = {}, {}, {}
  for _, call in ipairs(calls) do
    local fn = call["function"] or call
    local id = tostring(call.id or "")
    functions[id] = fn
  end

  local index = first
  while index <= #messages and messages[index].role == "tool" do
    local item = messages[index]
    local id = tostring(item.tool_call_id or "")
    local fn = functions[id]
    local name = fn and fn.name
    evidence[#evidence + 1] = toolEvidence(item, name)
    if name and not results[id] then
      results[id] = { id = id, name = name, arguments = fn.arguments, content = textOf(item.content), ok = item.tool_ok }
    end
    index = index + 1
  end

  local ordered, seen = {}, {}
  for _, call in ipairs(calls) do
    local id = tostring(call.id or "")
    if id == "" or seen[id] or not results[id] then break end
    ordered[#ordered + 1] = results[id]
    seen[id] = true
  end
  if #ordered ~= #calls or #evidence ~= #calls then ordered = nil end
  return index, ordered, #evidence > 0 and table.concat(evidence, "\n\n") or nil
end

function _M.turns(messages, origin, allowReplay)
  local instructions, turns = {}, {}
  local index = 1
  while index <= #messages do
    local item = messages[index]
    local text = textOf(item.content)
    index = index + 1
    if item.role == "system" or item.role == "developer" then
      if text ~= "" then instructions[#instructions + 1] = text end
    elseif item.role == "assistant" then
      local output = allowReplay and type(origin) == "string" and origin ~= "" and item.response_origin == origin
        and type(item.response_output) == "table"
        and #item.response_output > 0 and item.response_output or nil
      local results, evidence
      if type(item.tool_calls) == "table" and #item.tool_calls > 0 then
        index, results, evidence = collectResults(messages, index, item.tool_calls)
        if not results then output = nil end
      end
      if text ~= "" or output or evidence then
        turns[#turns + 1] = { role = "assistant", text = text, output = output, results = results, evidence = evidence }
      end
    elseif item.role == "tool" then
      turns[#turns + 1] = { role = "user", text = toolEvidence(item) }
    elseif item.role == "user" and text ~= "" then
      turns[#turns + 1] = { role = "user", text = text }
    end
  end
  return table.concat(instructions, "\n\n"), turns
end

return _M
