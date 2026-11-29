local Gemini = require("mods.agent.GeminiProtocol")
local Support = require("mods.agent.NativeProtocolSupport")

local function equals(actual, expected)
  assert(actual == expected, "expected " .. tostring(expected) .. ", got " .. tostring(actual))
end

local official = "https://generativelanguage.googleapis.com"
local relay = "https://relay.example/tenant/v1"
equals(Gemini.endpoint(official, "models/gemini-3-flash", true),
  official .. "/v1beta/models/gemini-3-flash:streamGenerateContent?alt=sse")
equals(Gemini.endpoint(relay .. "/models/old:generateContent/?route=x%26y&alt=json&%6Bey=old#local",
  "vendor/model", true), relay .. "/models/vendor%2Fmodel:streamGenerateContent?route=x%26y&alt=sse")
equals(Gemini.endpoint(relay .. "/models?x=1&%61lt=sse&x=2", "gemini-3-flash", false),
  relay .. "/models/gemini-3-flash:generateContent?x=1&x=2")
equals(Gemini.modelsEndpoint(relay .. "/models/gemini-3-flash:streamGenerateContent?alt=sse&pageSize=10&key=old"),
  relay .. "/models?pageSize=10")
equals(Gemini.modelsEndpoint(official .. "/v1beta/?alt=json"), official .. "/v1beta/models?alt=json")
equals(Gemini.modelsEndpoint("https://relay.example/custom"), "https://relay.example/custom/v1beta/models")
local headers = Gemini.requestHeaders(relay, "example-key")
equals(headers["x-goog-api-key"], "example-key")
equals(headers["Content-Type"], "application/json")
equals(headers.Authorization, nil)

