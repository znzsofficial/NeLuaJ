--- Owns outbound connections, admitted tool catalogs, and in-flight requests.
--- Each configured connection belongs to a settings reference and a project.
local Protocol = require("mods.agent.MCPProtocol")
local Json = require("mods.agent.McpJson")
local Catalog = require("mods.agent.McpCatalog")
local Connection = require("mods.agent.McpConnection")
local Settings = require("mods.agent.McpSettings")
local HttpTransport = require("mods.agent.McpHttpTransport")
local SseTransport = require("mods.agent.McpSseTransport")
local Runtime = require("mods.agent.TaskRuntime")
local M = { _serverState = {}, _initCache = {}, _toolCalls = {} }
local unpackArgs = table.unpack or unpack
local projectKey, copyServer = Settings.projectKey, Settings.copyServer

local TIMEOUT_MS, RETRY_MS = 15000, 2000
local SNAPSHOT_WAIT_MS, LIVE_ROUTE_MS = 500, 5 * 60 * 1000
local McpHttpClient = luajava.bindClass("com.nekolaska.mcp.McpHttpClient")
local metadataLock = luajava.bindClass("java.util.concurrent.locks.ReentrantLock")()
local http = McpHttpClient()

local settings = Settings.new()
local definitions = {} -- Runtime state keyed by the current settings references.
local retired = false
local bindings = setmetatable({}, { __mode = "k" })
local snapshotKeys = setmetatable({}, { __mode = "k" })
local setup, settle, fetchSync, cancelGroup

local function locked(work, ...)
  metadataLock.lock()
  local ok, a, b, c, d = pcall(work, ...)
  metadataLock.unlock()
  if not ok then error(a, 0) end
  return a, b, c, d
end

local function now()
  local ok, millis = pcall(Runtime.clockMillis)
  return ok and tonumber(millis) or os.time() * 1000
end

local function timer(callback, delay)
  local ok, stop = pcall(Runtime.scheduleTimeout, delay or TIMEOUT_MS, callback)
  return ok and stop or nil
end

local function deliver(callback, ...)
  if not callback then return end
  local args = { n = select("#", ...), ... }
  local function invoke() if not retired then pcall(callback, unpackArgs(args, 1, args.n)) end end
  if not pcall(Runtime.postToOwner, invoke) then invoke() end
end

local function allowed(definition, project, tool)
  return not retired and Settings.allowed(settings.visibility, definition and definition.reference, project, tool)
end

local function newCleanup() return { operations = {}, connections = {}, sessions = {} } end

local function closeStream(stream)
  if not pcall(function() http.closeSse(stream) end) then pcall(function() stream.close() end) end
end

