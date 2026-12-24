--- MCP protocol helpers shared by Streamable HTTP and legacy HTTP+SSE.
local Json = require("mods.agent.McpJson")
local Base64 = luajava.bindClass("android.util.Base64")
local M = {}

M.DEFAULT_PROTOCOL = "2026-07-28"
M.LEGACY_DEFAULT_PROTOCOL = "2025-11-25"
M.LEGACY_PROTOCOLS = { "2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05" }
M.transportHeaders = {
  ["accept"] = true, ["content-type"] = true, ["mcp-method"] = true,
  ["mcp-name"] = true, ["mcp-protocol-version"] = true, ["mcp-session-id"] = true,
}
M.clientInfo = { name = "NeLuaJ+", version = "1.0" }

function M.pack(...)
  local fields = {}
  for index = 1, select("#", ...) do
    local value = tostring(select(index, ...) or "")
    fields[index] = #value .. ":" .. value
  end
  return table.concat(fields)
end

function M.serverKey(server)
  local parts = {}
  local headers = server.headers
  if type(headers) == "table" then
    for key, value in pairs(headers) do
      parts[#parts + 1] = M.pack(key, type(value), tostring(value))
    end
    table.sort(parts)
  end
  return M.pack(server.url) .. table.concat(parts)
end

function M.shortHash(text)
  local value = 0
  for index = 1, #text do value = (value * 131 + text:byte(index)) % 2147483647 end
  return string.format("%08x", value)
end

function M.isModernProtocol(version) return version == M.DEFAULT_PROTOCOL end

function M.usesLegacySession(version)
  for _, known in ipairs(M.LEGACY_PROTOCOLS) do
    if version == known then return true end
  end
  return false
end

function M.supportedProtocols(rpcError)
  if type(rpcError) ~= "table" then return {} end
  local data = rpcError.data
  if type(data) == "table" and type(data.supported) == "table" then return data.supported end
  -- Older initialize implementations only report supported versions in text.
  local versions = {}
  if type(rpcError.message) == "string" then
    for version in rpcError.message:gmatch("%d%d%d%d%-%d%d%-%d%d") do versions[#versions + 1] = version end
  end
  return versions
end

--- Explicit false means notification: no request ID or allocation.
function M.newRequest(method, params, id, allocateId)
  local payload = { jsonrpc = "2.0", method = method, params = params or {} }
  if id ~= false then payload.id = id == nil and allocateId() or id end
  return payload
end

function M.encodeRequest(payload, rawArguments)
  if not rawArguments then return json.encode(payload) end
  -- Only the private argument snapshot can supply rawArguments. Insert the
  -- verified object at a known JSON object boundary, never by pattern replacement.
  local envelope = json.encode({ jsonrpc = payload.jsonrpc, id = payload.id, method = payload.method })
  local params = json.encode(payload.params)
  if not envelope or envelope:sub(-1) ~= "}" or not params or params:sub(-1) ~= "}" then return nil end
  return envelope:sub(1, -2) .. ',"params":' .. params:sub(1, -2) .. ',"arguments":' .. rawArguments .. '}}'
end

function M.argumentSnapshot(args, raw)
  if raw ~= nil then
    local values = Json.decode(raw, Json.ARGUMENT_LIMIT, true)
    if not Json.isObject(values) then return nil, "MCP_INVALID_ARGUMENTS" end
    return { values = values, raw = raw }
  end
  if args == nil then args = {} end
  local function copy(value, depth)
    if type(value) ~= "table" then return value end
    if depth > 64 then error("MCP_INVALID_ARGUMENTS", 0) end
    local out = {}
    for key, item in pairs(value) do out[key] = copy(item, depth + 1) end
    return out
  end
  if type(args) ~= "table" then return nil, "MCP_INVALID_ARGUMENTS" end
  local ok, values = pcall(copy, args, 0)
  if not ok then return nil, "MCP_INVALID_ARGUMENTS" end
  return { values = values }
end

function M.requestHeaders(server, accept)
  local headers = { Accept = accept }
  for name, value in pairs(server.headers or {}) do
    local lower = tostring(name):lower()
    if not M.transportHeaders[lower] and not lower:match("^mcp%-param%-") then
      headers[tostring(name)] = tostring(value)
    end
  end
  return headers
end

function M.encodeHeaderValue(value)
  local text = tostring(value)
  local sentinel = text:sub(1, 9) == "=?base64?" and text:sub(-2) == "?="
  if text ~= "" and text:sub(1, 1) ~= " " and text:sub(-1) ~= " " and not text:find("[^ -~]")
      and not sentinel then return text end
  local bytes = luajava.newInstance("java.lang.String", text).getBytes("UTF-8")
  return "=?base64?" .. tostring(Base64.encodeToString(bytes, Base64.NO_WRAP)) .. "?="
end

local function validHeaderName(name)
  return type(name) == "string" and name:match("^[!#$%%&'*+.^_`|~A-Za-z0-9%-]+$") ~= nil
end

function M.collectParamHeaders(schema, args)
  local headers = {}
  local function visit(node, values)
    if type(node) ~= "table" or type(node.properties) ~= "table" or not Json.isObject(values) then return end
    for key, property in pairs(node.properties) do
      if type(property) == "table" then
        local value = values[key]
        local headerName = property["x-mcp-header"]
        if validHeaderName(headerName) then
          local text
          if property.type == "integer" then text = Json.safeInteger(value)
          elseif type(value) == property.type and (property.type == "boolean" or property.type == "string") then
            text = tostring(value)
          end
          if text then headers["Mcp-Param-" .. headerName] = M.encodeHeaderValue(text) end
        end
        visit(property, value)
      end
    end
  end
  visit(schema, args)
  return headers
end

function M.validateHeaderSchema(schema)
  local seen = {}
  local function visit(node, staticPath, root)
    if type(node) ~= "table" then return true end
    local name = node["x-mcp-header"]
    if name ~= nil then
      if root or not staticPath or not validHeaderName(name) or seen[name:lower()]
          or (node.type ~= "string" and node.type ~= "boolean" and node.type ~= "integer") then return false end
      seen[name:lower()] = true
    end
    for key, nested in pairs(node) do
      if key == "properties" and Json.isObject(nested) then
        for _, property in pairs(nested) do
          if not visit(property, staticPath, false) then return false end
        end
      elseif key ~= "x-mcp-header" and not visit(nested, false, false) then return false end
    end
    return true
  end
  return visit(schema, true, true)
end

function M.responseHeader(response, name)
  local ok, value = pcall(function() return response.header(name) end)
  return ok and type(value) == "string" and value or nil
end

function M.decodeResponse(raw, expectedId)
  local decoded = Json.decode(raw, 2 * 1024 * 1024)
  local function match(value)
    if not Json.isObject(value) or value.jsonrpc ~= "2.0" or value.method ~= nil then return false end
    if (value.result == nil) == (value.error == nil) then return false end
    if value.error ~= nil and not Json.isObject(value.error) then return false end
    return value.id == expectedId and expectedId ~= nil
  end
  -- Even an uncorrelated result makes a session-bearing 404 ambiguous. Keep
  -- it out of the request's result, but tell the transport not to replay it.
  local function hasResult(value)
    return Json.isObject(value) and value.result ~= nil
  end
  if match(decoded) then return decoded, hasResult(decoded) end
  if Json.isArray(decoded) then
    local matched, resultSeen
    for _, candidate in ipairs(decoded) do
      if not matched and match(candidate) then matched = candidate end
      resultSeen = resultSeen or hasResult(candidate)
    end
    return matched, resultSeen
  end
  return nil, hasResult(decoded)
end

return M