local modelIds = Gemini.parseModelIds({ models = {
  { name = "relay-z" },
  { name = "models/gemini-a", supportedGenerationMethods = { "generateContent", "countTokens" } },
  { name = "models/embedding-x", supportedGenerationMethods = { "embedContent" } },
  { name = "gemini-a" },
  { name = "models/gemini-b", supportedGenerationMethods = { "streamGenerateContent" } },
} })
equals(table.concat(modelIds, ","), "gemini-a,gemini-b,relay-z")
equals(Gemini.parseModelIds({ data = {{ id = "other" }} }), nil)
equals(Gemini.parseModelIds({ models = { name = "not an array" } }), nil)
equals(Gemini.parseModelIds({ models = {{ id = "not a Gemini resource" }} }), nil)
equals(Gemini.parseModelIds({ error = "failed", models = {} }), nil)
equals(#Gemini.parseModelIds({ models = {} }), 0)

assert(Gemini.isResponse({ candidates = {{ content = { role = "model", parts = {{ text = "yes" }} },
  finishReason = "STOP" }} }))
assert(Gemini.isResponse({ candidates = {{ finishReason = "MAX_TOKENS" }} }))
assert(not Gemini.isResponse({ error = { message = "failed" }, candidates = {{ finishReason = "STOP" }} }))
assert(not Gemini.isResponse({ promptFeedback = { blockReason = "SAFETY" }, candidates = {{ finishReason = "STOP" }} }))
assert(not Gemini.isResponse({ candidates = {{ finishReason = "SAFETY" }} }))
assert(not Gemini.isResponse({ candidates = {{ content = { parts = {{ differentProtocol = true }} } }} }))
assert(not Gemini.isResponse({ candidates = {{}} }))
assert(not Gemini.isResponse({ choices = {{ message = { content = "hello" } }} }))
assert(not Gemini.isResponse("<html>gateway error</html>"))

local function tool(name, parameters)
  return { type = "function", approval = "always_confirm", ["function"] = {
    name = name, description = "Test declaration " .. name, parameters = parameters,
  } }
end

local originalSchema = { type = "object", additionalProperties = false, required = { "items" }, properties = {
  items = { type = "array", items = { type = "object", properties = {
    kind = { type = "string", enum = { "a", "b" }, examples = { "a" } },
  } } },
} }
local cfg = {
  getModel = function() return "gemini-3-flash" end,
  getMaxTokens = function() return 4096 end,
  getTemperature = function() return 0.7 end,
  getBuiltinTools = function() return { tool("inspect", originalSchema), tool("noop") } end,
  getMcpTools = function()
    return { tool("mcp__server__scan", { type = "object", properties = { query = { type = "string" } } }),
      tool("unsupported_shape", { type = "object", properties = { ref = { ["$ref"] = "#/$defs/data" } } }),
      tool("unknown_properties", { type = "object", properties = { open = { type = "object" } } }) }
  end,
}

local body = Gemini.buildRequest(cfg, {
  { role = "system", content = "System instruction." },
  { role = "developer", content = "Developer instruction." },
  { role = "user", content = {{ type = "text", text = "First question" }} },
  { role = "assistant", content = "A reply." },
  { role = "user", content = "Second question" },
}, { maxTokens = 42 })
equals(body.systemInstruction.parts[1].text, "System instruction.\n\nDeveloper instruction.")
equals(body.generationConfig.maxOutputTokens, 42)
equals(body.generationConfig.temperature, 0.7)
equals(body.stream, nil)
equals(body.model, nil)
equals(body.contents[1].role, "user")
equals(body.contents[1].parts[1].text, "First question")
equals(body.contents[2].role, "model")
equals(body.contents[3].parts[1].text, "Second question")
local declarations = body.tools[1].functionDeclarations
equals(#declarations, 3)
local parameters = declarations[1].parameters
equals(declarations[1].name, "inspect")
equals(declarations[1].approval, nil)
equals(parameters.type, "OBJECT")
equals(parameters.additionalProperties, nil)
equals(parameters.required[1], "items")
equals(parameters.properties.items.type, "ARRAY")
local kind = parameters.properties.items.items.properties.kind
equals(kind.type, "STRING")
equals(kind.enum[2], "b")
equals(kind.examples, nil)
equals(originalSchema.properties.items.type, "array")
equals(declarations[2].parameters, nil)
equals(declarations[3].name, "mcp__server__scan")
equals(body.toolConfig.functionCallingConfig.mode, "AUTO")
body = Gemini.buildRequest(cfg, {}, { builtinTools = { tool("only_this_tool") } })
equals(#body.tools[1].functionDeclarations, 1)
equals(body.tools[1].functionDeclarations[1].name, "only_this_tool")
equals(body.contents[1].role, "user")
assert(body.contents[1].parts[1].text ~= "")

local origin = "gemini/original-model"
local arguments = '{"items":[{"kind":"a"}],"empty":[],"unset":null}'
local function toolHistory()
  local parts = {
    { thought = true, text = "Reasoning", thoughtSignature = "reasoning-signature" },
    { thoughtSignature = "call-signature", functionCall = {
      name = "inspect", id = "wire-1", args = { items = {{ kind = "a" }}, empty = {} },
    } },
    { text = "Inspecting both." },
    { functionCall = { name = "inspect", args = { items = {{ kind = "b" }} } } },
    { text = "", thoughtSignature = "text-signature" },
  }
  return {
    { role = "user", content = "Inspect two things." },
    { role = "assistant", content = "Inspecting both.", response_output = parts, response_origin = origin,
      tool_calls = {
        { id = "wire-1", ["function"] = { name = "inspect", arguments = arguments } },
        { id = "gemini_call_2", ["function"] = { name = "inspect", arguments = '{"items":[{"kind":"b"}]}' } },
      } },
    -- Results can complete out of order, including results of same-name calls.
    { role = "tool", content = "error for B", tool_call_id = "gemini_call_2", tool_ok = false },
    { role = "tool", content = "success for A", tool_call_id = "wire-1", tool_ok = true },
  }
end

local history = toolHistory()
local originalArgumentObject = Support.argumentObject
local argumentInputs = {}
Support.argumentObject = function(raw, fallback)
  argumentInputs[#argumentInputs + 1] = raw
  return fallback
end
body = Gemini.buildRequest(cfg, history, {}, origin)
Support.argumentObject = originalArgumentObject
equals(argumentInputs[1], arguments)
equals(argumentInputs[2], history[2].tool_calls[2]["function"].arguments)
equals(#body.contents, 3)
equals(body.contents[2].role, "model")
local modelParts = body.contents[2].parts
equals(#modelParts, 5)
equals(modelParts[1].thoughtSignature, "reasoning-signature")
equals(modelParts[1].thought, true)
equals(modelParts[2].thoughtSignature, "call-signature")
equals(modelParts[2].functionCall.id, "wire-1")
assert(modelParts[2].functionCall ~= history[2].response_output[2].functionCall)
equals(modelParts[3].text, "Inspecting both.")
equals(modelParts[4].functionCall.id, nil)
equals(modelParts[4].functionCall.args.items[1].kind, "b")
equals(modelParts[5].text, "")
equals(modelParts[5].thoughtSignature, "text-signature")
equals(body.contents[3].role, "user")
local responses = body.contents[3].parts
equals(#responses, 2)
equals(responses[1].functionResponse.name, "inspect")
equals(responses[1].functionResponse.id, "wire-1")
equals(responses[1].functionResponse.response.output, "success for A")
equals(responses[2].functionResponse.id, nil)
equals(responses[2].functionResponse.response.error, "error for B")

local idless = toolHistory()
idless[2].response_output[2].functionCall.id = nil
idless[2].tool_calls[1].id = "gemini_call_1"
idless[4].tool_call_id = "gemini_call_1"
body = Gemini.buildRequest(cfg, idless, {}, origin)
responses = body.contents[3].parts
equals(responses[1].functionResponse.id, nil)
equals(responses[2].functionResponse.id, nil)
equals(responses[1].functionResponse.response.output, "success for A")
equals(responses[2].functionResponse.response.error, "error for B")

history[5] = { role = "user", content = "A fresh request." }
body = Gemini.buildRequest(cfg, history, {}, origin)
equals(#body.contents, 4)
equals(#body.contents[3].parts, 2)
equals(body.contents[4].parts[1].text, "A fresh request.")

local function assertPortable(historyToCheck, callbacks, targetOrigin)
  local portable = Gemini.buildRequest(cfg, historyToCheck, callbacks, targetOrigin)
  equals(portable.contents[2].role, "model")
  equals(#portable.contents[2].parts, 1)
  equals(portable.contents[2].parts[1].text, "Inspecting both.")
  equals(portable.contents[2].parts[1].thoughtSignature, nil)
  equals(portable.contents[3].role, "user")
  assert(portable.contents[3].parts[1].text:find("error for B", 1, true))
  equals(portable.contents[3].parts[1].functionResponse, nil)
  return portable
end

assertPortable(toolHistory(), {}, "gemini/different-model")
assertPortable(toolHistory(), {}, nil)
local disabled = assertPortable(toolHistory(), { disableTools = true }, origin)
equals(disabled.tools, nil)
equals(disabled.toolConfig, nil)

local incomplete = toolHistory()
incomplete[4] = nil
assertPortable(incomplete, {}, origin)
local unsupported = toolHistory()
unsupported[2].response_output[1] = { inlineData = { data = "unsupported" }, thoughtSignature = "opaque" }
assertPortable(unsupported, {}, origin)
local misaligned = toolHistory()
misaligned[2].response_output[2].thoughtSignature = nil
misaligned[2].response_output[4].thoughtSignature = "call-signature"
assertPortable(misaligned, {}, origin)
local wrongId = toolHistory()
wrongId[2].response_output[2].functionCall.id = "wrong-id"
assertPortable(wrongId, {}, origin)

local originalJson = json
local sparseArgs = '{"items":[null,{"kind":"a"}]}'
local sparseProjection = { items = { [2] = { kind = "a" } } }
local persistedProjection = { items = { ["2"] = { kind = "a" } } }
local otherArgs = history[2].tool_calls[2]["function"].arguments
json = {
  decode = function(encoded)
    if encoded == sparseArgs then return sparseProjection end
    if encoded == otherArgs then return { items = {{ kind = "b" }} } end
    if encoded == "saved_sparse_fixture" then return persistedProjection end
    error("unexpected fixture")
  end,
  encode = function(decoded)
    equals(decoded, sparseProjection)
    return "saved_sparse_fixture"
  end,
}
local persisted = toolHistory()
persisted[2].response_output[2].functionCall.args = persistedProjection
persisted[2].tool_calls[1]["function"].arguments = sparseArgs
body = Gemini.buildRequest(cfg, persisted, {}, origin)
equals(body.contents[3].parts[1].functionResponse.response.output, "success for A")

idless[2].response_output[2].functionCall.args = { items = {{ kind = "b" }} }
idless[2].tool_calls[1]["function"].arguments = sparseArgs
assertPortable(idless, {}, origin)
json = originalJson

body = Gemini.buildRequest(cfg, {{ role = "assistant", content = "Earlier answer." }}, { disableTools = true })
equals(body.contents[1].role, "user")
equals(body.contents[2].parts[1].text, "Earlier answer.")
equals(body.contents[3].role, "user")
assert(body.contents[3].parts[1].text ~= "")

print("ALL-PASS")
