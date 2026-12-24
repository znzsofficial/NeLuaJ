local assets = ASSETS or "legacy/app/src/main/assets/"
local Json = require("mods.agent.McpJson")
local bindClass = luajava.bindClass
local unpackArgs = table.unpack or unpack
local function encode(value)
  if value == Json.null then return "null" end
  local kind = type(value)
  if kind == "string" then return '"' .. value:gsub('\\', '\\\\'):gsub('"', '\\"'):gsub('\n', '\\n') .. '"' end
  if kind == "number" or kind == "boolean" then return tostring(value) end
  assert(kind == "table", kind)
  local parts = {}
  if Json.isArray(value) or #value > 0 then
    for _, item in ipairs(value) do parts[#parts + 1] = encode(item) end
    return "[" .. table.concat(parts, ",") .. "]"
  end
  for key, item in pairs(value) do parts[#parts + 1] = encode(key) .. ":" .. encode(item) end
  table.sort(parts)
  return "{" .. table.concat(parts, ",") .. "}"
end
local function decode(raw, keepNumbers) return assert(Json.decode(raw, 2 * 1024 * 1024, keepNumbers)) end
local emptyArray = decode("[]")
json = { encode = encode, decode = decode }

local function fixture(servers, legacySettings)
  local data = { ai_mcp_servers = encode(legacySettings or {}) }
  this = {
    getSharedData = function(key, fallback) return data[key] or fallback end,
    setSharedData = function(key, value) data[key] = value; return true end,
  }
  local host = { calls = {}, jobs = {}, timers = {}, groups = {}, time = 10000 }
  local lockDepth = 0
  local http = {
    validateServerUrl = function() return nil end,
    newRequestGroup = function()
      local group = { cancelCount = 0 }
      group.isCancelled = function() return group.cancelCount ~= 0 end
      group.cancel = function() group.cancelCount = group.cancelCount + 1 end
      host.groups[group] = true
      return group
    end,
    releaseRequestGroup = function(group) host.groups[group] = nil end,
    deleteSession = function() end,
    openSse = function(...) return host.openSse(...) end,
  }
  local function reply(code, raw, headers)
    return { code = function() return code end, body = function() return raw or "" end,
      header = function(name) return headers and headers[name] end }
  end
  http.postJson = function(url, body, headers, id, group)
    assert(lockDepth == 0, "network started under a metadata lock")
    assert(not group.isCancelled(), "started a cancelled request")
    local call = { url = url, body = body, request = decode(body), headers = headers, group = group }
    host.calls[#host.calls + 1] = call
    return reply(host.respond(call))
  end
  luajava = { bindClass = function(name)
    if name == "com.nekolaska.mcp.McpHttpClient" then return function() return http end end
    if name == "java.util.concurrent.locks.ReentrantLock" then
      return function()
        return { lock = function() lockDepth = lockDepth + 1 end, unlock = function() lockDepth = lockDepth - 1 end }
      end
    end
    if name == "android.util.Base64" then return {} end
    return bindClass(name)
  end }
  package.loaded["mods.agent.TaskRuntime"] = {
    clockMillis = function() return host.time end,
    postToOwner = function(callback) callback() end,
    scheduleTimeout = function(delay, callback)
      local timer = { time = host.time + delay, callback = callback }
      host.timers[#host.timers + 1] = timer
      return function() timer.callback = nil end
    end,
  }
  xTask = function(work, callback, dispatcher)
    assert(dispatcher == "io")
    local job = { cancelCount = 0 }
    job.cancel = function() job.cancelCount = job.cancelCount + 1 end
    job.run = function()
      local result = work()
      if callback then callback(result) end
    end
    host.jobs[#host.jobs + 1] = job
    return job
  end
  function host.advance(ms)
    host.time = host.time + ms
    for _, timer in ipairs(host.timers) do
      if timer.callback and timer.time <= host.time then
        local fire = timer.callback
        timer.callback = nil
        fire()
      end
    end
  end
  local client = assert(loadfile(assets .. "mods/agent/MCPClient.lua"))()
  if servers then assert(client.setServers(servers)) end
  return client, host, data
end

local function tool(name, schema)
  return { name = name, inputSchema = { type = "object", properties = schema or {} } }
end

local function list(call, tools, cursor, ttl, scope, headers)
  return 200, encode({ jsonrpc = "2.0", id = call.request.id, result = {
    tools = #tools == 0 and emptyArray or tools, nextCursor = cursor, ttlMs = ttl or 60000, cacheScope = scope or "private",
  } }), headers
end

local function response(call, result, headers)
  return 200, encode({ jsonrpc = "2.0", id = call.request.id, result = result }), headers
end

local function rpcError(call, status, code, message)
  return status, encode({ jsonrpc = "2.0", id = call.request.id, error = { code = code, message = message } })
end

local function refresh(client, host, server, project, test)
  local outcome
  local action = test and client.testServerAsync or client.refreshServerAsync
  action(server, function(ok, code, status) outcome = { ok = ok, code = code, status = status } end, project)
  if not outcome then host.jobs[#host.jobs].run() end
  assert(outcome, "refresh did not settle")
  return outcome
end

local function routeNamed(snapshot, rawName)
  local schemaCount, routeCount, found, publicName = #snapshot.tools, 0
  for name, route in pairs(snapshot.routes) do
    routeCount = routeCount + 1
    if route.tool == rawName then found, publicName = route, name end
  end
  assert(schemaCount == routeCount, "schemata and routes were not published together")
  for _, descriptor in ipairs(snapshot.tools) do assert(snapshot.routes[descriptor["function"].name]) end
  return found, publicName
end

local A = { name = "a", url = "http://127.0.0.1:7201/mcp" }
local B = { name = "b", url = "http://127.0.0.1:7202/mcp" }
local P = "/project/one"

do
  local client, host = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  local aggregate, first, second = 0, 0, 0
  client.refreshToolsAsync(function(tools, snapshot, code)
    assert(#tools == 1 and code == "MCP_TIMEOUT" and routeNamed(snapshot, "healthy")); aggregate = aggregate + 1
  end, P)
  client.refreshServerAsync(a, function(ok, code)
    assert(not ok and code == "MCP_TIMEOUT"); first = first + 1
  end, P)
  client.refreshServerAsync(a, function(ok, code)
    assert(not ok and code == "MCP_TIMEOUT"); second = second + 1
  end, P)
  assert(#host.jobs == 2, "same-server discovery was not merged")
  host.respond = function(call)
    if call.url == a.url then
      host.jobs[2].run()
      assert(client.getServerStatus(a, P).state == "refreshing")
      assert(client.getServerStatus(b, P).toolCount == 1)
      assert(routeNamed(client.getToolSnapshot(P), "healthy"), "healthy peer did not publish while A was running")
      host.advance(15001)
      assert(aggregate == 1 and first == 1 and second == 1)
      assert(call.group.cancelCount == 1 and host.calls[2].group.cancelCount == 0)
      return list(call, { tool("late") })
    end
    return list(call, { tool("healthy") })
  end
  host.jobs[1].run()
  assert(not routeNamed(client.getToolSnapshot(P), "late"))
  assert(next(host.groups) == nil and aggregate == 1 and first == 1 and second == 1)
  print("PASS blocked refresh is isolated, coalesced, bounded and settled once")
end

do
  local client, host = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  host.respond = function(call) return list(call, { tool(call.url == a.url and "old" or "healthy") }) end
  assert(refresh(client, host, a, P).ok and refresh(client, host, b, P).ok)
  local old = client.getToolSnapshot(P)
  local oldRoute, oldName = routeNamed(old, "old")
  local _, healthyName = routeNamed(old, "healthy")
  assert(client.setProjectVisibility(P, a, true, { forbidden = true }))
  local count = 0
  local function cancelled(ok, code)
    assert(not ok and code == "MCP_CONFIG_CHANGED"); count = count + 1
  end
  client.refreshServerAsync(a, cancelled, P)
  client.refreshServerAsync(a, cancelled, P)
  local firstJob = host.jobs[#host.jobs]
  host.respond = function(call)
    if call.headers.Authorization == "new-test-token" then return list(call, { tool("new"), tool("forbidden") }) end
    local newer = client.getServers()
    newer[1].headers = { Authorization = "new-test-token" }
    assert(client.setServers(newer) and count == 2)
    assert(client.resolveToolRoute(healthyName, P, old), "healthy peer lost its generation")
    assert(not client.resolveToolRoute(oldName, P, old))
    assert(refresh(client, host, newer[1], P).ok)
    assert(call.group.cancelCount == 1)
    return list(call, { tool("late_old_generation") })
  end
  firstJob.run()
  local current = client.getToolSnapshot(P)
  local newRoute, newName = routeNamed(current, "new")
  assert(newRoute and not routeNamed(current, "late_old_generation") and not routeNamed(current, "forbidden"))
  assert(not client.resolveToolRoute(newName, P, old) and not client.resolveToolRoute("mcp::a::new", P, old))
  local output, err = client.callTool(oldRoute.server, oldRoute.tool, {}, nil, { route = oldRoute, projectPath = P, snapshot = old })
  assert(not output and err and count == 2 and next(host.groups) == nil)

  -- A transport rejection removes everything visible for the same credential,
  -- even if the failed refresh replaced an otherwise fresh catalog.
  host.respond = function() return 401, "synthetic auth failure body new-test-token https://hidden.test/?secret=abc" end
  local auth = refresh(client, host, newRoute.server, P)
  assert(not auth.ok and auth.code == "MCP_UNAUTHORIZED")
  local status = client.getServerStatus(newRoute.server, P)
  assert(status.state == "unauthorized" and status.phase == "tools_list" and status.toolCount == 0 and status.ageSeconds == -1)
  assert(not encode(status):find("new-test-token", 1, true) and not encode(status):find("hidden.test", 1, true))
  assert(not client.resolveToolRoute(newName, P, current) and client.resolveToolRoute(healthyName, P, old))
  assert(not routeNamed(client.getToolSnapshot(P), "new"))
  host.respond = function(call) return list(call, { tool("new") }) end
  assert(refresh(client, host, newRoute.server, P).ok)
  assert(not client.resolveToolRoute(newName, P, current), "restoring authorization revived a revoked snapshot")
  assert(client.resolveToolRoute(newName, P, client.getToolSnapshot(P)))
  print("PASS config and credential generations revoke only the affected server")
end

do
  local client, host, data = fixture({ A })
  local server = client.getServers()[1]
  host.respond = function(call) return list(call, { tool("configured") }) end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route, name = routeNamed(snapshot, "configured")

  local write = this.setSharedData
  this.setSharedData = function(key, value)
    -- Android may publish a failed commit to its in-memory preferences.
    data[key] = value
    return false
  end
  local changed = client.getServers()[1]
  changed.headers = { Authorization = "test-replacement" }
  local ok, err = client.setServers({ changed })
  assert(not ok and err == "MCP_PERSIST_FAILED")
  assert(client.getServers()[1].headers.Authorization == nil and client.resolveToolRoute(name, P, snapshot) == route)
  this.setSharedData = function() return false end
  assert(not client.setServers({ B }) and client.resolveToolRoute(name, P, snapshot) == route)

  this.setSharedData = write
  assert(client.setProjectVisibility(P, server, false, { configured = true }))
  this.setSharedData = function(key, value) data[key] = value; return false end
  ok, err = client.setProjectVisibility(P, server, true, {})
  assert(not ok and err == "MCP_PERSIST_FAILED")
  local visibility = client.getProjectVisibility(P, server)
  assert(not visibility.enabled and visibility.disabledTools.configured)
  this.setSharedData = write
  assert(client.setProjectVisibility(P, server, true, {}) and client.getProjectVisibility(P, server).enabled)
  assert(not client.resolveToolRoute(name, P, snapshot))
  print("PASS failed preference commits cannot replace the active configuration or grant tool access")
end

do
  local client, _, data = fixture(nil, { A })
  local write, attempts = this.setSharedData, 0
  this.setSharedData = function(key, value)
    attempts = attempts + 1
    data[key] = value
    return false
  end
  assert(#client.getServers() == 0, "an uncommitted server ID became available for ACL assignment")
  assert(#client.getServers() == 0 and attempts == 1, "reread applied or retried an uncommitted migration")
  this.setSharedData = write
  assert(client.setServers({ A }))
  local committed = client.getServers()[1]
  assert(committed.id == decode(data.ai_mcp_servers)[1].id)
  assert(client.setProjectVisibility(P, committed, false, {}))
  local reloaded = assert(loadfile(assets .. "mods/agent/MCPClient.lua"))()
  assert(not reloaded.getProjectVisibility(P, committed).enabled)
  print("PASS legacy server IDs require a successful migration before accepting project policy")
end

do
  local private = { name = "same", url = A.url }
  local shared = { name = "same", url = B.url, cacheScope = "public" }
  local client, host, data = fixture(nil, { private, shared })
  local a, b = unpackArgs(client.getServers())
  assert(a.id and b.id and a.id ~= b.id and decode(data.ai_mcp_servers)[1].id == a.id)
  host.respond = function(call) return list(call, { tool(call.url == a.url and "private" or "shared") }, nil, nil, "public") end
  assert(refresh(client, host, a, P).ok and refresh(client, host, b, P).ok)
  assert(routeNamed(client.getToolSnapshot(P), "private"))
  assert(not routeNamed(client.getToolSnapshot("/project/two"), "private"))
  assert(routeNamed(client.getToolSnapshot("/project/two"), "shared"))
  assert(not routeNamed(client.getToolSnapshot(""), "private"))
  assert(client.setProjectVisibility(P, a, false, { private = true }))
  local access = client.getProjectVisibility(P, a)
  assert(not access.enabled and access.disabledTools.private and access.tools[1] == "private")
  assert(client.getProjectVisibility(P, b).enabled)
  assert(not client.resolveToolRoute("mcp::same::private", P) and client.resolveToolRoute("mcp::same::shared", P))
  a.url = a.url .. "?new=1"
  assert(client.setServers({ a, b }) and not client.getProjectVisibility(P, a).enabled)
  data.ai_mcp_project_visibility = [[{"/project/one":{"policy":null}}]]
  assert(#client.getToolSnapshot(P).tools == 0, "invalid permission data expanded access")
  print("PASS private projects and migrated duplicate server IDs remain isolated")
end

do
  local client, host, data = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  local target, child, sibling = "/project/renamed", P .. "/nested", P .. "2"
  assert(client.setProjectVisibility(P, a, false, { source = true }))
  assert(client.setProjectVisibility(target, a, true, { target = true }))
  assert(client.setProjectVisibility(child, b, true, { hidden = true }))
  assert(client.setProjectVisibility(sibling, b, false, {}))
  host.respond = function(call) return list(call, { tool("previously_allowed") }) end
  assert(refresh(client, host, a, target).ok)
  local snapshot = client.getToolSnapshot(target)
  local _, name = routeNamed(snapshot, "previously_allowed")
  assert(name)

  local write, previous = this.setSharedData, data.ai_mcp_project_visibility
  this.setSharedData = function() return false end
  assert(not client.reassociateProjectVisibility(P, target))
  assert(data.ai_mcp_project_visibility == previous and client.getProjectVisibility(target, a).enabled)
  this.setSharedData = function(key, value) data[key] = value; return false end
  local ok, err = client.reassociateProjectVisibility(P, target)
  assert(not ok and err == "mcp_visibility_write_failed")
  assert(data.ai_mcp_project_visibility ~= previous and client.resolveToolRoute(name, target, snapshot))
  local attempts = 0
  this.setSharedData = function(key, value) attempts = attempts + 1; return write(key, value) end
  assert(client.reassociateProjectVisibility(P, target) and attempts == 1)
  this.setSharedData = write
  assert(not client.resolveToolRoute(name, target, snapshot))
  assert(client.reassociateProjectVisibility(P, target), "retry should preserve the merged restrictions")
  local reloaded = assert(loadfile(assets .. "mods/agent/MCPClient.lua"))()
  local merged = reloaded.getProjectVisibility(target, a)
  assert(not merged.enabled and merged.disabledTools.source and merged.disabledTools.target)
  assert(not reloaded.getProjectVisibility(P, a).enabled, "pending rename weakened source policy")
  assert(reloaded.getProjectVisibility(target .. "/nested", b).disabledTools.hidden)
  assert(not reloaded.getProjectVisibility(sibling, b).enabled and not reloaded.getProjectVisibility(target .. "2", b).disabledTools.hidden)
  print("PASS rename preserves server and tool restrictions after reload, retry, and failed publication")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local start = 0
  host.respond = function(call)
    local cursor = call.request.params.cursor
    if not cursor then
      start = start + 1
      if start == 1 then return list(call, { tool("abandoned") }, "expired") end
      return list(call, { tool("first") }, "", 5000)
    end
    if cursor == "expired" then return rpcError(call, 400, -32602, "invalid cursor") end
    assert(cursor == "", "opaque empty cursor changed")
    return list(call, { tool("second") }, Json.null, 1000)
  end
  assert(refresh(client, host, server, P).ok and #host.calls == 4)
  local snapshot = client.getToolSnapshot(P)
  assert(#snapshot.tools == 2 and not routeNamed(snapshot, "abandoned"))
  host.respond = function() return 500, "raw error body" end
  local failed = refresh(client, host, server, P)
  assert(not failed.ok and failed.status.state == "ready" and failed.status.phase == "tools_list")
  assert(failed.status.errorCode == "MCP_HTTP_ERROR")
  host.advance(1010)
  local stale = client.getServerStatus(server, P)
  assert(stale.state == "stale" and stale.toolCount == 2 and stale.ageSeconds == 1 and #client.getToolSnapshot(P).tools == 0)
  print("PASS cursor rejection restarts the listing and each page contributes to expiry")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  host.respond = function(call) return list(call, { tool("repeat") }, "repeat") end
  assert(refresh(client, host, server, P).code == "MCP_INVALID_CURSOR" and #host.calls == 2)
  host.respond = function(call) return list(call, { tool("invalid_cursor") }, 42) end
  assert(refresh(client, host, server, P).code == "MCP_INVALID_CURSOR")
  local before = #host.calls
  host.respond = function(call) return list(call, { tool("partial") }, "page_" .. #host.calls) end
  assert(refresh(client, host, server, P).code == "MCP_PAGE_LIMIT" and #host.calls - before == 20)
  host.respond = function(call) return list(call, { tool("zero") }, nil, 0) end
  local zero = refresh(client, host, server, P, true)
  local reported = client.getServerStatus(server, P)
  assert(zero.ok and zero.status.toolCount == 1 and reported.state == "stale" and reported.toolCount == 1)
  assert(not routeNamed(client.getToolSnapshot(P), "zero"))
  host.respond = function(call) return list(call, { tool("no_store") }, nil, 20000, "public",
    { ["Cache-Control"] = "max-age=60, NO-STORE" }) end
  local noStore = refresh(client, host, server, P)
  assert(noStore.ok and noStore.status.toolCount == 1 and not routeNamed(client.getToolSnapshot(P), "no_store"))
  print("PASS duplicate/invalid cursors, twenty-page cap, zero TTL and no-store do not publish")
end

do
  local client, host = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  local listingCount, calls = 0, 0
  host.respond = function(call)
    if call.request.method == "tools/list" then
      listingCount = listingCount + 1
      if call.url == a.url then
        return list(call, { tool("zero") }, nil, 0)
      end
      return list(call, { tool("no_store") }, nil, 60000, "public", { ["Cache-Control"] = "no-store" })
    end
    calls = calls + 1
    return response(call, { content = { { type = "text", text = "ok" } } })
  end
  local first, settled
  client.getToolSnapshotAsync(P, function(snapshot) first, settled = snapshot, (settled or 0) + 1 end)
  host.jobs[1].run()
  assert(not first)
  host.jobs[2].run()
  assert(first and settled == 1 and #first.tools == 2 and listingCount == 2)
  assert(client.isToolSnapshotCurrent(first))
  for _, name in ipairs({ "zero", "no_store" }) do
    local route, publicName = routeNamed(first, name)
    assert(route and client.resolveToolRoute(publicName, P, first) == route)
    assert(not client.resolveToolRoute(publicName, P) and not client.resolveToolRoute(publicName, "/other", first))
    local copiedSnapshot = { projectPath = P, routes = first.routes }
    assert(not client.resolveToolRoute(publicName, P, copiedSnapshot))
    local text = client.callTool(route.server, route.tool, {}, nil, { route = route, projectPath = P, snapshot = first })
    assert(text == "ok", name .. " could not dispatch in its original snapshot")
    local unlent = client.callTool(route.server, route.tool, {}, nil, { route = route, projectPath = P })
    assert(not unlent)
  end
  assert(calls == 2)
  local second
  client.getToolSnapshotAsync(P, function(snapshot) second = snapshot end)
  assert(#host.jobs == 4 and not second)
  host.jobs[3].run()
  host.advance(501)
  assert(second and #second.tools == 1 and routeNamed(second, "zero"), "hung sibling delayed bounded snapshot")
  host.jobs[4].run()
  assert(#second.tools == 1 and listingCount == 4 and settled == 1, "late no-store result escaped its waiter")
  assert(client.isToolSnapshotCurrent(second) and not client.isToolSnapshotCurrent(first))
  local secondRoute, name = routeNamed(second, "zero")
  assert(client.setProjectVisibility(P, a, true, { zero = true }))
  assert(client.setProjectVisibility(P, a, true, {}) and not client.resolveToolRoute(name, P, second))
  assert(not client.isToolSnapshotCurrent(second))
  assert(not client.callTool(secondRoute.server, secondRoute.tool, {}, nil,
    { route = secondRoute, projectPath = P, snapshot = second }))
  local cancelled = false
  local handle = client.getToolSnapshotAsync(P, function() cancelled = true end)
  handle.cancel()
  host.advance(1001)
  assert(not cancelled)
  assert(client.getServerStatus(b, P).toolCount == 1 and #client.getCachedOpenAiTools() == 0)
  print("PASS zero TTL/no-store can dispatch within their bounded per-request snapshot and are fetched again")
end

do
  local client, host = fixture({ A })
  local listings = 0
  local candidate
  host.respond = function(call)
    assert(call.request.method == "tools/list")
    listings = listings + 1
    host.advance(500)
    assert(not candidate, "an empty cold snapshot settled at the soft deadline")
    host.advance(200)
    return list(call, { tool("slow_unstored") }, nil, 60000, "private", { ["Cache-Control"] = "no-store" })
  end
  for _ = 1, 2 do
    candidate = nil
    client.getToolSnapshotAsync(P, function(snapshot) candidate = snapshot end)
    host.jobs[#host.jobs].run()
    assert(candidate and routeNamed(candidate, "slow_unstored"))
  end
  assert(listings == 2 and not routeNamed(client.getToolSnapshot(P), "slow_unstored"))
  print("PASS a cold 700ms no-store server is usable without retaining its schema")
end

do
  local hung = { name = "hung", url = "http://127.0.0.1:7203/mcp" }
  local client, host = fixture({ A, B, hung })
  local a, b = unpackArgs(client.getServers())
  host.respond = function(call) return list(call, { tool("healthy") }) end
  assert(refresh(client, host, b, P).ok)
  local first, second, count = nil, nil, 0
  client.getToolSnapshotAsync(P, function(snapshot) first = snapshot end)
  host.respond = function(call)
    if call.url == a.url then
      count = count + 1
      host.advance(500)
      if count == 1 then assert(first and #first.tools == 1 and routeNamed(first, "healthy"))
      else assert(not second, "recent 700ms success did not extend the soft deadline") end
      host.advance(200)
      return list(call, { tool("slow_unstored") }, nil, 60000, "private", { ["Cache-Control"] = "no-store" })
    end
    assert(call.url == hung.url)
    host.jobs[2].run()
    assert(not routeNamed(first, "slow_unstored"))
    local started = host.time
    client.getToolSnapshotAsync(P, function(snapshot) second = snapshot end)
    assert(#host.jobs == 4, "hung discovery was duplicated")
    host.jobs[4].run()
    assert(host.time - started == 700 and second and routeNamed(second, "healthy") and routeNamed(second, "slow_unstored"))
    host.advance(15000)
    return list(call, { tool("late_hung") })
  end
  host.jobs[3].run()
  assert(second and count == 2 and not routeNamed(second, "late_hung"))
  client.getToolSnapshotAsync(P, function() end)
  assert(#host.jobs == 5, "timed-out discovery was restarted inside its cooldown")
  print("PASS a learned 700ms no-store server joins healthy tools without waiting for a hung peer")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local snapshot
  client.getToolSnapshotAsync(P, function(result) snapshot = result end)
  host.advance(500)
  host.advance(699)
  assert(not snapshot)
  host.advance(1)
  assert(snapshot and #snapshot.tools == 0)

  -- A completed request can have taken longer than the capture cap. That
  -- sample must not turn the next request's bounded wait into a network wait.
  host.respond = function(call)
    host.advance(3000)
    return list(call, { tool("slow_zero") }, nil, 0)
  end
  host.jobs[1].run()
  snapshot = nil
  client.getToolSnapshotAsync(P, function(result) snapshot = result end)
  host.advance(500)
  host.advance(1499)
  assert(not snapshot)
  host.advance(1)
  assert(snapshot and #snapshot.tools == 0 and client.getServerStatus(server, P).state == "refreshing")
  print("PASS cold and learned catalog waits stop at their 1.2s and 2s caps")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local annotation, attempts = "Region", 0
  local raw = [[{"explicitNull":null,"list":[],"big":900719925474099312345,"flag":false,"region":"west","nested":{"count":1.2e2}}]]
  host.respond = function(call)
    if call.request.method == "tools/list" then
      return list(call, { tool("shape", {
        region = { type = "string", ["x-mcp-header"] = annotation },
        flag = { type = "boolean", ["x-mcp-header"] = "Flag" },
        big = { type = "integer", ["x-mcp-header"] = "Big" },
        nested = { type = "object", properties = { count = { type = "integer", ["x-mcp-header"] = "Count" } } },
      }) })
    end
    attempts = attempts + 1
    assert(call.body:find(raw, 1, true), "request did not preserve the original JSON object")
    assert(call.headers["Mcp-Param-" .. annotation] == "west" and call.headers["Mcp-Param-Flag"] == "false")
    assert(call.headers["Mcp-Param-Count"] == "120" and call.headers["Mcp-Param-Big"] == nil)
    if attempts == 1 then annotation = "Zone"; return rpcError(call, 400, -32020, "HeaderMismatch") end
    return response(call, { content = { { type = "text", text = "ok" } } })
  end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route = assert(routeNamed(snapshot, "shape"))
  local options = { rawArguments = raw, snapshot = snapshot, route = route, projectPath = P }
  assert(client.callTool(route.server, route.tool, { region = "not-source" }, nil, options) == "ok")
  assert(attempts == 2)
  local before = #host.calls
  for _, invalid in ipairs({ "[]", "null", "{bad:1}", [[{"a":1,"\u0061":2}]], [[{"number":1e}]], "{} ignored" }) do
    options.rawArguments = invalid
    local result, errorCode = client.callTool(route.server, route.tool, {}, nil, options)
    assert(not result and errorCode == "MCP_INVALID_ARGUMENTS" and #host.calls == before)
  end
  options.rawArguments = raw
  host.respond = function() return 500, "HeaderMismatch -32020" end
  local result, err = client.callTool(route.server, route.tool, {}, nil, options)
  assert(not result and err == "MCP_EXECUTION_UNKNOWN" and #host.calls == before + 1)
  host.respond = function(call) return rpcError(call, 200, -32020, "HeaderMismatch") end
  result, err = client.callTool(route.server, route.tool, {}, nil, options)
  assert(not result and err == "MCP_RPC_ERROR" and #host.calls == before + 2)
  assert(client.setProjectVisibility(P, server, true, { shape = true }))
  result, err = client.callTool(route.server, route.tool, {}, nil, options)
  assert(not result and err == "MCP_DISABLED" and #host.calls == before + 2)
  print("PASS raw JSON and mirrored headers remain identical across the one proven-safe retry")
end

do
  local protected = { name = "protected", url = A.url .. "?api_key=secret-query", headers = { Authorization = "fixture-key" } }
  local client, host = fixture({ protected })
  local server = client.getServers()[1]
  host.respond = function(call)
    if call.request.method == "tools/list" then return list(call, { tool("private_error") }) end
    return response(call, { isError = true, content = { {
      type = "text", text = "Table not found; fixture-key, secret-query, " .. protected.url .. " Bearer another-test-key",
    } } })
  end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route = assert(routeNamed(snapshot, "private_error"))
  local text, err = client.callTool(route.server, route.tool, {}, nil, { snapshot = snapshot, route = route, projectPath = P })
  assert(not text and err:find("Table not found", 1, true) and not err:find("fixture-key", 1, true)
    and not err:find("secret-query", 1, true) and not err:find("another-test-key", 1, true))
  assert(client.getServerStatus(server, P).errorCode == "MCP_TOOL_ERROR")
  print("PASS business failure text is redacted and diagnostics retain only a fixed code")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local listings, calls = 0, 0
  local raw = [[{"region":"west","empty":[],"optional":null,"big":900719925474099312345}]]
  host.respond = function(call)
    if call.request.method == "tools/list" then
      listings = listings + 1
      local header = listings == 1 and "Region" or "Zone"
      return list(call, { tool("expires", { region = { type = "string", ["x-mcp-header"] = header } }) }, nil, 1000)
    end
    calls = calls + 1
    assert(call.url == server.url and call.headers["Mcp-Param-Zone"] == "west" and not call.headers["Mcp-Param-Region"])
    assert(call.body:find(raw, 1, true), "revalidation changed the argument object")
    return response(call, { content = { { type = "text", text = "ok" } } })
  end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route, publicName = routeNamed(snapshot, "expires")
  host.advance(1001)
  assert(client.isToolSnapshotCurrent(snapshot) and client.resolveToolRoute(publicName, P, snapshot) == route)
  assert(not client.resolveToolRoute(publicName, P) and not client.resolveToolRoute(publicName, "/other", snapshot))
  assert(not client.resolveToolRoute(publicName, P, { projectPath = P, tools = snapshot.tools, routes = snapshot.routes }))
  assert(not client.callTool(route.server, route.tool, {}, nil, { route = route, projectPath = P }))
  assert(listings == 1 and calls == 0, "route resolution started discovery or admitted a bare stale route")
  local options = { route = route, projectPath = P, snapshot = snapshot, rawArguments = raw }
  assert(client.callTool(route.server, route.tool, {}, nil, options) == "ok")
  assert(listings == 2 and calls == 1)

  -- Simulate expiry between header selection and the actual POST boundary.
  local nextSnapshot = client.getToolSnapshot(P)
  options.snapshot, options.route = nextSnapshot, routeNamed(nextSnapshot, "expires")
  local moved = false
  json.encode = function(value)
    if value.method == "tools/call" and not moved then moved = true; host.advance(1001) end
    return encode(value)
  end
  local outcome = client.callTool(options.route.server, "expires", {}, nil, options)
  json.encode = encode
  assert(outcome == "ok" and moved and listings == 3 and calls == 2)
  print("PASS declared tools revalidate expired positive TTL at dispatch, including at the POST boundary")
end

local function checkStaleRevalidation(scenario, expected)
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local posts, listings = 0, 0
  local handle
  host.respond = function(call)
    if call.request.method == "tools/call" then
      posts = posts + 1
      return response(call, { content = { { type = "text", text = "unexpected dispatch" } } })
    end
    listings = listings + 1
    if listings == 1 then return list(call, { tool("known") }, nil, 1000) end
    if scenario == "removed" then return list(call, {}) end
    if scenario == "replacement" then return list(call, { tool("different") }) end
    if scenario == "changed_schema" then return list(call, { tool("known", { changed = { type = "integer" } }) }) end
    if scenario == "unauthorized" then return 401, "protected response body" end
    if scenario == "forbidden" then return 403, "protected response body" end
    if scenario == "failed" then return 500, "fixture failure" end
    if scenario == "disable" then assert(client.setProjectVisibility(P, server, true, { known = true })) end
    if scenario == "credential_change" then
      local changed = client.getServers()[1]
      changed.headers = { Authorization = "replacement-test-key" }
      assert(client.setServers({ changed }))
    end
    if scenario == "cancel" then handle.cancel() end
    return list(call, { tool("known") })
  end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route, name = routeNamed(snapshot, "known")
  host.advance(1001)
  assert(client.resolveToolRoute(name, P, snapshot))
  local options = { route = route, projectPath = P, snapshot = snapshot }
  if scenario == "cancel" then
    local settled
    handle = client.callToolAsync(route.server, route.tool, {}, function() settled = true end, options)
    host.jobs[#host.jobs].run()
    assert(not settled)
  else
    local text, code = client.callTool(route.server, route.tool, {}, nil, options)
    assert(not text and code == expected, scenario .. ": " .. tostring(code))
    if scenario ~= "failed" then
      assert(not client.isToolSnapshotCurrent(snapshot) and not client.resolveToolRoute(name, P, snapshot))
    end
  end
  assert(posts == 0 and listings == 2 and next(host.groups) == nil, scenario .. " reached a tool POST")
end
checkStaleRevalidation("removed", "MCP_TOOL_NOT_ALLOWED")
checkStaleRevalidation("replacement", "MCP_TOOL_NOT_ALLOWED")
checkStaleRevalidation("changed_schema", "MCP_TOOL_NOT_ALLOWED")
checkStaleRevalidation("unauthorized", "MCP_UNAUTHORIZED")
checkStaleRevalidation("forbidden", "MCP_FORBIDDEN")
checkStaleRevalidation("failed", "MCP_HTTP_ERROR")
checkStaleRevalidation("disable", "MCP_DISABLED")
checkStaleRevalidation("credential_change", "MCP_CONFIG_CHANGED")
checkStaleRevalidation("cancel")
print("PASS removals, incompatible schemas, failures, revocation, and cancellation prevent stale tool POSTs")

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  host.respond = function(call) return list(call, { tool("removed") }, nil, 1000) end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route, name = routeNamed(snapshot, "removed")
  host.advance(1001)
  host.respond = function(call) return list(call, {}) end
  assert(refresh(client, host, server, P).ok)
  assert(not client.resolveToolRoute(name, P, snapshot) and not client.isToolSnapshotCurrent(snapshot))
  local _, code = client.callTool(route.server, route.tool, {}, nil, { route = route, snapshot = snapshot, projectPath = P })
  assert(code == "MCP_TOOL_NOT_ALLOWED" and #host.calls == 2)
  print("PASS a fresh removal is authoritative over an expired declaration")
end

do
  local legacy = { name = "legacy", url = A.url, protocolVersion = "2025-11-25" }
  local client, host = fixture({ legacy })
  local server = client.getServers()[1]
  local initializations, calls = 0, 0
  local raw = [[{"empty":[],"optional":null,"big":900719925474099312345}]]
  host.respond = function(call)
    local method = call.request.method
    if method == "initialize" then
      assert(not call.headers["Mcp-Session-Id"])
      initializations = initializations + 1
      return response(call, { protocolVersion = "2025-11-25" }, { ["Mcp-Session-Id"] = "s" .. initializations })
    end
    assert(call.headers["Mcp-Session-Id"] == "s" .. initializations)
    if method == "notifications/initialized" then return 202 end
    if method == "tools/list" then return list(call, { tool("echo") }) end
    calls = calls + 1
    assert(call.body:find(raw, 1, true))
    if calls == 1 then return rpcError(call, 404, -32001, "Session not found") end
    return response(call, { content = { { type = "text", text = "recovered" } } })
  end
  assert(refresh(client, host, server, P).ok)
  local snapshot = client.getToolSnapshot(P)
  local route = assert(routeNamed(snapshot, "echo"))
  assert(client.callTool(route.server, route.tool, {}, nil,
    { route = route, snapshot = snapshot, projectPath = P, rawArguments = raw }) == "recovered")
  assert(initializations == 2 and calls == 2 and next(host.groups) == nil)
  print("PASS legacy 404 with a JSON-RPC rejection renegotiates once and preserves the argument object")
end

do
  local client, host = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  local byEndpoint = {}
  host.openSse = function(url)
    local stream = { revision = 0, url = url, responses = {} }
    local endpoint = url .. "/messages"
    byEndpoint[endpoint] = stream
    stream.getToolsListRevision = function() return stream.revision end
    stream.getError = function() return stream.err end
    stream.isUsable = function() return not stream.err end
    stream.close = function() stream.closed = true end
    stream.awaitEndpoint = function() return endpoint end
    stream.prepareResponse = function(id) stream.responses[id] = false end
    stream.cancelResponse = function(id) stream.responses[id] = nil end
    stream.awaitResponse = function(id)
      local result = stream.responses[id]
      stream.responses[id] = nil
      return result
    end
    return stream
  end
  local changedDuringList, calls = false, 0
  host.respond = function(call)
    local stream = byEndpoint[call.url]
    if not stream then return 405 end
    local method, id = call.request.method, call.request.id
    if method == "notifications/initialized" then return 202 end
    assert(stream.responses[tostring(id)] == false)
    local result
    if method == "initialize" then
      local _, raw = response(call, { protocolVersion = "2024-11-05",
        capabilities = { tools = { listChanged = stream.url == a.url } } })
      result = raw
    elseif method == "tools/list" then
      local name = stream.url == a.url and "declared" or "undeclared"
      if stream.url == a.url and changedDuringList then
        changedDuringList = false
        stream.revision = stream.revision + 1
        name = "outdated_during_notification"
      end
      local _, raw = list(call, { tool(name) })
      result = raw
    else
      calls = calls + 1
      stream.err = "stream closed after accepted POST"
    end
    stream.responses[tostring(id)] = result
    return 202
  end
  assert(refresh(client, host, a, P).ok and refresh(client, host, b, P).ok)
  assert(client.getServerStatus(a, P).transport == "legacy_sse")
  local seed = client.getToolSnapshot(P)
  assert(routeNamed(seed, "declared") and routeNamed(seed, "undeclared"))
  local streamA, streamB = byEndpoint[a.url .. "/messages"], byEndpoint[b.url .. "/messages"]
  streamA.revision, streamB.revision = 1, 1
  changedDuringList = true
  local invalidated = client.getToolSnapshot(P)
  assert(not routeNamed(invalidated, "declared") and routeNamed(invalidated, "undeclared"))
  host.jobs[#host.jobs].run()
  local refreshed = client.getToolSnapshot(P)
  local route = assert(routeNamed(refreshed, "declared"))
  assert(not routeNamed(refreshed, "outdated_during_notification"))
  local _, err = client.callTool(route.server, route.tool, {}, nil,
    { route = route, snapshot = refreshed, projectPath = P })
  assert(err == "MCP_EXECUTION_UNKNOWN" and calls == 1 and streamA.closed and not streamB.closed)
  print("PASS legacy SSE invalidates only declared notifications and never replays an accepted POST")
end

do
  local client, host = fixture({ A })
  local server = client.getServers()[1]
  local endpoint, connections = server.url .. "/messages", {}
  host.openSse = function()
    local stream = { number = #connections + 1, responses = {} }
    connections[#connections + 1] = stream
    stream.getError = function() return nil end
    stream.close = function() stream.closed = true end
    stream.isUsable = function() return stream.number > 1 and not stream.closed end
    stream.awaitEndpoint = function()
      if stream.isUsable() then return endpoint end
      host.advance(10000)
    end
    stream.prepareResponse = function(id) stream.responses[id] = false end
    stream.cancelResponse = function(id) stream.responses[id] = nil end
    stream.awaitResponse = function(id)
      local raw = stream.responses[id]
      stream.responses[id] = nil
      return raw
    end
    return stream
  end
  host.respond = function(call)
    if call.url ~= endpoint then return 405 end
    if call.request.method == "notifications/initialized" then return 202 end
    local _, raw
    if call.request.method == "initialize" then _, raw = response(call, { protocolVersion = "2025-11-25" })
    else _, raw = list(call, { tool("read_status") }) end
    connections[#connections].responses[tostring(call.request.id)] = raw
    return 202
  end
  local timedOut = refresh(client, host, server, P)
  assert(not timedOut.ok and timedOut.code == "MCP_TIMEOUT" and #connections == 1 and connections[1].closed)
  assert(refresh(client, host, server, P).ok and #connections == 2 and not connections[2].closed)
  local snapshot = client.getToolSnapshot(P)
  local route = assert(routeNamed(snapshot, "read_status"))
  local returned = 0
  client.callToolAsync(route.server, route.tool, {}, function() returned = returned + 1 end,
    { route = route, snapshot = snapshot, projectPath = P })
  local pending = host.jobs[#host.jobs]
  local before = #host.calls
  client.shutdown()
  client.shutdown()
  pending.run()
  assert(connections[2].closed and pending.cancelCount == 1 and returned == 0 and #host.calls == before)
  assert(#client.getToolSnapshot(P).tools == 0 and next(host.groups) == nil)
  print("PASS timed-out SSE endpoints reconnect and Activity shutdown retires configured streams")
end

do
  local client, host = fixture({ A, B })
  local a, b = unpackArgs(client.getServers())
  host.respond = function(call)
    local tools = {}
    for i = 1, 8 do
      local entry = tool("t" .. i)
      entry.description = string.rep("x", i == 1 and 18000 or 10000)
      tools[i] = entry
    end
    return list(call, tools)
  end
  assert(refresh(client, host, a, P).ok and refresh(client, host, b, P).ok)
  local snapshot = client.getToolSnapshot(P)
  assert(not routeNamed(snapshot, "t1") and #snapshot.tools == 6 and #encode(snapshot.tools) <= 65536)
  assert(client.getServerStatus(a, P).rejectedTools == 1)
  print("PASS per-schema and total MCP budgets are applied before admission")
end

print("ALL-PASS McpCatalog")
