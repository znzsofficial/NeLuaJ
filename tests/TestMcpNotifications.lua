local assets = ASSETS or "legacy/app/src/main/assets/"
local sent, prepared, awaited = {}, {}, {}
local values, serial = {}, 0
json = {
  encode = function(value)
    serial = serial + 1
    local token = tostring(serial)
    values[token] = value
    return token
  end,
  decode = function(token) return assert(values[token], "unknown JSON token") end,
}
local protocolVersion = "2025-11-25"
local function responseBody(id)
  return ([[{"jsonrpc":"2.0","id":%d,"result":{"protocolVersion":"2025-11-25"}}]]):format(tonumber(id))
end
local connection = {
  getError = function() return nil end,
  isUsable = function() return true end,
  awaitEndpoint = function() return "https://test.invalid/messages" end,
  prepareResponse = function(id) prepared[#prepared + 1] = id end,
  awaitResponse = function(id) awaited[#awaited + 1] = id; return responseBody(id) end,
}
local http = {
  validateServerUrl = function() return "" end,
  newRequestGroup = function() return { isCancelled = function() return false end } end,
  releaseRequestGroup = function() end,
  postJson = function(_, body, _, expectedId)
    local payload = json.decode(body)
    sent[#sent + 1] = { payload = payload, expectedId = expectedId }
    return {
      code = function() return 200 end,
      header = function() return nil end,
      body = function()
        assert(payload.method == "initialize", "notification response body must not be read")
        return responseBody(expectedId)
      end,
    }
  end,
}
luajava = { bindClass = function(name)
  if name == "java.util.concurrent.locks.ReentrantLock" then
    return function() return { lock = function() end, unlock = function() end } end
  elseif name == "com.nekolaska.mcp.McpHttpClient" then
    return function() return http end
  elseif name == "android.util.Base64" then return {} end
  error("unexpected class: " .. name)
end }
local protocol = assert(loadfile(assets .. "mods/agent/MCPProtocol.lua"))()
package.loaded["mods.agent.MCPProtocol"] = protocol
package.loaded["mods.agent.McpHttpTransport"] = assert(loadfile(assets .. "mods/agent/McpHttpTransport.lua"))()
package.loaded["mods.agent.McpSseTransport"] = assert(loadfile(assets .. "mods/agent/McpSseTransport.lua"))()
local allocated = 0
local function allocateId() allocated = allocated + 1; return allocated end
assert(protocol.newRequest("notification", {}, false, allocateId).id == nil)
assert(allocated == 0)
assert(protocol.newRequest("request", {}, 0, allocateId).id == 0)
assert(protocol.newRequest("request", {}, "explicit", allocateId).id == "explicit")
assert(allocated == 0)
assert(protocol.newRequest("request", {}, nil, allocateId).id == 1)
print("PASS shared envelopes preserve explicit IDs and omit notification IDs")
local batch = [=[[
  {"jsonrpc":"2.0","result":{}},
  {"jsonrpc":"2.0","id":null,"error":{"code":-32020}},
  {"jsonrpc":"2.0","id":"7","result":{}},
  {"jsonrpc":"2.0","id":7,"method":"ping","result":{}},
  {"jsonrpc":"2.0","id":7,"result":{"matched":true}}
]]=]
assert(protocol.decodeResponse(batch, 7).result.matched)
assert(not protocol.decodeResponse(batch, 8))
assert(not protocol.decodeResponse([[{"id":7,"result":{}}]], 7))
print("PASS only a matching response can settle a request in a mixed batch")
local function checkTransport(sse)
  sent, prepared, awaited = {}, {}, {}
  local client = assert(loadfile(assets .. "mods/agent/MCPClient.lua"))()
  local server = { url = "https://test.invalid/mcp", protocolVersion = protocolVersion }
  if sse then
    client._serverState[protocol.serverKey(server)] = { mode = "legacy_sse", sseConnection = connection }
  end
  local version, err = client.initialize(server)
  assert(version == protocolVersion, tostring(err))
  assert(#sent == 2)
  assert(sent[1].payload.method == "initialize" and type(sent[1].payload.id) == "number")
  assert(sent[2].payload.method == "notifications/initialized")
  assert(sent[2].payload.id == nil, "notification must omit id")
  assert(sent[2].expectedId == -1, "notification must not expect a transport response")
  assert(client._nextRequestId == 1, "notification must not allocate an ID")
  assert(#prepared == (sse and 1 or 0))
  assert(#awaited == (sse and 1 or 0), "SSE must only wait for initialize")
  print("PASS " .. (sse and "SSE" or "HTTP") .. " initialization notification")
end
checkTransport(false)
checkTransport(true)
local sse = package.loaded["mods.agent.McpSseTransport"]
assert(sse.connectionError({getError=function() return "HTTP 401" end}) == "MCP_UNAUTHORIZED")
assert(sse.connectionError({getError=function() return "HTTP 403: old transport reply" end}) == "MCP_FORBIDDEN")

-- A legacy 404 can include a JSON-RPC rejection, which must still expire
-- the session. A 404 with a success envelope has an unknown execution result.
local responseContent, sentSession
local legacyRequest = package.loaded["mods.agent.McpHttpTransport"].create({
  postJson = function(_, _, headers)
    sentSession = headers["Mcp-Session-Id"]
    return { code = function() return 404 end, body = function() return responseContent end }
  end,
}, protocol, function() return 1 end, function() return 0 end)
local function request404(channel)
  return legacyRequest({url="https://test.invalid/mcp"}, channel, "tools/call", {name="inspect"},
    nil, nil, nil, function() return true end)
end
local legacy = { protocol = protocolVersion, sessionId = "test-session" }
responseContent = [[{"jsonrpc":"2.0","id":1,"error":{"code":-32001,"message":"Session not found"}}]]
local result, err = request404(legacy)
assert(not result and err == "MCP_SESSION_EXPIRED" and sentSession == "test-session")
result, err = request404({ protocol = protocol.DEFAULT_PROTOCOL })
assert(result and result.error and not err and not sentSession)
responseContent = [[{"jsonrpc":"2.0","id":1,"result":{"content":[]}}]]
result, err = request404(legacy)
assert(not result and err == "MCP_HTTP_ERROR", "A contradictory success must not cause replay")
for _, raw in ipairs({
  [[{"jsonrpc":"2.0","id":null,"result":{}}]],
  [[{"jsonrpc":"2.0","id":"1","result":{}}]],
  [=[[{"jsonrpc":"2.0","id":1,"error":{"code":-32001}},{"jsonrpc":"2.0","id":2,"result":{}}]]=],
}) do
  responseContent = raw
  result, err = request404(legacy)
  assert(not result and err == "MCP_HTTP_ERROR", "ambiguous 404 must not trigger a second POST")
end
print("PASS session-bearing HTTP 404 with JSON-RPC error requires reinitialization")
print("ALL-PASS")
