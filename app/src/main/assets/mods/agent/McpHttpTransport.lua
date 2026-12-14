--- Streamable HTTP. Return response facts; the owning client decides what
--- to do with sessions and catalogs after checking its captured generation.
local M = {}

function M.create(http, protocol, nextRequestId, clock)
  return function(server, channel, method, params, id, extraHeaders, group, check, rawArguments)
    local version = channel.protocol
    local headers = protocol.requestHeaders(server, "application/json, text/event-stream")
    local session = protocol.usesLegacySession(version) and channel.sessionId
    if session then headers["Mcp-Session-Id"] = session end
    headers["MCP-Protocol-Version"] = version
    headers["Mcp-Method"] = method
    if params.name or params.uri then headers["Mcp-Name"] = protocol.encodeHeaderValue(params.name or params.uri) end
    for name, value in pairs(extraHeaders or {}) do headers[name] = value end

    local bodyParams = {}
    for name, value in pairs(params) do bodyParams[name] = value end
    bodyParams._meta = { ["io.modelcontextprotocol/protocolVersion"] = version }
    if protocol.isModernProtocol(version) then
      bodyParams._meta["io.modelcontextprotocol/clientInfo"] = protocol.clientInfo
      bodyParams._meta["io.modelcontextprotocol/clientCapabilities"] = {}
    end
    local payload = protocol.newRequest(method, bodyParams, id, nextRequestId)
    local encoded, body = pcall(protocol.encodeRequest, payload, rawArguments)
    if not encoded or not body or body == "" then return nil, "MCP_INVALID_ARGUMENTS" end

    local current, reason = check(true)
    if not current then return nil, reason end
    local ok, response = pcall(function()
      if group then return http.postJson(server.url, body, headers, payload.id or -1, group) end
      return http.postJson(server.url, body, headers, payload.id or -1)
    end)
    local receivedAt = method == "tools/list" and clock() or nil
    current, reason = check()
    if not current then return nil, reason end
    if not ok or not response then return nil, "MCP_NETWORK_ERROR" end
    local code = tonumber(response.code())
    if code == 401 then return nil, "MCP_UNAUTHORIZED" end
    if code == 403 then return nil, "MCP_FORBIDDEN" end
    local info = { httpStatus = code, receivedAt = receivedAt }
    if not code or code < 200 or code >= 300 then
      local read, raw = pcall(function() return response.body() end)
      local rejection, resultSeen
      if read then rejection, resultSeen = protocol.decodeResponse(raw, payload.id) end
      -- A session-bearing 404 expires the session even when the server sends
      -- a JSON-RPC error. A contradictory success result must not be replayed.
      if code == 404 and session then
        if not read or resultSeen then return nil, "MCP_HTTP_ERROR", info end
        return nil, "MCP_SESSION_EXPIRED", info
      end
      if rejection and rejection.error then return rejection, nil, info end
      return nil, "MCP_HTTP_ERROR", info
    end
    if id == false then return true, nil, info end
    local read, raw = pcall(function() return response.body() end)
    local decoded = read and protocol.decodeResponse(raw, payload.id)
    if not decoded then return nil, "MCP_BAD_RESPONSE", info end
    if method == "initialize" then
      local sid = protocol.responseHeader(response, "Mcp-Session-Id")
      if sid and sid ~= "" and not sid:find("[^!-~]") then info.sessionId = sid end
    elseif method == "tools/list" then
      info.cacheControl = protocol.responseHeader(response, "Cache-Control")
      info.age = protocol.responseHeader(response, "Age")
      info.vary = protocol.responseHeader(response, "Vary")
    end
    return decoded, nil, info
  end
end

return M
