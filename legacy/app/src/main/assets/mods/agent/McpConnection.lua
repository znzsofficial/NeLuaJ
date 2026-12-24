--- Negotiation creates a candidate channel. MCPClient commits it only if the
--- initializer still owns the current server state.
local Protocol = require("mods.agent.MCPProtocol")
local Json = require("mods.agent.McpJson")
local M = {}

function M.probe(send)
  local channel = { mode = "modern", protocol = Protocol.DEFAULT_PROTOCOL }
  local response, err, info = send(channel, "tools/list", {})
  if response then return channel, response, info end
  local advertisedLegacy
  local rpcError = info and info.rpcError
  if err == "MCP_UNSUPPORTED_PROTOCOL" then
    for _, version in ipairs(Protocol.supportedProtocols(rpcError)) do
      if Protocol.usesLegacySession(version) and (not advertisedLegacy or version > advertisedLegacy) then
        advertisedLegacy = version
      end
    end
    return nil, nil, nil, err, advertisedLegacy, advertisedLegacy ~= nil
  end
  local status = info and info.httpStatus
  -- Old Streamable HTTP servers may reply with a missing-session or method
  -- error. Network/auth failures and structured modern errors are terminal.
  local code = rpcError and rpcError.code
  local modernRejection = code == -32020 or code == -32021 or (status == 404 and code == -32601)
  local canFallBack = not modernRejection and (status == 400 or status == 404 or status == 405
    or (status == 200 and code == -32600))
  return nil, nil, nil, err, nil, canFallBack
end

function M.initialize(send, preferred, sse)
  local candidates, seen = {}, {}
  local function add(version)
    if Protocol.usesLegacySession(version) and not seen[version] then
      seen[version] = true
      candidates[#candidates + 1] = version
    end
  end
  add(preferred)
  for _, known in ipairs(Protocol.LEGACY_PROTOCOLS) do add(known) end
  local err, info
  for _, version in ipairs(candidates) do
    local channel = { mode = sse and "legacy_sse" or "legacy", protocol = version, sseConnection = sse }
    local response
    response, err, info = send(channel, "initialize", {
      protocolVersion = version, capabilities = {}, clientInfo = Protocol.clientInfo,
    })
    if response then
      local result = response.result
      if not Json.isObject(result) or not Protocol.usesLegacySession(result.protocolVersion) then
        return nil, "MCP_UNSUPPORTED_PROTOCOL"
      end
      channel.protocol = result.protocolVersion
      channel.sessionId = info and info.sessionId
      local capabilities = result.capabilities
      local tools = Json.isObject(capabilities) and capabilities.tools
      channel.observesToolChanges = sse ~= nil and Json.isObject(tools) and tools.listChanged == true
      local _, notifyErr = send(channel, "notifications/initialized", {}, false)
      if notifyErr then return nil, notifyErr end
      return channel
    end
    local status = info and info.httpStatus
    if status == 404 or status == 405 then return nil, err, true end
    if status ~= 400 and err ~= "MCP_UNSUPPORTED_PROTOCOL" and err ~= "MCP_RPC_ERROR" then break end
  end
  return nil, err or "MCP_PROTOCOL_ERROR", info and info.httpStatus == 400
end

return M
