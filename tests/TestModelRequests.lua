-- Exercise the model client and serializers together without provider keys or network.
local values, nextToken = {}, 0
json = {
  encode = function(value)
    nextToken = nextToken + 1
    local token = "fixture:" .. nextToken
    values[token] = value
    return token
  end,
  decode = function(value)
    if value == "{}" then return {} end
    return assert(values[value], "unrecognized JSON fixture")
  end,
}

local client = require("mods.agent.OpenAIClient")
local ModelProtocol = require("mods.agent.ModelProtocol")
local requests, probe = {}, nil
local http = {
  openModelStream = function(url, body, headers, protocol, onChunk, complete)
    requests[#requests + 1] = { url = url, body = json.decode(body), headers = headers,
      protocol = protocol, onChunk = onChunk, complete = complete }
    return { cancel = function() end }
  end,
  postJson = function(url, body, headers, complete)
    probe = { url = url, body = json.decode(body), headers = headers, complete = complete }
  end,
}
local protocol, providerId, apiUrl, wireTool
local apiKey = "example-key"
local cfg = {
  getProtocol = function() return protocol end,
  getProviderId = function() return providerId end,
  getModel = function() return "test-model" end,
  getApiUrl = function() return apiUrl end,
  getApiKey = function() return apiKey end,
  getMaxTokens = function() return 512 end,
  getTemperature = function() return 0.7 end,
  getRetryCount = function() return 0 end,
  getHttpClient = function() return http end,
  normalizeToolName = function(name) return name == "read" and "read_file" or name or "" end,
  getBuiltinTools = function()
    return {{ type = "function", ["function"] = { name = "read_file", parameters = {type="object"} } }}
  end,
  getMcpTools = function() return {} end,
}
client.configure(cfg)

local function contains(value, expected)
  if value == expected then return true end
  if type(value) ~= "table" then return false end
  for _, child in pairs(value) do if contains(child, expected) then return true end end
  return false
end

local function containsText(value, expected)
  if type(value) == "string" then return value:find(expected, 1, true) ~= nil end
  if type(value) ~= "table" then return false end
  for _, child in pairs(value) do if containsText(child, expected) then return true end end
  return false
end

local fixtures = {
  { protocol = "chat", root = "https://relay.example/tenant/v1", suffix = "/chat/completions",
    resultType = "tool", probe = {choices={{message={role="assistant",content="pong"}}}} },
  { protocol = "responses", root = "https://api.openai.com/v1", suffix = "/responses",
    raw = function(id) return {{type="function_call",id="fc_"..id,call_id=id,name="read_file",arguments="{}"}} end,
    resultType = "function_call_output", probe = {status="completed",output={}} },
  { protocol = "anthropic", root = "https://relay.example/tenant/v1", suffix = "/messages",
    raw = function(id) return {{type="tool_use",id=id,name="read",input={}}} end, resultType = "tool_result",
    probe = {type="message",role="assistant",id="msg_test",model="test-model",stop_reason="end_turn",
      content={{type="text",text="pong"}}} },
  { protocol = "gemini", root = "https://relay.example/tenant/v1beta", suffix = ":streamGenerateContent",
    raw = function(id) return {{functionCall={id=id,name="read_file",args={}},thoughtSignature="signed-"..id}} end,
    probe = {candidates={{content={role="model",parts={{text="pong"}}},finishReason="STOP"}}} },
}

