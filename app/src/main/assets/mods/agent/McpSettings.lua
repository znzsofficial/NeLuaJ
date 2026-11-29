--- Outbound MCP configuration and project policy. The client serializes access
--- with its metadata lock and owns everything attached to a server reference.
local Protocol = require("mods.agent.MCPProtocol")
local Json = require("mods.agent.McpJson")
local M = {}

local DEFAULT_SERVERS = {
  { name = "context7", url = "https://mcp.context7.com/mcp", headers = {} },
  { name = "deepwiki", url = "https://mcp.deepwiki.com/mcp", headers = {} },
}

function M.new()
  return {
    rows = {}, byId = {}, revision = 0, visibility = {}, idSerial = 0,
    serversPreference = { key = "ai_mcp_servers" },
    visibilityPreference = { key = "ai_mcp_project_visibility" },
  }
end

local function readChange(context, preference)
  local ok, raw = pcall(function() return context.getSharedData(preference.key, "") end)
  if not ok or type(raw) ~= "string" then raw = nil end
  local rejected = preference.rejected
  if raw ~= nil and rejected then
    if rejected[raw] then
      for value in pairs(rejected) do
        if value ~= raw then rejected[value] = nil end
      end
      return false
    end
    preference.rejected = nil
  end
  if preference.loaded and preference.raw == raw then return false end
  preference.raw, preference.loaded = raw, true
  return true, raw
end

local function persist(context, preference, value)
  local ok, raw = pcall(function() return json.encode(value) end)
  if not ok or type(raw) ~= "string" then return false end
  if context then
    local saved, result = pcall(function() return context.setSharedData(preference.key, raw) end)
    if not saved or result == false then
      -- Android commit can fail after publishing to memory. A reread of that
      -- value must not apply it as an external change before a successful save.
      if raw ~= preference.raw then
        preference.rejected = preference.rejected or {}
        preference.rejected[raw] = true
      end
      return false
    end
  end
  preference.raw, preference.loaded, preference.rejected = raw, true, nil
  return true
end

function M.projectKey(path)
  if type(path) ~= "string" or path == "" or path:find("%z") then return "" end
  return path:match("^/+$") and "/" or (path:gsub("/+$", ""))
end

function M.copyServer(server)
  local copy = {}
  for key, value in pairs(server) do
    if key ~= "sessionId" then copy[key] = type(value) == "table" and Json.toLua(value) or value end
  end
  if copy.headers == nil then copy.headers = {} end
  return copy
end

local function fingerprint(server)
  return Protocol.pack(server.name, Protocol.serverKey(server), server.protocolVersion,
    server.cacheScope, M.projectKey(server.projectPath), server.enabled == false and "disabled" or "enabled")
end

local function newId(settings)
  local ok, value = pcall(function() return luajava.bindClass("java.util.UUID").randomUUID() end)
  if ok and value then return "mcp_" .. tostring(value) end
  settings.idSerial = settings.idSerial + 1
  return "mcp_" .. os.time() .. "_" .. settings.idSerial
end

