--- Legacy HTTP+SSE. The connection belongs to a server state; one request
--- owns only its POST and its response registration on that connection.
local M = {}

function M.connectionError(connection)
  local err = connection.getError()
  if not err then return nil end
  local status = type(err) == "string" and (err:match("^HTTP (%d%d%d)$") or err:match("^HTTP (%d%d%d):"))
  if status == "401" then return "MCP_UNAUTHORIZED" end
  if status == "403" then return "MCP_FORBIDDEN" end
  return "MCP_SSE_DISCONNECTED"
end

function M.toolListRevision(channel)
  if not channel or not channel.observesToolChanges then return nil end
  local ok, value = pcall(function() return channel.sseConnection.getToolsListRevision() end)
  if ok then return tonumber(value) end
end

function M.create(http, protocol, nextRequestId, clock)
  return function(server, channel, method, params, id, _, group, check, rawArguments)
    local connection = channel.sseConnection
    if not connection then return nil, "MCP_SSE_DISCONNECTED" end
    local current, reason = check()
    if not current then return nil, reason end
    local connError = M.connectionError(connection)
    if connError then return nil, connError end
    local endpoint
    if group then endpoint = connection.awaitEndpoint(10000, group)
    else endpoint = connection.awaitEndpoint(10000) end
    current, reason = check(true)
    if not current then return nil, reason end
    connError = M.connectionError(connection)
    if connError then return nil, connError end
    if not endpoint or endpoint == "" then return nil, "MCP_TIMEOUT" end

    local payload = protocol.newRequest(method, params, id, nextRequestId)
    local responseId = payload.id and tostring(payload.id)
    local encoded, body = pcall(protocol.encodeRequest, payload, rawArguments)
    if not encoded or not body or body == "" then return nil, "MCP_INVALID_ARGUMENTS" end
    local function discardResponse()
      if not responseId then return end
      pcall(function()
        if group then connection.cancelResponse(responseId, group)
        else connection.cancelResponse(responseId) end
      end)
    end
    local headers = protocol.requestHeaders(server, "text/event-stream")
    current, reason = check(true)
    if not current then return nil, reason end
    local ok, response = pcall(function()
      if responseId then
        if group then connection.prepareResponse(responseId, group)
        else connection.prepareResponse(responseId) end
      end
      if group then return http.postJson(endpoint, body, headers, -1, group) end
      return http.postJson(endpoint, body, headers, -1)
    end)
    current, reason = check()
    if not current or not ok or not response then
      discardResponse()
      return nil, reason or "MCP_NETWORK_ERROR"
    end
    local code = tonumber(response.code())
    local info = { httpStatus = code }
    if not code or code < 200 or code >= 300 then
      discardResponse()
      if code == 401 then return nil, "MCP_UNAUTHORIZED", info end
      if code == 403 then return nil, "MCP_FORBIDDEN", info end
      return nil, "MCP_HTTP_ERROR", info
    end
    if not responseId then return true, nil, info end

    local read, raw = pcall(function()
      if group then return connection.awaitResponse(responseId, 120000, group) end
      return connection.awaitResponse(responseId, 120000)
    end)
    if method == "tools/list" then info.receivedAt = clock() end
    current, reason = check()
    if not current or not read or not raw then
      discardResponse()
      if not current then return nil, reason end
      connError = M.connectionError(connection)
      if connError == "MCP_UNAUTHORIZED" or connError == "MCP_FORBIDDEN" then return nil, connError end
      info.connectionLost = connError ~= nil or not connection.isUsable()
      return nil, "MCP_EXECUTION_UNKNOWN", info
    end
    local decoded = protocol.decodeResponse(raw, payload.id)
    if not decoded then return nil, "MCP_BAD_RESPONSE", info end
    return decoded, nil, info
  end
end

return M