local function markCancelled(op, code, cleanup)
  if op.finished or op.cancelReason then return end
  op.cancelReason = code
  cleanup.operations[#cleanup.operations + 1] = op
end

local function dropChannel(state, cleanup, deleteSession)
  if state.sseConnection then cleanup.connections[#cleanup.connections + 1] = state.sseConnection end
  local channel = state.channel
  if deleteSession and channel and channel.sessionId then
    cleanup.sessions[#cleanup.sessions + 1] = { server = state.server, channel = channel }
  end
  state.streamEpoch = (state.streamEpoch or 0) + 1
  state.channel, state.sseConnection, state.mode, state.toolsListRevision = nil, nil, nil, nil
  if state.directKey then M._initCache[state.directKey] = nil end
end

local function clean(cleanup)
  if not cleanup then return end
  for _, op in ipairs(cleanup.operations) do cancelGroup(op) end
  for _, op in ipairs(cleanup.operations) do settle(op, op.cancelReason, cleanup.silent) end
  for _, sse in ipairs(cleanup.connections) do closeStream(sse) end
  for _, session in ipairs(cleanup.sessions) do
    local headers = Protocol.requestHeaders(session.server, "application/json, text/event-stream")
    headers["Mcp-Session-Id"] = session.channel.sessionId
    headers["MCP-Protocol-Version"] = session.channel.protocol
    pcall(function() http.deleteSession(session.server.url, headers) end)
  end
end

local function applyServers(cleanup)
  local nextDefinitions = {}
  for _, row in ipairs(settings.rows) do
    local reference = row.reference
    local def = definitions[reference]
    if not def then
      local server = reference.server
      def = { reference = reference, states = {}, active = true, authEpoch = 0 }
      def.mayShare = server.cacheScope == "public" and reference.project == "" and Json.isObject(server.headers)
        and next(server.headers) == nil
        and type(server.url) == "string" and not server.url:find("?", 1, true)
    end
    nextDefinitions[reference] = def
  end
  for reference, old in pairs(definitions) do
    if not nextDefinitions[reference] then
      old.active, old.publicCatalog = false, nil
      for _, state in pairs(old.states) do
        state.catalog = nil
        for op in pairs(state.operations) do markCancelled(op, "MCP_CONFIG_CHANGED", cleanup) end
        dropChannel(state, cleanup, true)
      end
    end
  end
  definitions = nextDefinitions
end

local function applyVisibility(previous, cleanup)
  for reference, def in pairs(definitions) do
    for _, state in pairs(def.states) do
      if Settings.policyChanged(previous, settings.visibility, reference, state.project) then
        state.aclRevision = (state.aclRevision or 0) + 1
      end
      for op in pairs(state.operations) do
        if not allowed(def, state.project, op.tool) then markCancelled(op, "MCP_DISABLED", cleanup) end
      end
    end
  end
end

local function updateSettings(update, ...)
  local previousRows, previousVisibility = settings.rows, settings.visibility
  local ok, err = update(settings, ...)
  if not ok then return nil, err end
  local cleanup
  if settings.rows ~= previousRows then
    cleanup = newCleanup()
    applyServers(cleanup)
  end
  if settings.visibility ~= previousVisibility then
    cleanup = cleanup or newCleanup()
    applyVisibility(previousVisibility, cleanup)
  end
  return true, cleanup
end

setup = function()
  local context = this
  if context == nil then return end
  local _, cleanup = locked(function()
    if not retired then return updateSettings(Settings.reload, context) end
  end)
  clean(cleanup)
end

local function saveSettings(update, ...)
  local context = this
  local ok, cleanup = locked(updateSettings, update, context, ...)
  if not ok then return nil, cleanup end
  clean(cleanup)
  return true
end

function M.getServers()
  setup()
  return locked(Settings.getServers, settings)
end

M.getDefaultServers = Settings.getDefaultServers

function M.setServers(list)
  setup()
  return saveSettings(Settings.setServers, list)
end

local function findDefinition(server)
  local reference = Settings.findReference(settings, server)
  return reference and definitions[reference]
end

local function stateFor(def, project, create)
  local state = def.states[project]
  if not state and create then
    state = { definition = def, project = project, server = def.reference.server, operations = {} }
    def.states[project] = state
  end
  return state
end

local function directKey(server, project)
  local key = Protocol.serverKey(server)
  return project == "" and key or Protocol.pack(key, project)
end

local function selectState(server, project, direct)
  if retired then return nil end
  local def = findDefinition(server)
  if def then return stateFor(def, project, true) end
  -- Keep the explicit low-level API for callers supplying an ad hoc server.
  -- A configured ID can never use this path after a config change.
  if not direct or type(server) ~= "table" or server.id then return nil end
  local key = directKey(server, project)
  local state = M._serverState[key] or {}
  state.server, state.directKey = state.server or copyServer(server), key
  state.project, state.operations = project, state.operations or {}
  M._serverState[key] = state
  return state
end

function M.validateServer(server)
  return Settings.validateServer(server, function(url, hasHeaders) return http.validateServerUrl(url, hasHeaders) end)
end

local function fresh(catalog, time) return catalog and time < catalog.expiresAt end

local function invalidateCatalog(state)
  local def = state.definition
  if def and def.publicCatalog == state.catalog then def.publicCatalog = nil end
  state.catalog = nil
  state.catalogRevision = (state.catalogRevision or 0) + 1
end

local function observeToolChanges(state)
  local revision = SseTransport.toolListRevision(state.channel)
  if revision ~= nil then
    if state.toolsListRevision ~= nil and state.toolsListRevision ~= revision then
      invalidateCatalog(state)
      state.retryAt = nil
    end
    state.toolsListRevision = revision
  end
  return revision
end

local function visibleCatalog(def, project, time)
  if def.authError then return nil end
  local state = stateFor(def, project)
  if state then observeToolChanges(state) end
  if state and fresh(state.catalog, time) then return state.catalog end
  if fresh(def.publicCatalog, time) then return def.publicCatalog end
end

local function statusOf(state, def, project, time)
  if state and not def then observeToolChanges(state) end
  local catalog = def and visibleCatalog(def, project, time) or (not def and state and fresh(state.catalog, time) and state.catalog)
  local auth = (def and def.authError) or (state and state.authError)
  local lastCatalog = not auth and (catalog or (state and state.catalog))
  local status, errorCode = "idle", auth or (state and state.errorCode)
  if not allowed(def, project) then status, errorCode = "disabled", "MCP_DISABLED"
  elseif auth then status = "unauthorized"
  elseif state and state.refresh then status = "refreshing"
  elseif catalog then status = "ready"
  elseif state and state.lastCatalogAt then status = "stale"
  elseif errorCode then status = "error" end
  local channel = state and state.channel
  local version = channel and channel.protocol or (lastCatalog and lastCatalog.protocol) or (state and state.lastProtocol)
  local completedAt = not auth and status ~= "disabled"
    and ((lastCatalog and lastCatalog.completedAt) or (state and state.lastCatalogAt))
  return {
    state = status, protocol = version or "",
    transport = (channel and (channel.mode == "legacy_sse" and "legacy_sse" or "streamable_http"))
      or (lastCatalog and lastCatalog.transport) or (state and state.lastTransport) or "",
    toolCount = completedAt and ((lastCatalog and #lastCatalog.entries) or state.lastToolCount) or 0,
    ageSeconds = completedAt and math.max(0, math.floor((time - completedAt) / 1000)) or -1,
    phase = (state and state.phase) or "idle", errorCode = errorCode,
    rejectedTools = completedAt and ((lastCatalog and lastCatalog.rejected) or state.lastRejectedTools) or 0,
  }
end

function M.getServerStatus(server, projectPath)
  setup()
  local project, time = projectKey(projectPath), now()
  return locked(function()
    local def = findDefinition(server)
    if def then return statusOf(stateFor(def, project), def, project, time) end
    local state
    if type(server) == "table" and not server.id then
      state = M._serverState[directKey(server, project)]
    end
    return statusOf(state, nil, project, time)
  end)
end

function M.getProjectVisibility(projectPath, server)
  setup()
  local project, time = projectKey(projectPath), now()
  return locked(function()
    local def = findDefinition(server)
    if not def then return { enabled = false, disabledTools = {}, tools = {} } end
    local reference = def.reference
    local catalog = (reference.project == "" or reference.project == project) and visibleCatalog(def, project, time)
    local tools = {}
    for _, entry in ipairs(catalog and catalog.entries or {}) do tools[#tools + 1] = entry.name end
    local disabled = Settings.disabledTools(settings.visibility, reference, project)
    return { enabled = allowed(def, project), disabledTools = disabled, tools = tools }
  end)
end

function M.setProjectVisibility(projectPath, server, enabled, disabledTools)
  setup()
  return saveSettings(Settings.setProjectVisibility, projectPath, server, enabled, disabledTools)
end

--- Publish destination restrictions before the directory move.
function M.reassociateProjectVisibility(oldPath, newPath)
  local source, target = projectKey(oldPath), projectKey(newPath)
  if source == "" or target == "" then return false, "mcp_visibility_invalid_project" end
  if source == target then return true end
  setup()
  local ok, err = saveSettings(Settings.reassociateProjectVisibility, source, target)
  if not ok then return false, err end
  return true
end

local function nextRequestId()
  return locked(function()
    M._nextRequestId = (M._nextRequestId or 0) % 2147483647 + 1
    return M._nextRequestId
  end)
end

local requestHttp = HttpTransport.create(http, Protocol, nextRequestId, now)
local requestSse = SseTransport.create(http, Protocol, nextRequestId, now)

local function register(state, kind, group, tool)
  local op = { state = state, kind = kind, group = group or http.newRequestGroup(), ownedGroup = not group, tool = tool,
    authEpoch = state.definition and state.definition.authEpoch or state.authEpoch or 0 }
  state.operations[op] = true
  return op
end

local function opError(op)
  if retired then return "MCP_CANCELLED" end
  if op.cancelReason then return op.cancelReason end
  if op.group.isCancelled() then return "MCP_CANCELLED" end
  local state, def = op.state, op.state.definition
  if def and not def.active then return "MCP_CONFIG_CHANGED" end
  if state.directKey and M._serverState[state.directKey] ~= state then return "MCP_CONFIG_CHANGED" end
  if op.authEpoch ~= (def and def.authEpoch or state.authEpoch or 0) then
    return (def and def.authError) or state.authError or "MCP_CONFIG_CHANGED"
  end
  if not allowed(def, state.project, op.tool) then return "MCP_DISABLED" end
  if op.tool then return (def and def.authError) or state.authError end
end

local function check(op)
  setup()
  local reason = locked(opError, op)
  return not reason, reason
end

cancelGroup = function(op)
  local first = locked(function()
    if op.cancelIssued then return false end
    op.cancelIssued = true
    return true
  end)
  if first then pcall(function() op.group.cancel() end) end
end

local function closeGroup(op, cancel)
  if cancel then cancelGroup(op) end
  if op.ownedGroup then pcall(function() http.releaseRequestGroup(op.group) end) end
end

local function latch()
  local ok, value = pcall(function() return luajava.bindClass("java.util.concurrent.CountDownLatch")(1) end)
  return ok and value or nil
end

local function await(flight, group)
  local deadline = now() + TIMEOUT_MS
  for _ = 1, TIMEOUT_MS / 25 do
    if group and group.isCancelled() then return nil, "MCP_CANCELLED" end
    local finished, result, err = locked(function() return flight.finished, flight.result, flight.errorCode end)
    if finished then return result, err end
    if not flight.latch or now() >= deadline then break end
    local ok = pcall(function()
      flight.latch.await(25, luajava.bindClass("java.util.concurrent.TimeUnit").MILLISECONDS)
    end)
    if not ok then break end
  end
  return nil, "MCP_TIMEOUT"
end

local function denyAuthorization(op, code)
  local cleanup = locked(function()
    if opError(op) then return end
    local changes = newCleanup()
    local state, def = op.state, op.state.definition
    local owner = def or state
    owner.authEpoch, owner.authError = op.authEpoch + 1, code
    op.authEpoch = owner.authEpoch
    for _, sibling in pairs(def and def.states or { state }) do
      invalidateCatalog(sibling)
      sibling.errorCode = code
      for other in pairs(sibling.operations) do
        if other ~= op then markCancelled(other, code, changes) end
      end
      dropChannel(sibling, changes)
    end
    return changes
  end)
  clean(cleanup)
end

local function send(op, channel, method, params, id, headers, rawArguments, authorize)
  local function current(beforePost)
    local ok, err = check(op)
    if not ok then return nil, err end
    if beforePost and authorize and not authorize() then return nil, "MCP_TOOL_NOT_ALLOWED" end
    return true
  end
  local request = channel.mode == "legacy_sse" and requestSse or requestHttp
  local response, err, info = request(op.state.server, channel, method, params, id, headers, op.group, current, rawArguments)
  if err == "MCP_UNAUTHORIZED" or err == "MCP_FORBIDDEN" then
    denyAuthorization(op, err)
  elseif err == "MCP_SESSION_EXPIRED" or err == "MCP_SSE_DISCONNECTED" or (info and info.connectionLost) then
    local cleanup = locked(function()
      local state = op.state
      if state.channel ~= channel or opError(op) then return end
      local changes = newCleanup()
      invalidateCatalog(state)
      dropChannel(state, changes)
      return changes
    end)
    clean(cleanup)
  end
  if response and response ~= true and response.error then
    local code = response.error.code
    info = info or {}
    info.rpcError = response.error
    if code == -32020 and info.httpStatus == 400 and channel.mode == "modern" then err = "MCP_HEADER_MISMATCH"
    elseif code == -32022 then err = "MCP_UNSUPPORTED_PROTOCOL"
    elseif code == -32602 then err = "MCP_INVALID_PARAMS"
    else err = "MCP_RPC_ERROR" end
    return nil, err, info
  end
  if method ~= "tools/call" and err == "MCP_EXECUTION_UNKNOWN" then err = "MCP_TIMEOUT" end
  return response, err, info
end

local function openSse(op)
  local ok, err = check(op)
  if not ok then return nil, err end
  local state = op.state
  local epoch = locked(function() return state.streamEpoch end)
  local open, stream = pcall(function()
    return http.openSse(state.server.url, Protocol.requestHeaders(state.server, "text/event-stream"), op.group)
  end)
  if not open or not stream then return nil, "MCP_SSE_DISCONNECTED" end
  local adopted = locked(function()
    if state.streamEpoch ~= epoch or not state.initializing or state.initializing.owner ~= op
        or opError(op) then return false end
    state.sseConnection, state.mode = stream, "legacy_sse"
    return true
  end)
  if not adopted then
    closeStream(stream)
    return nil, "MCP_CONFIG_CHANGED"
  end
  return stream
end

local function negotiate(op, mode, sse, preferred)
  local function request(channel, method, params, id) return send(op, channel, method, params, id) end
  local server = op.state.server
  locked(function() op.state.phase = "validate" end)
  local valid, invalid = M.validateServer(server)
  if not valid then return nil, invalid end
  locked(function() op.state.phase = "initialize" end)
  if mode == "probe" or (mode ~= "legacy" and not sse and not Protocol.usesLegacySession(server.protocolVersion)) then
    local channel, page, info, err, legacy, fallback = Connection.probe(request)
    if channel then return channel, nil, page, info end
    if mode == "probe" then return nil, err, nil, { legacy = legacy, isModern = not fallback } end
    if not fallback then return nil, err end
    preferred = legacy or preferred
  end
  local channel, err, fallback = Connection.initialize(request, preferred, sse)
  if channel or not fallback or sse then return channel, err end
  local stream, openErr = openSse(op)
  if not stream then return nil, openErr end
  return Connection.initialize(request, preferred, stream)
end

local function finishInit(op, claim, channel, err)
  local stop, cleanup
  local result, code = locked(function()
    local state = op.state
    if claim.finished then return claim.result, claim.errorCode end
    err = opError(op) or err
    if err then channel = nil end
    if state.initializing == claim then
      state.initializing = nil
      if channel then
        state.channel, state.mode = channel, channel.mode
        state.lastProtocol = channel.protocol
        state.lastTransport = channel.mode == "legacy_sse" and "legacy_sse" or "streamable_http"
        if state.directKey then M._initCache[state.directKey] = channel.protocol end
      elseif not state.channel and state.sseConnection and (err == "MCP_TIMEOUT" or err == "MCP_SSE_DISCONNECTED") then
        -- No handshake ever owned this stream. Retrying should open a new
        -- connection, unlike cancellation of a single waiting caller.
        cleanup = newCleanup()
        dropChannel(state, cleanup)
      end
    end
    claim.finished, claim.result, claim.errorCode = true, channel, err
    stop = claim.stopTimer
    if claim.latch then claim.latch.countDown() end
    return channel, err
  end)
  if stop then pcall(stop) end
  clean(cleanup)
  return result, code
end

local function ensure(op, mode, retriedOwner)
  local state = op.state
  local ready, claim, owner, err = locked(function()
    local reason = opError(op)
    if reason then return nil, nil, false, reason end
    if mode ~= "legacy" then
      if state.channel and (mode ~= "probe" or state.channel.mode == "modern") then return state.channel end
      local version = state.directKey and M._initCache[state.directKey]
      if version and (mode ~= "probe" or Protocol.isModernProtocol(version)) then
        state.channel = { protocol = version, mode = state.mode or "modern", sseConnection = state.sseConnection }
        return state.channel
      end
    end
    -- The in-flight claim is scoped to this state. No mutex is held across
    -- network I/O; contenders wait on its cancellation-aware bounded latch.
    if state.initializing then return nil, state.initializing, false end
    state.initializing = { owner = op, latch = latch() }
    state.phase = "initialize"
    return nil, state.initializing, true
  end)
  if ready or err then return ready, err end
  if not owner then
    local channel, failure = await(claim, op.group)
    if failure == "MCP_CANCELLED" and not retriedOwner and not locked(opError, op) then
      return ensure(op, mode, true)
    end
    return channel, failure
  end
  local stop = timer(function() settle(op, "MCP_TIMEOUT") end)
  local registered = locked(function()
    if claim.finished then return false end
    claim.stopTimer = stop
    return true
  end)
  if not registered and stop then pcall(stop) end
  local sse, preferred = locked(function()
    return state.sseConnection, state.lastProtocol or state.server.protocolVersion
  end)
  if sse and SseTransport.connectionError(sse) == "MCP_SSE_DISCONNECTED" then
    local cleanup = locked(function()
      local changes = newCleanup()
      if state.sseConnection == sse then dropChannel(state, changes) end
      return changes
    end)
    clean(cleanup)
    sse = nil
  end
  local ok, channel, failure, page, info = pcall(negotiate, op, mode, sse, preferred)
  channel, failure = finishInit(op, claim, ok and channel or nil, ok and failure or (not ok and "MCP_INTERNAL_ERROR" or nil))
  return channel, failure, page, info
end

local function runSync(state, kind, group, work)
  if not state then return nil, "MCP_SERVER_NOT_CONFIGURED" end
  local op = locked(register, state, kind, group)
  local ok, result, err = pcall(work, op)
  locked(function() op.finished = true; state.operations[op] = nil end)
  closeGroup(op)
  if not ok then return nil, "MCP_INTERNAL_ERROR" end
  return result, err
end

function M.ensureInitialized(server, group)
  setup()
  local state = locked(selectState, server, "", true)
  return runSync(state, "init", group, function(op)
    local channel, err = ensure(op)
    return channel and true or nil, err
  end)
end

function M.initialize(server, group)
  setup()
  local state = locked(selectState, server, "", true)
  return runSync(state, "init", group, function(op)
    local channel, err = ensure(op, "legacy")
    return channel and channel.protocol, err
  end)
end

function M.probeModern(server, group)
  setup()
  local state = locked(selectState, server, "", true)
  local result, err = runSync(state, "init", group, function(op)
    local channel, failure, _, info = ensure(op, "probe")
    return { modern = channel and channel.mode == "modern", error = failure, info = info }
  end)
  if result and result.modern then return true end
  local info = result and result.info
  return nil, { message = err or (result and result.error) or "MCP_UNSUPPORTED_PROTOCOL",
    isModern = info and info.isModern }, info and info.legacy
end

-- Discovery and publication -------------------------------------------------

local function readCatalog(op)
  local used, retriedCursor, retriedConnection, retriedNotification = 0, false, false, false
  while used < Catalog.MAX_PAGES do
    local channel, err, response, info = ensure(op)
    if not channel then return nil, err end
    local catalog, seenTools, seenCursors = Catalog.new(), {}, {}
    local revision = locked(observeToolChanges, op.state)
    local cursor
    while used < Catalog.MAX_PAGES do
      used = used + 1
      locked(function() op.state.phase = "tools_list" end)
      if not response then
        response, err, info = send(op, channel, "tools/list", cursor and { cursor = cursor } or {})
      end
      if not response then
        if cursor and err == "MCP_INVALID_PARAMS" then
          locked(function() invalidateCatalog(op.state) end)
          if retriedCursor then return nil, "MCP_INVALID_CURSOR" end
          retriedCursor = true
        elseif not retriedConnection and (err == "MCP_SESSION_EXPIRED" or err == "MCP_SSE_DISCONNECTED") then
          retriedConnection = true
        else
          return nil, err or "MCP_BAD_RESPONSE"
        end
        break
      end
      if locked(observeToolChanges, op.state) ~= revision then
        if retriedNotification then return nil, "MCP_CATALOG_CHANGED" end
        retriedNotification = true
        break
      end
      local receivedAt = info and info.receivedAt or now()
      local nextCursor, failure = Catalog.addPage(catalog, response, info, receivedAt, channel.mode == "modern", seenTools)
      if failure or (nextCursor and seenCursors[nextCursor]) then return nil, failure or "MCP_INVALID_CURSOR" end
      if not nextCursor then
        catalog.completedAt, catalog.protocol, catalog.channel = now(), channel.protocol, channel
        catalog.toolsListRevision = revision
        catalog.transport = channel.mode == "legacy_sse" and "legacy_sse" or "streamable_http"
        return catalog
      end
      seenCursors[nextCursor] = true
      cursor, response = nextCursor, nil
    end
  end
  return nil, "MCP_PAGE_LIMIT"
end

local function finishRefresh(op, catalog, code)
  local state, time = op.state, now()
  local waiters, status, job, stop = locked(function()
    if op.finished then return end
    code = opError(op) or code
    if catalog then
      if state.channel ~= catalog.channel then code = code or "MCP_SESSION_EXPIRED"
      elseif observeToolChanges(state) ~= catalog.toolsListRevision then code = code or "MCP_CATALOG_CHANGED" end
    end
    if code then catalog = nil end
    op.finished, op.result, op.errorCode = true, catalog, code
    state.operations[op] = nil
    if state.refresh == op then
      state.refresh = nil
      state.errorCode = code
      state.refreshError = code
      state.retryAt = nil
      local def = state.definition
      if catalog then
        local retained = not catalog.noStore and fresh(catalog, time) and catalog or nil
        -- The channel is only a publication guard, not part of the catalog.
        catalog.channel = nil
        state.catalogRevision = (state.catalogRevision or 0) + 1
        catalog.revision, catalog.authEpoch = state.catalogRevision, op.authEpoch
        catalog.transient = retained == nil
        state.catalog = retained
        state.lastCatalogAt, state.lastToolCount, state.lastRejectedTools = catalog.completedAt, #catalog.entries, catalog.rejected
        state.transientListMs = catalog.transient and math.max(0, time - op.startedAt) or nil
        state.transientAuthEpoch = catalog.transient and op.authEpoch or nil
        if def then
          def.authError = nil
          def.publicCatalog = def.mayShare and catalog.cacheScope == "public" and retained or nil
        else state.authError = nil end
        if not retained then state.retryAt = time + RETRY_MS end
      elseif code ~= "MCP_CANCELLED" and code ~= "MCP_CONFIG_CHANGED" and code ~= "MCP_DISABLED" then
        state.retryAt = time + RETRY_MS
      end
    end
    if op.latch then op.latch.countDown() end
    local nextStatus = statusOf(state, state.definition, state.project, time)
    if catalog and not state.catalog then
      -- This is the just-completed discovery result, even when it is not cacheable.
      nextStatus.state, nextStatus.toolCount, nextStatus.ageSeconds = "ready", #catalog.entries, 0
      nextStatus.rejectedTools = catalog.rejected
    end
    local callbacks = op.waiters
    op.waiters = nil
    return callbacks, nextStatus, op.job, op.stopTimer
  end)
  if not waiters then return end
  closeGroup(op, op.cancelReason ~= nil)
  if stop then pcall(stop) end
  if job and op.cancelReason then pcall(function() job.cancel() end) end
  for _, callback in ipairs(waiters) do deliver(callback, catalog ~= nil, code, status, catalog) end
end

local function runRefresh(op)
  local ok, catalog, err = pcall(readCatalog, op)
  if not ok then catalog, err = nil, "MCP_INTERNAL_ERROR" end
  finishRefresh(op, catalog, err)
end

local function beginRefresh(state, force, callback)
  local time = now()
  return locked(function()
    if not state then return nil, false, nil, "MCP_SERVER_NOT_CONFIGURED" end
    local def = state.definition
    if def and not def.active then return nil, false, nil, "MCP_CONFIG_CHANGED" end
    if not allowed(def, state.project) then return nil, false, nil, "MCP_DISABLED" end
    if not def then observeToolChanges(state) end
    local cached = def and visibleCatalog(def, state.project, time) or state.catalog
    if not force and fresh(cached, time) then return nil, false, cached end
    if state.refresh then
      if callback then state.refresh.waiters[#state.refresh.waiters + 1] = callback end
      return state.refresh, false
    end
    local op = register(state, "refresh")
    op.waiters, op.latch, op.startedAt = callback and { callback } or {}, latch(), time
    state.refresh = op
    state.phase = "initialize"
    return op, true
  end)
end

local function holdRefreshTimer(op)
  local stop = timer(function() settle(op, "MCP_TIMEOUT") end)
  if not stop then return end
  local registered = locked(function()
    if op.finished then return false end
    op.stopTimer = stop
    return true
  end)
  if not registered then pcall(stop) end
end

local function launchRefresh(op)
  holdRefreshTimer(op)
  if locked(function() return op.finished end) then return end
  local ok, job = pcall(function() return xTask(function() runRefresh(op) end, nil, "io") end)
  if not ok then finishRefresh(op, nil, "MCP_INTERNAL_ERROR"); return end
  local cancelJob = locked(function()
    if not op.finished then op.job = job end
    return op.finished and op.cancelReason ~= nil
  end)
  if cancelJob and job then pcall(function() job.cancel() end) end
end

fetchSync = function(state, force, group)
  if group and group.isCancelled() then return nil, "MCP_CANCELLED" end
  local op, own, cached, err = beginRefresh(state, force)
  if not op then return cached, err end
  if own then
    holdRefreshTimer(op)
    runRefresh(op)
  end
  return await(op, group)
end

local function fetchAsync(state, force, callback)
  local op, own, cached, err = beginRefresh(state, force, callback)
  if not op then
    local status = locked(statusOf, state, state and state.definition, state and state.project or "", now())
    deliver(callback, cached ~= nil, err, status, cached)
  elseif own then launchRefresh(op) end
  return op
end

function M.listTools(server, group)
  setup()
  local state = locked(selectState, server, "", true)
  local catalog, err = fetchSync(state, false, group)
  return catalog and Catalog.tools(catalog) or nil, err
end

function M.refreshServerAsync(server, onDone, projectPath)
  setup()
  local function done(ok, code, status, catalog)
    -- Names can populate the current permission dialog without caching a
    -- no-store catalog or sharing it with a subsequent model request.
    local names = {}
    for _, entry in ipairs(catalog and catalog.entries or {}) do names[#names + 1] = entry.name end
    deliver(onDone, ok, code, status, names)
  end
  fetchAsync(locked(selectState, server, projectKey(projectPath), false), true, onDone and done)
end

function M.testServer(server, projectPath)
  setup()
  local catalog, err = fetchSync(locked(selectState, server, projectKey(projectPath), true), true)
  if not catalog then return false, err end
  return true, "连接成功，发现 " .. #catalog.entries .. " 个工具"
end

function M.testServerAsync(server, onResult, projectPath)
  setup()
  fetchAsync(locked(selectState, server, projectKey(projectPath), true), true, function(ok, code, status)
    if onResult then onResult(ok, ok and ("连接成功，发现 " .. status.toolCount .. " 个工具") or code, status) end
  end)
end

local function catalogForSnapshot(def, project, time, live)
  local catalog = visibleCatalog(def, project, time)
  if catalog or not live or def.authError then return catalog end
  local candidate, state = live[def], stateFor(def, project)
  if candidate and state and candidate.authEpoch == def.authEpoch and candidate.revision == state.catalogRevision then
    return candidate, true
  end
end

local function makeSnapshot(project, time, queue, live)
  local snapshot = { tools = {}, routes = {}, projectPath = project, generation = settings.revision }
  local key = {}
  snapshotKeys[snapshot] = key
  local bytes = 2
  for index, row in ipairs(settings.rows) do
    local def = definitions[row.reference]
    if allowed(def, project) then
      local catalog, transient = catalogForSnapshot(def, project, time, live)
      local provisional = transient and { untilTime = time + LIVE_ROUTE_MS, revision = catalog.revision } or nil
      if not catalog and queue then
        local state = stateFor(def, project, true)
        if not state.refresh and (not state.retryAt or time >= state.retryAt) then queue[#queue + 1] = state end
      end
      for _, entry in ipairs(catalog and catalog.entries or {}) do
        if #snapshot.tools < Catalog.MAX_TOOLS and bytes + entry.bytes <= Catalog.MAX_TOOL_BYTES
            and allowed(def, project, entry.name) then
          local name = Catalog.toolName(row.reference.server, index, entry.name)
          if not snapshot.routes[name] then
            local route = { server = copyServer(row.reference.server), tool = entry.name }
            local state = stateFor(def, project, true)
            bindings[route] = { definition = def, project = project, authEpoch = def.authEpoch,
              publicName = name, entry = entry, state = state, aclRevision = state.aclRevision, live = provisional,
              catalogRevision = state.catalogRevision, snapshotKey = key }
            snapshot.routes[name] = route
            snapshot.tools[#snapshot.tools + 1] = Catalog.schema(entry, name)
            bytes = bytes + entry.bytes
          end
        end
      end
    end
  end
  return snapshot
end

function M.getToolSnapshot(projectPath)
  setup()
  local queue = {}
  local snapshot = locked(makeSnapshot, projectKey(projectPath), now(), queue)
  for _, state in ipairs(queue) do fetchAsync(state, false) end
  return snapshot
end

function M.getCachedOpenAiTools(projectPath)
  return M.getToolSnapshot(projectPath).tools
end

local COLD_SNAPSHOT_WAIT_MS, MAX_SNAPSHOT_WAIT_MS = 1200, 2000
local TRANSIENT_SAMPLE_AGE_MS = 60000

local function hasSnapshotTools(project, time, live)
  for _, row in ipairs(settings.rows) do
    local def = definitions[row.reference]
    if allowed(def, project) then
      local catalog = catalogForSnapshot(def, project, time, live)
      for _, entry in ipairs(catalog and catalog.entries or {}) do
        if allowed(def, project, entry.name) then return true end
      end
    end
  end
  return false
end

--- Make a snapshot for one model request. Only callers that were waiting for
--- a fresh response may consume a no-store or already-stale catalog.
function M.getToolSnapshotAsync(projectPath, onDone)
  setup()
  local project, started = projectKey(projectPath), now()
  local softDeadline = started + SNAPSHOT_WAIT_MS
  local states, pending = locked(function()
    local out, deadlines = {}, {}
    for _, row in ipairs(settings.rows) do
      local def = definitions[row.reference]
      if allowed(def, project) and not visibleCatalog(def, project, started) then
        local state = stateFor(def, project, true)
        if state.refresh or not state.refreshError or not state.retryAt or started >= state.retryAt then
          out[#out + 1] = state
          local latency = state.transientListMs
          if latency and not def.authError and def.authEpoch == state.transientAuthEpoch
              and started - state.lastCatalogAt <= TRANSIENT_SAMPLE_AGE_MS then
            -- Use only a latency sample, never the prior transient schema.
            local window = math.min(MAX_SNAPSHOT_WAIT_MS, latency + math.max(250, latency / 2))
            deadlines[state] = (state.refresh and state.refresh.startedAt or started) + window
          end
        end
      end
    end
    return out, deadlines
  end)
  local remaining, collected, stop, wakeAt = #states, {}
  local function clearTimer()
    if stop then pcall(stop) end
    stop, wakeAt = nil, nil
  end
  local function advance(force)
    setup()
    local time = now()
    local snapshot, deadline = locked(function()
      if not collected then return end
      if remaining > 0 and not force and time < softDeadline then return nil, softDeadline end
      if remaining > 0 and not force then
        local limit = hasSnapshotTools(project, time, collected) and softDeadline or started + COLD_SNAPSHOT_WAIT_MS
        for _, bound in pairs(pending) do limit = math.max(limit, bound) end
        if time < limit then return nil, limit end
      end
      local current = makeSnapshot(project, time, nil, collected)
      collected = nil
      return current
    end)
    if snapshot then
      clearTimer()
      deliver(onDone, snapshot)
    elseif deadline and wakeAt ~= deadline then
      clearTimer()
      wakeAt = deadline
      stop = timer(function()
        if wakeAt ~= deadline then return end
        wakeAt = nil
        advance()
      end, math.max(1, deadline - time))
      if not stop then advance(true) end
    end
  end
  local handle = { cancel = function()
    locked(function() collected = nil end)
    clearTimer()
  end }
  for _, state in ipairs(states) do
    fetchAsync(state, false, function(ok, _, _, catalog)
      local active = locked(function()
        if not collected then return false end
        if ok and catalog then collected[state.definition] = catalog end
        pending[state] = nil
        remaining = remaining - 1
        return true
      end)
      if active then advance() end
    end)
  end
  advance()
  return handle
end

local function eligibleStates(project)
  local states = {}
  for _, row in ipairs(settings.rows) do
    local def = definitions[row.reference]
    if allowed(def, project) then states[#states + 1] = stateFor(def, project, true) end
  end
  return states
end

function M.refreshToolsAsync(onDone, projectPath)
  setup()
  local project = projectKey(projectPath)
  local states = locked(eligibleStates, project)
  local remaining, firstError = #states
  local function done()
    if not onDone then return end
    local snapshot = locked(makeSnapshot, project, now())
    deliver(onDone, snapshot.tools, snapshot, firstError)
  end
  if remaining == 0 then done(); return end
  for _, state in ipairs(states) do
    fetchAsync(state, true, function(_, err)
      firstError = firstError or err
      remaining = remaining - 1
      if remaining == 0 then done() end
    end)
  end
end

--- Compatibility entry point for background callers. Launch every server
--- before waiting so an old or blocked connection cannot serialize discovery.
function M.getOpenAiTools(generation, projectPath)
  setup()
  local project = projectKey(projectPath)
  local states = locked(eligibleStates, project)
  local ops = {}
  for _, state in ipairs(states) do
    local op = fetchAsync(state, false)
    if op then ops[#ops + 1] = op end
  end
  for _, op in ipairs(ops) do await(op) end
  local time = now()
  return locked(function()
    if generation and generation ~= settings.revision then return {}, 0 end
    local ttl
    for _, state in ipairs(states) do
      local catalog = visibleCatalog(state.definition, project, time)
      if catalog then ttl = math.min(ttl or math.huge, (catalog.expiresAt - time) / 1000) end
    end
    return makeSnapshot(project, time).tools, ttl or 0
  end)
end

local function currentBinding(binding, project)
  if not binding or binding.project ~= project then return nil end
  local def, name = binding.definition, binding.entry.name
  if not def.active or def.authError or def.authEpoch ~= binding.authEpoch
      or stateFor(def, project) ~= binding.state or binding.state.aclRevision ~= binding.aclRevision
      or not allowed(def, project, name) then return nil end
  local server = def.reference.server
  local _, index = Settings.findReference(settings, server)
  if not index or Catalog.toolName(server, index, name) ~= binding.publicName then return nil end
  return def
end

--- A stale result proves which tool the snapshot declared, but is never
--- sufficient to dispatch. A newer catalog must still contain that contract.
local function authorized(binding, project, time, allowExpired)
  local def = currentBinding(binding, project)
  if not def then return nil end
  local state, name = binding.state, binding.entry.name
  local catalog = visibleCatalog(def, project, time)
  local live = binding.live
  if live and (time >= live.untilTime or state.catalogRevision ~= live.revision) then return nil end
  if not catalog and live then return binding.entry end
  local expired = not catalog
  if expired and allowExpired then
    catalog = state.catalog
    if not catalog and state.catalogRevision == binding.catalogRevision then catalog = def.publicCatalog end
  end
  local entry = catalog and catalog.byName[name]
  if Catalog.sameTool(binding.entry, entry) then return entry, catalog, expired end
end

local function inSnapshot(binding, snapshot)
  if not binding then return false end
  if snapshot ~= nil then return snapshotKeys[snapshot] == binding.snapshotKey end
  return not binding.live
end

local function snapshotRoute(name, snapshot, project, time, allowExpired)
  if not snapshot or snapshot.projectPath ~= project or type(snapshot.routes) ~= "table" then return nil end
  local route = snapshot.routes[name]
  if route and inSnapshot(bindings[route], snapshot) and authorized(bindings[route], project, time, allowExpired) then return route end
  local ns, tool = name:match("^mcp::([^:]+)::(.+)$")
  if not ns then return nil end
  local result
  for _, candidate in pairs(snapshot.routes) do
    local binding = bindings[candidate]
    if binding and binding.entry.name == tool and Catalog.namespace(binding.definition.reference.server) == ns then
      if result then return nil end
      result = candidate
    end
  end
  if result and inSnapshot(bindings[result], snapshot)
      and authorized(bindings[result], project, time, allowExpired) then return result end
end

function M.resolveToolRoute(name, projectPath, snapshot)
  setup()
  local project, time = projectKey(projectPath), now()
  return locked(function()
    return snapshotRoute(tostring(name or ""), snapshot or makeSnapshot(project, time), project, time, snapshot ~= nil)
  end)
end

function M.isToolSnapshotCurrent(snapshot)
  if type(snapshot) ~= "table" or type(snapshot.projectPath) ~= "string"
      or type(snapshot.routes) ~= "table" or type(snapshot.tools) ~= "table" then return false end
  setup()
  local time = now()
  return locked(function()
    local count = 0
    for name, route in pairs(snapshot.routes) do
      local binding = bindings[route]
      if not inSnapshot(binding, snapshot) or name ~= binding.publicName
          or not authorized(binding, snapshot.projectPath, time, true) then return false end
      count = count + 1
    end
    return count == #snapshot.tools
  end)
end

function M.findServer(namespace)
  for _, server in ipairs(M.getServers()) do
    if Catalog.namespace(server) == namespace then return server end
  end
end

-- Calls --------------------------------------------------------------------

local function prepareCall(server, tool, args, group, options, kind)
  if type(tool) ~= "string" or tool == "" then return nil, "MCP_INVALID_ARGUMENTS" end
  options = options or {}
  local argument, err = Protocol.argumentSnapshot(args, options.rawArguments)
  if not argument then return nil, err end
  setup()
  local snapshot = options.snapshot
  local project = projectKey(options.projectPath or (snapshot and snapshot.projectPath))
  local scoped = options.route ~= nil or snapshot ~= nil or options.projectPath ~= nil
  local time = now()
  return locked(function()
    local state = selectState(server, project, not scoped)
    if not state then return nil, "MCP_SERVER_NOT_CONFIGURED" end
    local def = state.definition
    if not allowed(def, project, tool) then return nil, "MCP_DISABLED" end
    local auth = (def and def.authError) or state.authError
    if auth then return nil, auth end
    local binding
    if scoped then
      local route = options.route
      local configured = def.reference.server
      local _, index = Settings.findReference(settings, configured)
      local publicName = Catalog.toolName(configured, index, tool)
      if not route then route = snapshotRoute(publicName, snapshot or makeSnapshot(project, time), project, time, snapshot ~= nil) end
      binding = route and bindings[route]
      if not inSnapshot(binding, snapshot) or binding.definition ~= def or binding.entry.name ~= tool
          or (snapshot and (snapshot.projectPath ~= project or type(snapshot.routes) ~= "table"
            or snapshot.routes[publicName] ~= route))
          or not authorized(binding, project, time, snapshot ~= nil) then return nil, "MCP_TOOL_NOT_ALLOWED" end
    end
    local op = register(state, kind, group, tool)
    op.arguments, op.binding, op.revalidateExpired = argument, binding, binding ~= nil and snapshot ~= nil
    return op
  end)
end

local function redactBusinessError(text, server)
  local function redact(value)
    if type(value) == "string" and value ~= "" then
      local literal = value:gsub("(%W)", "%%%1")
      text = text:gsub(literal, "[redacted]")
    end
  end
  local url = server.url or ""
  redact(url)
  for value in (url:match("%?([^#]*)") or ""):gmatch("=([^&]+)") do redact(value) end
  for name, value in pairs(server.headers or {}) do
    local header = tostring(value)
    redact(header)
    if tostring(name):lower() == "authorization" then redact(header:match("^%S+%s+(.+)$")) end
  end
  text = text:gsub("[Hh][Tt][Tt][Pp][Ss]?://[^%s]+", "[redacted URL]")
    :gsub("%?[^%s]+=[^%s]+", "[redacted query]")
    :gsub("[Bb][Ee][Aa][Rr][Ee][Rr]%s+[^%s,;]+", "Bearer [redacted]")
    :gsub("[%z\1-\8\11\12\14-\31\127]", " ")
  -- Bound text on a UTF-8 codepoint boundary after removing known credentials.
  if #text > 2048 then
    local limit = 2049
    while text:byte(limit) >= 128 and text:byte(limit) < 192 do limit = limit - 1 end
    text = text:sub(1, limit - 1) .. "…"
  end
  return text
end

local function callResult(response, server)
  local result = response and response.result
  if not Json.isObject(result) then return nil, "MCP_EXECUTION_UNKNOWN" end
  local parts = {}
  for _, item in ipairs(Json.isArray(result.content) and result.content or {}) do
    if Json.isObject(item) then
      if result.isError == true then
        if item.type == "text" and type(item.text) == "string" then parts[#parts + 1] = item.text end
      elseif item.type == "image" then parts[#parts + 1] = "[图片内容]"
      else parts[#parts + 1] = tostring(item.text or item.data or "") end
    end
  end
  if result.isError == true then
    local text = redactBusinessError(table.concat(parts, "\n"), server)
    return nil, text ~= "" and text or "MCP_TOOL_ERROR", "MCP_TOOL_ERROR"
  end
  if result.structuredContent ~= nil and result.structuredContent ~= Json.null then
    local ok, text = pcall(json.encode, Json.toLua(result.structuredContent))
    if ok then parts[#parts + 1] = text end
  end
  return table.concat(parts, "\n")
end

local function call(op)
  local state, binding, argument = op.state, op.binding, op.arguments
  local params = { name = op.tool, arguments = not argument.raw and argument.values or nil }
  local function latestEntry()
    local time = now()
    return locked(function()
      if binding then return authorized(binding, state.project, time, op.revalidateExpired) end
      local def = state.definition
      local catalog = def and visibleCatalog(def, state.project, time) or (not def and state.catalog)
      return catalog and catalog.byName[op.tool], catalog
    end)
  end

  local function revalidate()
    local ok, reason = check(op)
    if not ok then return nil, nil, reason end
    local catalog, err = fetchSync(state, true, op.group)
    if not catalog then return nil, nil, err end
    local entry = catalog.byName[op.tool]
    if not entry or (binding and not Catalog.sameTool(binding.entry, entry)) then
      return nil, nil, "MCP_TOOL_NOT_ALLOWED"
    end
    return entry, catalog
  end

  local function request(entry, revalidated)
    local channel, err = ensure(op)
    if not channel then return nil, err end
    local headers = channel.mode == "modern" and Protocol.collectParamHeaders(entry and entry.schema, argument.values)
    local changedBeforePost
    local function canSend()
      local time = now()
      return locked(function()
        if state.channel ~= channel or opError(op) then return false end
        if not binding then return true end
        if revalidated then
          observeToolChanges(state)
          return currentBinding(binding, state.project) ~= nil and revalidated.revision == state.catalogRevision
            and revalidated.byName[op.tool] == entry and (revalidated.transient or fresh(revalidated, time))
        end
        local latest, _, expired = authorized(binding, state.project, time, op.revalidateExpired)
        if latest and (latest ~= entry or expired) then
          changedBeforePost = true
          return false
        end
        return latest ~= nil
      end)
    end
    locked(function() state.phase = "tools_call" end)
    local response, failure = send(op, channel, "tools/call", params, nil, headers or nil, argument.raw, canSend)
    return response, failure, changedBeforePost
  end

  local function authorizeRequest()
    local entry, catalog, expired = latestEntry()
    if binding and not entry then return nil, nil, nil, "MCP_TOOL_NOT_ALLOWED" end
    if expired then
      local verified, proof, err = revalidate()
      return verified, proof, true, err
    end
    return entry, catalog
  end

  local entry, previousCatalog, validated, err = authorizeRequest()
  if err then return nil, err end
  local response, changedBeforePost
  response, err, changedBeforePost = request(entry, validated and previousCatalog)
  if changedBeforePost then
    -- Either the TTL elapsed while encoding or another refresh published a
    -- compatible entry. Re-read before starting any tool POST.
    entry, previousCatalog, validated, err = authorizeRequest()
    if err then return nil, err end
    response, err = request(entry, validated and previousCatalog)
  end
  if not response and (err == "MCP_HEADER_MISMATCH" or err == "MCP_SESSION_EXPIRED" or err == "MCP_SSE_DISCONNECTED") then
    -- These cases are known to have been rejected before dispatch (or before
    -- the SSE POST was sent). An interrupted response after a POST is never retried.
    if err == "MCP_HEADER_MISMATCH" and previousCatalog then
      locked(function()
        local def = state.definition
        if def and def.publicCatalog == previousCatalog then def.publicCatalog = nil end
        if state.catalog == previousCatalog then invalidateCatalog(state) end
      end)
    end
    local retryEntry, proof
    if binding or err == "MCP_HEADER_MISMATCH" then
      retryEntry, proof, err = revalidate()
      if not proof then return nil, err end
    end
    response, err = request(retryEntry, proof)
  end
  if not response then
    if err == "MCP_NETWORK_ERROR" or err == "MCP_BAD_RESPONSE" or err == "MCP_HTTP_ERROR" then
      return nil, "MCP_EXECUTION_UNKNOWN"
    end
    return nil, err
  end
  return callResult(response, state.server)
end

local function runCall(op)
  local ok, text, err, code = pcall(call, op)
  if not ok then return nil, "MCP_INTERNAL_ERROR" end
  local reason = locked(opError, op)
  -- The authorizing response is itself the relevant failure, not a generic
  -- cancellation caused by having revoked the old authorization context.
  if reason then return nil, reason end
  return text, err, code
end

local function finishTool(op, text, err, silent, statusCode)
  local finished, job = locked(function()
    if op.finished then return false end
    op.finished = true
    local state = op.state
    state.operations[op] = nil
    if op.handle then M._toolCalls[op.handle] = nil end
    if not state.refresh and not op.cancelReason then state.errorCode = statusCode or err end
    return true, op.job
  end)
  if not finished then return end
  closeGroup(op, op.cancelReason ~= nil)
  if job and op.cancelReason then pcall(function() job.cancel() end) end
  if not silent then deliver(op.onResult, text ~= nil, text or err) end
end

settle = function(op, reason, silent)
  local claim, pending = locked(function()
    if op.finished then return nil, false end
    op.cancelReason = op.cancelReason or reason
    local active = op.state.initializing
    return active and active.owner == op and active or nil, true
  end)
  if not pending then return end
  cancelGroup(op)
  if claim then finishInit(op, claim, nil, op.cancelReason) end
  if op.kind == "refresh" then finishRefresh(op, nil, op.cancelReason)
  elseif op.kind == "async_tool" then finishTool(op, nil, op.cancelReason, silent)
  end
end

function M.callTool(server, toolName, args, group, options)
  local op, err = prepareCall(server, toolName, args, group, options, "tool")
  if not op then return nil, err end
  local text, failure, code = runCall(op)
  finishTool(op, text, failure, false, code)
  return text, failure
end

function M.callToolAsync(server, toolName, args, onResult, options)
  local op, err = prepareCall(server, toolName, args, nil, options, "async_tool")
  if not op then
    deliver(onResult, false, err)
    return { cancel = function() end }
  end
  local handle = { cancel = function() settle(op, "MCP_CANCELLED", true) end }
  local pending = locked(function()
    if op.finished then return false end
    op.handle, op.onResult = handle, onResult
    M._toolCalls[handle] = true
    return true
  end)
  if not pending then
    deliver(onResult, false, op.cancelReason)
    return handle
  end
  local launched, job = pcall(function()
    return xTask(function()
      local text, failure, code = runCall(op)
      return { text = text, err = failure, code = code }
    end, function(result)
      if type(result) == "table" then finishTool(op, result.text, result.err, false, result.code)
      else finishTool(op, nil, "MCP_INTERNAL_ERROR") end
    end, "io")
  end)
  if not launched then settle(op, "MCP_INTERNAL_ERROR"); return handle end
  local cancelJob = locked(function()
    if not op.finished then op.job = job end
    return op.finished and op.cancelReason ~= nil
  end)
  if cancelJob and job then pcall(function() job.cancel() end) end
  return handle
end

local function cancelOperations(dispose)
  local cleanup = locked(function()
    if retired then return end
    if dispose then retired = true end
    local changes = newCleanup()
    changes.silent = true
    for _, def in pairs(definitions) do
      for _, state in pairs(def.states) do
        for op in pairs(state.operations) do markCancelled(op, "MCP_CANCELLED", changes) end
        if dispose then dropChannel(state, changes, true) end
      end
    end
    for _, state in pairs(M._serverState) do
      for op in pairs(state.operations or {}) do markCancelled(op, "MCP_CANCELLED", changes) end
      -- Explicitly supplied ad hoc servers have no configured owner.
      dropChannel(state, changes)
    end
    return changes
  end)
  clean(cleanup)
end

function M.cancelPending() cancelOperations(false) end

-- Each Activity Lua runtime owns its outbound transport only. The separate
-- inbound process service continues listening after the editor closes.
function M.shutdown() cancelOperations(true) end

return M