local function numberedServers(settings, list)
  local out, reserved, used = {}, {}, {}
  local migrated = false
  for _, server in ipairs(list) do
    if type(server) == "table" then
      local copy = M.copyServer(server)
      if type(copy.id) == "string" and copy.id ~= "" then reserved[copy.id] = true end
      out[#out + 1] = copy
    end
  end
  for _, server in ipairs(out) do
    if type(server.id) ~= "string" or server.id == "" or used[server.id] then
      local signature, match, count = fingerprint(server), nil, 0
      for id, reference in pairs(settings.byId) do
        if not reserved[id] and not used[id] and reference.signature == signature then
          match, count = id, count + 1
        end
      end
      if count == 1 then server.id = match
      else
        repeat server.id = newId(settings) until not reserved[server.id] and not used[server.id] and not settings.byId[server.id]
      end
      migrated = true
    end
    used[server.id] = true
  end
  return out, migrated
end

local function replaceServers(settings, list)
  local rows, byId = {}, {}
  for index, server in ipairs(list) do
    local id, signature = server.id, fingerprint(server)
    local reference = settings.byId[id]
    if not reference or reference.signature ~= signature then
      reference = { id = id, server = server, signature = signature, project = M.projectKey(server.projectPath) }
    end
    rows[index], byId[id] = { server = server, reference = reference }, reference
  end
  settings.rows, settings.byId, settings.revision = rows, byId, settings.revision + 1
end

function M.findReference(settings, server)
  local kind = type(server)
  if kind ~= "table" and kind ~= "string" then return nil end
  local signature = kind == "table" and fingerprint(server)
  local found, position
  for index, row in ipairs(settings.rows) do
    local reference = row.reference
    if (kind == "string" and server == reference.server.name)
        or (signature == reference.signature and (not server.id or server.id == reference.id)) then
      if found then return nil end
      found, position = reference, index
    end
  end
  return found, position
end

function M.getServers(settings)
  local out = {}
  for index, row in ipairs(settings.rows) do out[index] = M.copyServer(row.server) end
  return out
end

function M.getDefaultServers()
  local out = {}
  for index, server in ipairs(DEFAULT_SERVERS) do out[index] = M.copyServer(server) end
  return out
end

function M.setServers(settings, context, list)
  local normalized = numberedServers(settings, list or {})
  if not persist(context, settings.serversPreference, normalized) then return nil, "MCP_PERSIST_FAILED" end
  replaceServers(settings, normalized)
  return true
end

function M.validateServer(server, validateUrl)
  if type(server) ~= "table" or type(server.url) ~= "string" or server.url == "" then
    return nil, "MCP_INVALID_SERVER"
  end
  local headers, seen = server.headers or {}, {}
  if not Json.isObject(headers) then return nil, "MCP_INVALID_SERVER" end
  for name, value in pairs(headers) do
    if type(name) ~= "string" or not name:match("^[!#$%%&'*+.^_`|~A-Za-z0-9%-]+$") or seen[name:lower()]
        or (type(value) ~= "string" and type(value) ~= "number" and type(value) ~= "boolean") then
      return nil, "MCP_INVALID_SERVER"
    end
    seen[name:lower()] = true
  end
  local ok, reason = pcall(validateUrl, server.url, next(headers) ~= nil)
  if not ok or (reason and reason ~= "") then return nil, "MCP_INVALID_SERVER" end
  return true
end

local function decodeVisibility(raw)
  if raw == "" then return {} end
  local rules = Json.decode(raw, 2 * 1024 * 1024)
  if not Json.isObject(rules) then return nil end
  for _, project in pairs(rules) do
    if not Json.isObject(project) then return nil end
    for _, policy in pairs(project) do
      if not Json.isObject(policy) or type(policy.enabled) ~= "boolean" or not Json.isObject(policy.disabledTools) then
        return nil
      end
      for _, disabled in pairs(policy.disabledTools) do
        if type(disabled) ~= "boolean" then return nil end
      end
    end
  end
  return rules
end

function M.reload(settings, context)
  local changed, raw = readChange(context, settings.serversPreference)
  if changed then
    local list = raw == "" and DEFAULT_SERVERS or Json.decode(raw, 1024 * 1024)
    local normalized, migrated = numberedServers(settings, type(list) == "table" and list or {})
    if raw and (raw == "" or migrated) and not persist(context, settings.serversPreference, normalized) then
      -- Without durable IDs, the newly read list cannot own project rules.
      normalized = {}
    end
    replaceServers(settings, normalized)
  end
  changed, raw = readChange(context, settings.visibilityPreference)
  if changed then settings.visibility = decodeVisibility(raw) end
  return true
end

local function ruleFor(visibility, reference, project)
  local rules = visibility and visibility[project]
  return type(rules) == "table" and rules[reference.id] or nil
end

function M.allowed(visibility, reference, project, tool)
  if not reference then return true end
  if not visibility or reference.server.enabled == false
      or (reference.project ~= "" and reference.project ~= project) then return false end
  local rule = ruleFor(visibility, reference, project)
  return not rule or (rule.enabled ~= false and not (tool and rule.disabledTools[tool] == true))
end

function M.disabledTools(visibility, reference, project)
  local rule = ruleFor(visibility, reference, project)
  return Json.toLua(rule and rule.disabledTools or {})
end

function M.policyChanged(previous, visibility, reference, project)
  if (previous == nil) ~= (visibility == nil) then return true end
  local old, new = ruleFor(previous, reference, project), ruleFor(visibility, reference, project)
  if (not old or old.enabled) ~= (not new or new.enabled) then return true end
  local oldTools, newTools = old and old.disabledTools or {}, new and new.disabledTools or {}
  for tool, disabled in pairs(oldTools) do
    if disabled == true and newTools[tool] ~= true then return true end
  end
  for tool, disabled in pairs(newTools) do
    if disabled == true and oldTools[tool] ~= true then return true end
  end
  return false
end

function M.setProjectVisibility(settings, context, projectPath, server, enabled, disabledTools)
  local project = M.projectKey(projectPath)
  if project == "" then return nil, "MCP_PROJECT_REQUIRED" end
  if type(enabled) ~= "boolean" or (disabledTools ~= nil and type(disabledTools) ~= "table") then
    return nil, "MCP_INVALID_ARGUMENTS"
  end
  local reference = M.findReference(settings, server)
  if not reference then return nil, "MCP_SERVER_NOT_CONFIGURED" end
  if not settings.visibility then return nil, "MCP_PERSIST_FAILED" end
  local rules, disabled = Json.toLua(settings.visibility), {}
  for tool, off in pairs(disabledTools or {}) do
    if type(tool) == "string" and off == true then disabled[tool] = true end
  end
  rules[project] = rules[project] or {}
  rules[project][reference.id] = { enabled = enabled, disabledTools = disabled }
  if not persist(context, settings.visibilityPreference, rules) then return nil, "MCP_PERSIST_FAILED" end
  settings.visibility = rules
  return true
end

--- Keep source rules and merge restrictions at the destination so partial
--- renames stay safe to retry.
function M.reassociateProjectVisibility(settings, context, source, target)
  local visibility = settings.visibility
  if not visibility then return nil, "mcp_visibility_unavailable" end
  local rules
  local prefix = source .. "/"
  for path, entry in pairs(visibility) do
    if (path == source or path:sub(1, #prefix) == prefix) and next(entry) then
      rules = rules or Json.toLua(visibility)
      local destination = target .. path:sub(#source + 1)
      rules[destination] = rules[destination] or {}
      for id, policy in pairs(entry) do
        local existing = rules[destination][id]
        if not existing then
          rules[destination][id] = Json.toLua(policy)
        else
          existing.enabled = existing.enabled and policy.enabled
          for tool, disabled in pairs(policy.disabledTools) do
            if disabled then existing.disabledTools[tool] = true end
          end
        end
      end
    end
  end
  if rules then
    -- Commit even if the merged rules match: the rename journal needs them on disk.
    if not context or not persist(context, settings.visibilityPreference, rules) then
      return nil, "mcp_visibility_write_failed"
    end
    settings.visibility = rules
  end
  return true
end

return M
