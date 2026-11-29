--- A refresh builds an entire catalog off to the side. A caller can publish
--- it with one assignment once the server generation is still current.
local Json = require("mods.agent.McpJson")
local Protocol = require("mods.agent.MCPProtocol")
local M = { MAX_PAGES = 20, MAX_SCHEMA_BYTES = 16 * 1024, MAX_TOOL_BYTES = 64 * 1024, MAX_TOOLS = 64 }
local MAX_CATALOG_BYTES = 4 * M.MAX_TOOL_BYTES
local MAX_CATALOG_TOOLS = 4 * M.MAX_TOOLS

function M.namespace(server)
  return (tostring(server.name or "mcp"):gsub("[^%w_%-]", "_"))
end

function M.toolName(server, index, name)
  local clean = name:gsub("[^%w_%-]", "_")
  -- Preserve the wire names of existing configurations and saved conversations.
  local identity = tostring(server.name or "") .. "\n" .. tostring(server.url or "") .. "\n" .. index .. "\n" .. name
  return ("mcp__" .. M.namespace(server) .. "__" .. clean):sub(1, 54) .. "__" .. Protocol.shortHash(identity)
end

function M.schema(entry, name)
  return {
    type = "function",
    ["function"] = { name = name, description = entry.description, parameters = entry.schema },
  }
end

-- A new list may change where a parameter is mirrored on the wire without
-- changing the tool declared to the model. Other descriptor changes require
-- a new model snapshot. Compare the decoded JSON shapes, including null and [].
local function sameValue(left, right, path)
  if left == right then return true end
  if type(left) ~= "table" or type(right) ~= "table" or left == Json.null or right == Json.null
      or Json.isArray(left) ~= Json.isArray(right) then return false end
  for key, value in pairs(left) do
    if path ~= "property" or key ~= "x-mcp-header" then
      local nextPath
      if path == "tool" and (key == "inputSchema" or key == "input_schema") then nextPath = "schema"
      elseif (path == "schema" or path == "property") and key == "properties" then nextPath = "properties"
      elseif path == "properties" then nextPath = "property" end
      if not sameValue(value, right[key], nextPath) then return false end
    end
  end
  for key in pairs(right) do
    if left[key] == nil and (path ~= "property" or key ~= "x-mcp-header") then return false end
  end
  return true
end

function M.sameTool(previous, latest)
  return previous and latest and (previous == latest or sameValue(previous.tool, latest.tool,
    previous.mirrorsHeaders and latest.mirrorsHeaders and "tool" or nil))
end

function M.new()
  return { entries = {}, byName = {}, bytes = 0, rejected = 0, expiresAt = math.huge, cacheScope = "public" }
end

local function addTool(catalog, tool, modern, seen)
  if not Json.isObject(tool) or type(tool.name) ~= "string" or tool.name == "" or #tool.name > 1024 then return false end
  if seen[tool.name] then return true end
  seen[tool.name] = true
  if #catalog.entries >= MAX_CATALOG_TOOLS or catalog.bytes >= MAX_CATALOG_BYTES then return false end
  local schema = tool.inputSchema or tool.input_schema or { type = "object", properties = {} }
  if not Json.isObject(schema) or schema.type ~= "object" or (modern and not Protocol.validateHeaderSchema(schema)) then
    return false
  end
  local entry = { name = tool.name, description = type(tool.description) == "string" and tool.description or "",
    schema = Json.toLua(schema) }
  -- Size the exact OpenAI shape with the maximum possible public name. The
  -- total also accounts for separators when the list is encoded as JSON.
  local ok, encoded = pcall(json.encode, M.schema(entry, string.rep("x", 64)))
  if not ok or type(encoded) ~= "string" then return false end
  entry.bytes = #encoded + 1
  if entry.bytes > M.MAX_SCHEMA_BYTES then return false end
  local rawOk, raw = pcall(json.encode, Json.toLua(tool))
  if not rawOk or type(raw) ~= "string" or catalog.bytes + #raw + entry.bytes > MAX_CATALOG_BYTES then return false end
  entry.tool, entry.mirrorsHeaders = tool, modern
  catalog.entries[#catalog.entries + 1] = entry
  catalog.byName[entry.name] = entry
  catalog.bytes = catalog.bytes + #raw + entry.bytes
  return true
end

local function applyCachePolicy(catalog, result, response, receivedAt, modern)
  local ttl = result.ttlMs
  if type(ttl) ~= "number" then ttl = modern and 0 or 300000 end
  ttl = math.max(0, ttl)
  local scope = type(result.cacheScope) == "string" and result.cacheScope:lower():gsub("_", "-")
  if not modern or result.cacheScope ~= "public" then catalog.cacheScope = "private" end
  if scope == "no-store" or (response.vary and response.vary:match("^%s*%*%s*$")) then catalog.noStore = true end
  for directive in (response.cacheControl or ""):lower():gmatch("[^,]+") do
    local name = directive:match("^%s*([%w%-]+)")
    if name == "no-store" then catalog.noStore = true
    elseif name == "private" then catalog.cacheScope = "private"
    elseif name == "no-cache" then ttl = 0
    elseif name == "max-age" then
      local seconds = tonumber(directive:match('^%s*max%-age%s*=%s*"?(%d+)"?%s*$'))
      if seconds then ttl = math.min(ttl, 1000 * math.max(0, seconds - (tonumber(response.age) or 0))) end
    end
  end
  catalog.expiresAt = math.min(catalog.expiresAt, receivedAt + ttl)
end

function M.addPage(catalog, response, info, receivedAt, modern, seen)
  local page = response.result
  if not Json.isObject(page) or not Json.isArray(page.tools)
      or (page.resultType ~= nil and page.resultType ~= "complete") then return nil, "MCP_BAD_RESPONSE" end
  for _, tool in ipairs(page.tools) do
    if not addTool(catalog, tool, modern, seen) then catalog.rejected = catalog.rejected + 1 end
  end
  applyCachePolicy(catalog, page, info or {}, receivedAt, modern)
  local cursor = page.nextCursor
  if cursor == Json.null then return nil end
  if cursor ~= nil and (type(cursor) ~= "string" or #cursor > 4096) then return nil, "MCP_INVALID_CURSOR" end
  return cursor
end

function M.tools(catalog)
  local tools = {}
  for _, entry in ipairs(catalog.entries) do tools[#tools + 1] = Json.toLua(entry.tool) end
  return tools
end

return M
