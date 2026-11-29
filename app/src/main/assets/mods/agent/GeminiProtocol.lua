--- Request encoding for the Gemini GenerateContent REST endpoints.
local Support = require("mods.agent.NativeProtocolSupport")
local _M = {}

local function versionedBase(apiUrl)
  local path = tostring(apiUrl or ""):match("^[^?#]*"):gsub("/+$", "")
  local terminal = path:match("/models$") and "/models$" or "/models/[^/]+:[^/]+$"
  return Support.versionedBase(apiUrl, terminal, "v1beta")
end

local function queryValue(value)
  return (value:gsub("%%(%x%x)", function(hex) return string.char(tonumber(hex, 16)) end))
end

local function requestQuery(query, stream)
  local params = {}
  for field in query:sub(2):gmatch("[^&]+") do
    local name, value = field:match("^([^=]*)=?(.*)$")
    name = queryValue(name):lower()
    if name == "alt" or name == "$alt" then
      if not stream and queryValue(value) == "json" then params[#params + 1] = field end
    elseif name ~= "key" and name ~= "" then
      params[#params + 1] = field
    end
  end
  if stream then params[#params + 1] = "alt=sse" end
  return #params > 0 and ("?" .. table.concat(params, "&")) or ""
end

local function modelId(name)
  if type(name) ~= "string" then return nil end
  local id = name:match("^%s*(.-)%s*$"):gsub("^models/", "")
  return id ~= "" and id or nil
end

function _M.endpoint(apiUrl, model, stream)
  local id = modelId(model)
  if not id or not apiUrl or apiUrl == "" then return "" end
  local base, query = versionedBase(apiUrl)
  local segment = id:gsub("[^A-Za-z0-9_.~%-]", function(byte) return string.format("%%%02X", byte:byte()) end)
  local method = stream and ":streamGenerateContent" or ":generateContent"
  return base .. "/models/" .. segment .. method .. requestQuery(query, stream)
end

function _M.requestHeaders(_, key)
  return { ["Content-Type"] = "application/json", ["x-goog-api-key"] = key }
end

function _M.modelsEndpoint(apiUrl)
  if not apiUrl or apiUrl == "" then return "" end
  local base, query = versionedBase(apiUrl)
  return base .. "/models" .. requestQuery(query, false)
end

local function isArray(items)
  if type(items) ~= "table" then return false end
  local length, count = #items, 0
  for key in pairs(items) do
    if type(key) ~= "number" or key < 1 or key > length or key % 1 ~= 0 then return false end
    count = count + 1
  end
  return count == length
end

local function supportsGenerateContent(methods)
  -- New API's native model list omits this metadata.
  if methods == nil then return true end
  if not isArray(methods) then return false end
  for _, method in ipairs(methods) do
    if method == "generateContent" or method == "streamGenerateContent" then return true end
  end
  return false
end

function _M.parseModelIds(decoded)
  if type(decoded) ~= "table" or decoded.error ~= nil or decoded.type == "error"
      or not isArray(decoded.models) then return nil end
  local ids, seen, hasModel = {}, {}, false
  for _, model in ipairs(decoded.models) do
    local id = type(model) == "table" and modelId(model.name)
    if id then hasModel = true end
    if id and not seen[id] and supportsGenerateContent(model.supportedGenerationMethods) then
      ids[#ids + 1] = id
      seen[id] = true
    end
  end
  if #decoded.models > 0 and not hasModel then return nil end
  table.sort(ids)
  return ids
end

local function functionName(name)
  return type(name) == "string" and #name <= 128 and name:match("^[A-Za-z0-9_.:%-]+$") ~= nil
end

local schemaTypes = { ARRAY = true, BOOLEAN = true, INTEGER = true, NUMBER = true, OBJECT = true, STRING = true }

local function stringList(value)
  if not isArray(value) or #value == 0 then return nil end
  local list = {}
  for index, item in ipairs(value) do
    if type(item) ~= "string" then return nil end
    list[index] = item
  end
  return list
end

-- Project onto the common typed Schema subset for v1/v1beta and relays.
-- Ignore foreign keywords; omit declarations whose basic shape cannot be expressed.
local function toolSchema(schema, depth)
  if type(schema) ~= "table" or type(schema.type) ~= "string" or schema["$ref"] ~= nil or depth > 32 then return nil end
  local kind = schema.type:upper()
  if not schemaTypes[kind] then return nil end
  local output = { type = kind }
  for _, field in ipairs({ "description", "format", "title" }) do
    if type(schema[field]) == "string" then output[field] = schema[field] end
  end
  if type(schema.nullable) == "boolean" then output.nullable = schema.nullable end
  if kind == "OBJECT" then
    local properties = {}
    if type(schema.properties) == "table" then
      for name, child in pairs(schema.properties) do
        if type(name) ~= "string" then return nil end
        local property = toolSchema(child, depth + 1)
        if not property then return nil end
        properties[name] = property
      end
    end
    local required = stringList(schema.required)
    if schema.required ~= nil and not required and (type(schema.required) ~= "table" or next(schema.required)) then
      return nil
    end
    for _, name in ipairs(required or {}) do
      if not properties[name] then return nil end
    end
    if next(properties) then
      output.properties = properties
    elseif depth > 1 or schema.oneOf or schema.anyOf or schema.allOf
        or schema.patternProperties or schema.additionalProperties == true or type(schema.additionalProperties) == "table" then
      return nil
    end
    output.required = required
  elseif kind == "ARRAY" then
    output.items = toolSchema(schema.items, depth + 1)
    if not output.items then return nil end
  elseif kind == "STRING" then
    output.enum = stringList(schema.enum)
  end
  return output
end

local partFields = { text = true, thought = true, thoughtSignature = true, functionCall = true }
local callFields = { id = true, name = true, args = true }

local function hasOnlyFields(item, allowed)
  if type(item) ~= "table" then return false end
  for key in pairs(item) do
    if not allowed[key] then return false end
  end
  return true
end

local function isObject(item)
  if type(item) ~= "table" then return false end
  for key in pairs(item) do
    if type(key) ~= "string" then return false end
  end
  return true
end

local function validPart(part)
  if not hasOnlyFields(part, partFields) then return false end
  if part.thought ~= nil and type(part.thought) ~= "boolean" then return false end
  if part.thoughtSignature ~= nil and type(part.thoughtSignature) ~= "string" then return false end
  local call = part.functionCall
  if call == nil then
    return type(part.text) == "string" or (part.text == nil and part.thoughtSignature ~= nil)
  end
  return part.text == nil and hasOnlyFields(call, callFields) and functionName(call.name)
    and (call.id == nil or type(call.id) == "string") and (call.args == nil or isObject(call.args))
end

function _M.isResponse(decoded)
  if type(decoded) ~= "table" or decoded.error ~= nil or decoded.type == "error"
      or not isArray(decoded.candidates) then return false end
  local feedback = decoded.promptFeedback
  if type(feedback) == "table" and feedback.blockReason and feedback.blockReason ~= ""
      and feedback.blockReason ~= "BLOCK_REASON_UNSPECIFIED" then return false end
  local candidate = decoded.candidates[1]
  if type(candidate) ~= "table" then return false end
  local reason = candidate.finishReason
  local finished = reason == "STOP" or reason == "MAX_TOKENS"
  if reason ~= nil and reason ~= "" and not finished then return false end
  local content = candidate.content
  if content == nil then return finished end
  if type(content) ~= "table" or (content.role ~= nil and content.role ~= "model") then return false end
  if content.parts == nil then return finished end
  if not isArray(content.parts) then return false end
  if #content.parts == 0 then return finished end
  for _, part in ipairs(content.parts) do
    if not validPart(part) then return false end
  end
  return true
end

local function usesStrictSignatures(model)
  local id = modelId(model) or ""
  local name = id:match("[^/]+$") or ""
  local major = name:lower():match("^gemini%-(%d+)")
  return major == "3" or major == "4"
end

local function firstCallHasSignature(parts)
  for _, part in ipairs(parts) do
    if type(part) == "table" and part.functionCall then
      return type(part.thoughtSignature) == "string" and part.thoughtSignature ~= ""
    end
  end
  return false
end

function _M.canContinueToolCalls(model, parts)
  return not usesStrictSignatures(model) or firstCallHasSignature(parts)
end

local function sameValue(left, right)
  if type(left) ~= "table" or type(right) ~= "table" then return left == right end
  for key, value in pairs(left) do
    if not sameValue(value, right[key]) then return false end
  end
  for key in pairs(right) do
    if left[key] == nil then return false end
  end
  return true
end

local function matchesArguments(args, arguments)
  if arguments == nil then return true end
  if type(arguments) ~= "string" or not arguments:match("^%s*{.*}%s*$") then return false end
  if not json or not json.decode then return true end
  local ok, decoded = pcall(json.decode, arguments)
  if not ok or not isObject(decoded) then return false end
  if sameValue(args or {}, decoded) then return true end
  -- Saving a Lua table can stringify sparse array keys after JSON nulls were dropped.
  local saved, persisted = pcall(function() return json.decode(json.encode(decoded)) end)
  return saved and sameValue(args or {}, persisted)
end

local function replay(turn, strictSignatures)
  local parts = turn.output
  if not isArray(parts) or #parts == 0 then return nil end
  local results, responses, seen, output = turn.results or {}, {}, {}, {}
  if strictSignatures and #results > 0 and not firstCallHasSignature(parts) then return nil end
  for index, part in ipairs(parts) do
    -- Never drop an individual part: its position may be bound to a signature.
    if not validPart(part) then return nil end
    output[index] = part
    local call = part.functionCall
    if call then
      local ordinal = #responses + 1
      local wireId = call.id ~= "" and call.id or nil
      local id = wireId or ("gemini_call_" .. ordinal)
      local result = results[ordinal]
      if not result or result.id ~= id or result.name ~= call.name or seen[id] then return nil end
      if not matchesArguments(call.args, result.arguments) then return nil end
      seen[id] = true
      if call.args ~= nil then
        output[index] = {
          thought = part.thought, thoughtSignature = part.thoughtSignature,
          functionCall = { id = call.id, name = call.name, args = Support.argumentObject(result.arguments, call.args) },
        }
      end
      local response = result.ok == false and { error = result.content } or { output = result.content }
      responses[ordinal] = { functionResponse = { name = call.name, id = wireId, response = response } }
    end
  end
  if #responses ~= #results then return nil end
  return output, responses
end

function _M.buildRequest(cfg, messages, callbacks, origin)
  callbacks = callbacks or {}
  local allowReplay = type(origin) == "string" and origin ~= "" and not callbacks.disableTools
  local systemText, turns = Support.turns(messages or {}, origin, allowReplay)
  local strictSignatures = usesStrictSignatures(cfg.getModel())
  local contents, lastTextTurn = {}, nil
  local function appendText(role, text)
    if not text or text == "" then return end
    if lastTextTurn and contents[#contents] == lastTextTurn and lastTextTurn.role == role then
      lastTextTurn.parts[#lastTextTurn.parts + 1] = { text = text }
    else
      lastTextTurn = { role = role, parts = { { text = text } } }
      contents[#contents + 1] = lastTextTurn
    end
  end
  for _, turn in ipairs(turns) do
    if turn.role == "assistant" then
      local parts, responses = replay(turn, strictSignatures)
      if parts then
        contents[#contents + 1] = { role = "model", parts = parts }
        if #responses > 0 then contents[#contents + 1] = { role = "user", parts = responses } end
      else
        appendText("model", turn.text)
        appendText("user", turn.evidence)
      end
    else
      appendText("user", turn.text)
    end
  end
  if #contents == 0 or contents[#contents].role ~= "user" then appendText("user", "Continue.") end
  if contents[1].role == "model" then
    table.insert(contents, 1, { role = "user", parts = { { text = "Conversation history follows." } } })
  end

  local body = {
    contents = contents,
    generationConfig = { maxOutputTokens = callbacks.maxTokens or cfg.getMaxTokens(), temperature = cfg.getTemperature() },
  }
  if systemText ~= "" then body.systemInstruction = { parts = { { text = systemText } } } end

  local declarations, declared = {}, {}
  for _, tool in ipairs(Support.tools(cfg, callbacks)) do
    if functionName(tool.name) and not declared[tool.name] then
      local parameters = toolSchema(tool.parameters, 1)
      if parameters and parameters.type == "OBJECT" then
        declarations[#declarations + 1] = {
          name = tool.name, description = tool.description,
          parameters = parameters.properties and parameters or nil,
        }
        declared[tool.name] = true
      end
    end
  end
  if #declarations > 0 then
    body.tools = { { functionDeclarations = declarations } }
    body.toolConfig = { functionCallingConfig = { mode = "AUTO" } }
  end
  return body
end

return _M