for _, fixture in ipairs(fixtures) do
  protocol, providerId, apiUrl = fixture.protocol, "provider-original", fixture.root
  wireTool = protocol == "anthropic" and "read" or "read_file"
  if fixture.raw and (protocol == "anthropic" or protocol == "gemini") then
    apiUrl = apiUrl .. "?upstream=account-one"
  end
  local history = {{role="system",content="Instructions"}, {role="user",content="Check the project"}}
  for round = 1, 2 do
    local id = "call_" .. round
    local result, rawOutput, replyOrigin
    client.sendStream(history, { onError = error, onToolCalls = function(calls, _, _, output, origin)
      result, rawOutput, replyOrigin = calls[1], output, origin
    end })
    local request = requests[#requests]
    assert(request.protocol == protocol and request.url:find(fixture.suffix, 1, true), "wrong route: " .. request.url)
    if round == 2 then assert(contains(request.body, "observed file 1")) end
    assert(not result)
    request.complete("", json.encode({{id=id,name=wireTool,arguments="{}"}}), false, false,
      fixture.raw and json.encode(fixture.raw(id)))
    assert(result and result.id == id and result.name == wireTool, "tool call lost: " .. protocol)
    history[#history + 1] = {
      role="assistant", tool_calls={{id=result.id,type="function",["function"]={name=result.name,arguments=result.arguments}}},
      response_output=rawOutput, response_origin=replyOrigin,
    }
    history[#history + 1] = {role="tool",tool_call_id=result.id,content="observed file "..round,tool_ok=true,
      task_info={taskId="private-task-id"}}
  end
  local answer
  client.sendStream(history, { onError = error, onDone = function(text) answer = text end })
  local request = requests[#requests]
  assert(contains(request.body, "observed file 1") and contains(request.body, "observed file 2"), "tool result lost: " .. protocol)
  assert(not contains(request.body, "private-task-id"))
  if fixture.resultType then assert(contains(request.body, fixture.resultType)) end
  if protocol == "gemini" then assert(contains(request.body, "signed-call_1") and contains(request.body, "signed-call_2")) end
  request.complete("Final answer", nil, false, false)
  assert(answer == "Final answer")

  local connection
  client.testConnection(function(ok) connection = ok end)
  probe.complete(200, "<html>not an API response</html>")
  assert(connection == false, "HTML was accepted: " .. protocol)
  client.testConnection(function(ok) connection = ok end)
  probe.complete(200, json.encode(fixture.probe))
  assert(connection == true, "valid probe rejected: " .. protocol)

  if protocol == "gemini" or protocol == "anthropic" then
    assert(not history[3].response_origin:find("account-one", 1, true))
    apiUrl = fixture.root .. "?upstream=account-two"
    client.sendStream(history, { onError = error })
    local moved = requests[#requests].body
    assert(containsText(moved, "Tool result (" .. wireTool .. "):\nobserved file 1"))
    assert(not contains(moved, "signed-call_1") and not contains(moved, "tool_use"))
    apiUrl = fixture.root .. "?upstream=account-one"
    apiKey = "rotated-key"
    client.sendStream(history, { onError = error })
    assert(containsText(requests[#requests].body, "Tool result (" .. wireTool .. "):\nobserved file 1"))
    apiKey = "example-key"
    providerId = "provider-switched"
    client.sendStream(history, { onError = error })
    local switched = requests[#requests].body
    assert(containsText(switched, "Tool result (" .. wireTool .. "):\nobserved file 1"))
    assert(not contains(switched, "signed-call_1") and not contains(switched, "tool_use"))
  end
  print("PASS two-round tool exchange and connection validation: " .. protocol)
end

local partial, attempted = nil, false
client.sendStream({{role="user",content="Check"}}, {
  onError = error,
  onToolCalls = function() attempted = true end,
  onDone = function(text, incomplete, output) partial = incomplete and text; assert(output == nil) end,
})
requests[#requests].complete("partial", json.encode({{id="call_1",name="read_file",arguments="{}"}}), false, true)
assert(partial == "partial" and not attempted)
client.sendStream({{role="user",content="Summarize"}}, { onError=error, disableTools=true,
  modelOverride={protocol="anthropic",model="summary",url="https://aux.example",key="aux-key",maxTokens=1024} })
local auxiliary = requests[#requests]
assert(auxiliary.protocol == "anthropic" and auxiliary.url == "https://aux.example/v1/messages")
assert(auxiliary.body.model == "summary" and auxiliary.body.max_tokens == 1024 and auxiliary.body.tools == nil)

local signatureError
client.sendStream({{role="user",content="Check"}}, {
  modelOverride={protocol="gemini",model="gemini-3-pro",url="https://generativelanguage.googleapis.com/v1beta/openai",key="key"},
  onError = function(err) signatureError = err end,
  onToolCalls = function() error("a tool without the required signature was dispatched") end,
})
local strictGemini = requests[#requests]
assert(strictGemini.url == "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-pro:streamGenerateContent?alt=sse")
strictGemini.complete("", json.encode({{id="call_1",name="read_file",arguments="{}"}}), false, false,
  json.encode({{functionCall={id="call_1",name="read_file",args={}}}}))
assert(signatureError)

local unexpectedToolCall
client.sendStream({{role="user",content="Summarize"}}, {
  disableTools=true, onError=function(err) unexpectedToolCall = err end,
})
requests[#requests].complete("", json.encode({{id="call",name="write_file",arguments="{}"}}), false, false)
assert(unexpectedToolCall)
local apiError = json.encode({ type="error", error={}, request_id="req_1" })
local compatibleCatalog = json.encode({ data={{ id="relay-model" }} })
assert(ModelProtocol.parseModelIds(apiError, "anthropic") == nil)
assert(ModelProtocol.parseModelIds(apiError, "chat") == nil)
assert(ModelProtocol.parseModelIds(compatibleCatalog, "gemini")[1] == "relay-model")
assert(ModelProtocol.parseModelIds(json.encode({ data={ status="not-a-model" } }), "gemini") == nil)

local ContextManager = require("mods.agent.ContextManager")
ContextManager.configure({ getContextLength=function() return 5000 end, getMaxTokens=function() return 500 end,
  getSystemPrompt=function() return "system" end,
  sendStream=function(_, options) options.onDone("truncated summary", true) end })
local history = {{ role="user", content="original" }, { role="assistant", content="answer" },
  { role="user", content="next" }}
local summaryCalled = false
ContextManager.buildCompressedApiMessages(history, function(messages, compressed, replacement)
  summaryCalled = true
  assert(not compressed and replacement == nil and contains(messages, "original"))
  assert(not contains(messages, "truncated summary"))
end, true)
assert(summaryCalled)
print("ALL-PASS model protocols, tool continuation, connection validation and incomplete results")
