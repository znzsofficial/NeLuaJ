-- Exercise the model client and serializers together without provider keys or network.
local values, nextToken, wireFixture = {}, 0, false
local function encodeFixture(value)
  if type(value) == "string" then
    return '"' .. value:gsub('[%z\1-\31\\"]', function(char)
      return string.format("\\u%04x", char:byte())
    end) .. '"'
  end
  if type(value) ~= "table" then return tostring(value) end
  local members = {}
  if #value > 0 then
    for index, item in ipairs(value) do members[index] = encodeFixture(item) end
    return "[" .. table.concat(members, ",") .. "]"
  end
  for key, item in pairs(value) do members[#members + 1] = encodeFixture(tostring(key)) .. ":" .. encodeFixture(item) end
  table.sort(members)
  return "{" .. table.concat(members, ",") .. "}"
end
json = {
  encode = function(value)
    local payload
    if wireFixture then
      payload = encodeFixture(value)
    else
      nextToken = nextToken + 1
      payload = "fixture:" .. nextToken
    end
    values[payload] = value
    return payload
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
      encoded = body, protocol = protocol, onChunk = onChunk, complete = complete }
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

local originalCfg, originalProtocol, originalProvider, originalUrl = cfg, protocol, providerId, apiUrl
cfg = {}
for name, getter in pairs(originalCfg) do cfg[name] = getter end
client.configure(cfg)
wireFixture = true
cfg.getContextLength = function() return 701 end
cfg.estimateTokens = function(encoded) return #encoded end
cfg.getModel = function() return protocol == "chat" and "gpt-5-mini" or "test-model" end
local function mcpTool(name, schema)
  return { type = "function", ["function"] = { name = name, parameters = { type = "object", properties = { item = schema } } } }
end
local supported, unsupported = "mcp__a__supported", "mcp__a__unsupported"
local mcpTools = { mcpTool(supported, { type = "string", description = "frozen schema" }),
  mcpTool(unsupported, { type = { "string", "null" } }) }
local opaque = {}
local history = {{role="system",content="Budget input"}, {role="user",content="你好, hello"}}
local usageByProtocol = {
  chat = { prompt_tokens = 18, completion_tokens = 4 },
  responses = { input_tokens = 18, output_tokens = 4 },
  anthropic = { input_tokens = 18, output_tokens = 4, cache_creation_input_tokens = 5, cache_read_input_tokens = 7 },
  gemini = { promptTokenCount = 18, candidatesTokenCount = 4, cachedContentTokenCount = 7 },
}
local numericKeyArguments = ' {"1":"one","2":null} '
-- The Java-to-Lua JSON bridge can project numeric object keys as Lua indices.
values[numericKeyArguments] = { "one", "projected" }
for _, fixture in ipairs(fixtures) do
  protocol, providerId, apiUrl = fixture.protocol, "estimate-provider", fixture.root
  local snapshot = client.captureRequest({ mcpTools = mcpTools, maxTokens = 700, mcpSnapshot = opaque })
  local usage = assert(client.estimateRequestUsage(history, snapshot))
  local withoutTools = assert(client.estimateRequestUsage(history, client.captureRequest({ disableTools = true, maxTokens = 701 })))
  assert(snapshot.mcpSnapshot == opaque and usage.protocol == protocol)
  assert(usage.contextLength == 701 and usage.maxTokens == 700 and usage.budget == 1 and usage.used > withoutTools.used)
  assert(usage.advertisedTools.read_file and usage.advertisedTools[supported])
  assert((usage.advertisedTools[unsupported] == true) == (protocol ~= "gemini"))
  assert(next(withoutTools.advertisedTools) == nil and withoutTools.budget == 0)
  local prepared, emitted, reported
  client.sendStream(history, { requestSnapshot = snapshot, disableTools = true, maxTokens = 1, onError = error,
    onPrepared = function(value)
      prepared = value
      assert(value.advertisedTools[supported])
      value.advertisedTools[supported] = false
    end,
    onUsage = function(value) reported = value end,
    onToolCalls = function(calls, _, _, _, _, names)
      assert(calls[1].name == supported and calls[1].arguments == numericKeyArguments)
      emitted = names
    end,
  })
  local request = requests[#requests]
  local actualMax = request.body.max_output_tokens or request.body.max_completion_tokens or request.body.max_tokens
    or (request.body.generationConfig and request.body.generationConfig.maxOutputTokens)
  assert(actualMax == 700 and prepared.used == #request.encoded and prepared.used == usage.used and prepared.budget == usage.budget)
  local raw = fixture.raw and fixture.raw("call_numeric")
  request.complete("", json.encode({{id="call_numeric",name=supported,arguments=numericKeyArguments}}), false, false,
    raw and json.encode(raw), nil, json.encode(usageByProtocol[protocol]))
  assert(emitted and emitted[supported] and emitted.read_file and emitted[unsupported] == usage.advertisedTools[unsupported])
  assert(reported and reported.protocol == protocol and reported.input_tokens == 18
    and reported.output_tokens == 4 and reported.used == nil)
  if protocol == "anthropic" then assert(reported.cache_creation_input_tokens == 5 and reported.cache_read_input_tokens == 7) end
  if protocol == "gemini" then assert(reported.cache_read_input_tokens == 7) end
  print("PASS request budget, wire declarations and provider usage: " .. protocol)
end
assert(ModelProtocol.parseUsage(json.encode({ unrelated = 1 }), "responses") == nil)

protocol, apiUrl = "chat", "https://relay.example/v1"
local legacy = {{role="user",content="Read"},
  {role="assistant",legacy_function_call=true,tool_calls={{id="legacy",["function"]={name="read_file",arguments="{}"}}}},
  {role="tool",tool_call_id="legacy",content="done"}}
local legacyUsage = assert(client.estimateRequestUsage(legacy, client.captureRequest()))
assert(legacyUsage.advertisedTools.read_file)

local TaskRuntime = require("mods.agent.TaskRuntime")
local originalSchedule = TaskRuntime.scheduleTimeout
local scheduledRetry
TaskRuntime.scheduleTimeout = function(_, action)
  assert(not scheduledRetry)
  scheduledRetry = action
  return function() end
end
local override = { protocol="chat", model="frozen-model", providerId="frozen-provider", url="https://api.openai.com/v1",
  key="frozen-key", contextLength=400, maxTokens=399 }
cfg.getRetryCount = function() return 1 end
local snapshot = client.captureRequest({ modelOverride = override, builtinTools = mcpTools, mcpTools = {
  mcpTool("mcp__replacement_must_not_add", { type = "string" }),
} })
override.model, override.providerId, override.key, override.contextLength = "changed", "changed", "changed", 500
mcpTools[1]["function"].parameters.properties.item.description = "changed schema"
mcpTools[1]["function"].name = "changed name"
client.configure(setmetatable({}, { __index = function() error("read live config after capture") end }))
local frozenUsage = assert(client.estimateRequestUsage(history, snapshot))
assert(frozenUsage.budget == 1 and frozenUsage.advertisedTools[supported] and not frozenUsage.advertisedTools.read_file)
assert(not frozenUsage.advertisedTools.mcp__replacement_must_not_add and snapshot.providerId == "frozen-provider")
local frozenDone
client.sendStream(history, { requestSnapshot = snapshot, onError = error, onDone = function(text) frozenDone = text end })
local frozenRequest = requests[#requests]
assert(frozenRequest.url == "https://api.openai.com/v1/chat/completions" and frozenRequest.headers.Authorization == "Bearer frozen-key")
assert(frozenRequest.body.model == "frozen-model" and frozenRequest.body.max_tokens == 399 and frozenRequest.body.temperature == 0.7)
assert(contains(frozenRequest.body, "frozen schema") and not contains(frozenRequest.body, "changed schema"))
frozenRequest.complete("HTTP 503", nil, true)
assert(scheduledRetry)
scheduledRetry()
local retry = requests[#requests]
assert(retry ~= frozenRequest and retry.encoded == frozenRequest.encoded)
retry.complete("done", nil, false)
assert(frozenDone == "done")
scheduledRetry = nil
client.configure(cfg)

local errors = 0
local function reject(text, detail, metadata, overflow)
  local count = #requests
  client.sendStream(history, { onRetry = function() error("rejection unexpectedly retried") end, onError = function(message, info)
    errors = errors + 1
    assert(message:find(text, 1, true) and not message:find(apiKey, 1, true))
    if overflow then assert(info and info.code == "context_overflow") else assert(info == nil) end
  end })
  requests[#requests].complete(text, detail, true, nil, nil, nil, metadata)
  assert(#requests == count + 1 and scheduledRetry == nil)
end
reject("HTTP 400", json.encode({error={code="context_length_exceeded", message=apiKey}}), nil, true)
reject("ERROR: provider rejected context", nil, json.encode({type="context_window_exceeded"}), true)
assert(errors == 2)
reject("ERROR: provider rejected input", nil,
  json.encode({type="invalid_request_error",message="prompt is too long: 2,001 tokens > 2,000 maximum"}), true)
assert(not ModelProtocol.isContextOverflow("ERROR: provider rejected input", nil,
  json.encode({type="invalid_request_error",message="Invalid tool schema"})))
reject("HTTP 413", "Request entity too large", nil, false)
reject("HTTP 401", "Context window exceeded", nil, false)
reject("HTTP 422", json.encode({error={message="Invalid tool schema"}, other="context window exceeded"}), nil, false)
reject("HTTP 400", json.encode({error={message="Invalid field 'context length exceeded'"}}), nil, false)
reject("HTTP 413", "Context length exceeded: request is too large for the model", nil, true)
reject("HTTP 400", json.encode({error={message="The input token count (2000) exceeds the maximum number of tokens allowed (1000)."}}), nil, true)
reject("HTTP 422", json.encode({type="error",error={type="invalid_request_error",message="prompt is too long: 2,001 tokens > 2,000 maximum"}}), nil, true)
assert(errors == 10)
TaskRuntime.scheduleTimeout = originalSchedule

local assistantAnswer, invalidArguments
client.sendStream(history, { onError = error, onDone = function(text) assistantAnswer = text end })
requests[#requests].complete("ERROR: context window exceeded", nil, false)
assert(assistantAnswer == "ERROR: context window exceeded")
client.sendStream(history, { onToolCalls = function() error("invalid arguments dispatched") end,
  onError = function(message) invalidArguments = message end })
requests[#requests].complete("", json.encode({{name=supported,arguments="[]"}}), false)
assert(invalidArguments)
do
  local snapshot = client.captureRequest()
  snapshot.normalizeToolName = function() error("invalid normalization: " .. apiKey) end
  local failures, dispatched = 0, false
  local handle = client.sendStream(history, {
    requestSnapshot = snapshot,
    onToolCalls = function() dispatched = true end,
    onError = function(message)
      assert(not message:find(apiKey, 1, true))
      failures = failures + 1
    end,
  })
  local complete = requests[#requests].complete
  complete("", json.encode({{id = "bad-parser", name = supported, arguments = "{}"}}), false)
  complete("late", nil, false)
  handle.cancel()
  assert(failures == 1 and not dispatched and handle.finished, "parser exception must settle the request exactly once")
end
cfg.getContextLength, cfg.getMaxTokens = nil, nil
local defaults = client.captureRequest({ disableTools = true })
assert(defaults.contextLength == 1024576 and defaults.maxTokens == 65536)
cfg, protocol, providerId, apiUrl = originalCfg, originalProtocol, originalProvider, originalUrl
client.configure(cfg)
wireFixture = false
print("PASS frozen routing, retry and tool schemas; reliable overflow classification; raw arguments")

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
