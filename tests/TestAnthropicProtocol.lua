local assets = ASSETS or 'legacy/app/src/main/assets/'
package.path = assets .. '?.lua;' .. package.path
local protocol = require('mods.agent.AnthropicProtocol')

local relay = 'https://relay.example/team/anthropic/v1/messages/?beta=true&marker=%2F#ignored'
local scope = 'anthropic:endpoint:model:profile'
assert(protocol.endpoint('https://api.anthropic.com/', 'claude', true) == 'https://api.anthropic.com/v1/messages')
assert(protocol.endpoint(relay, 'alias', false) == 'https://relay.example/team/anthropic/v1/messages?beta=true&marker=%2F')
assert(protocol.endpoint('https://relay.example/team/v1/chat/completions') == 'https://relay.example/team/v1/messages')
assert(protocol.modelsEndpoint(relay) == 'https://relay.example/team/anthropic/v1/models?beta=true&marker=%2F')
assert(protocol.endpoint('https://relay.example/prefix/v2beta') == 'https://relay.example/prefix/v2beta/messages')
assert(protocol.modelsEndpoint('https://api.anthropic.com/v1/models?limit=8') == 'https://api.anthropic.com/v1/models?limit=8')
for _, url in ipairs({ 'https://api.anthropic.com', relay }) do
  local headers = protocol.requestHeaders(url, 'test-key')
  assert(headers['x-api-key'] == 'test-key' and headers['anthropic-version'] == '2023-06-01')
  assert(headers['Content-Type'] == 'application/json' and headers.Authorization == nil)
end

local ids = protocol.parseModelIds({ data = { { id = 'z-model' }, { id = 'a-model' }, { id = 'z-model' }, { id = 123 } } })
assert(table.concat(ids, ',') == 'a-model,z-model')
assert(#protocol.parseModelIds({ data = {}, has_more = false }) == 0)
assert(protocol.parseModelIds({ data = { unexpected = true } }) == nil)
assert(protocol.parseModelIds({ type = 'error', data = { { id = 'fake' } } }) == nil)
assert(protocol.isResponse({ type = 'message', role = 'assistant', id = 'msg_a', model = 'claude',
  stop_reason = 'end_turn', content = { { type = 'text', text = 'Hello' } } }))
assert(protocol.isResponse({ type = 'message', role = 'assistant', id = 'msg_a', model = 'claude',
  stop_reason = 'max_tokens', content = {} }))
assert(not protocol.isResponse('<html>Landing page</html>'))
assert(not protocol.isResponse({ type = 'error', error = { message = 'Invalid key' } }))
assert(not protocol.isResponse({ object = 'chat.completion', choices = {} }))
assert(not protocol.isResponse({ type = 'message', role = 'assistant', content = 'unexpected' }))

local function tool(name)
  return { type = 'function', ['function'] = { name = name, description = 'Example tool',
    parameters = { type = 'object', properties = { path = { type = 'string' } } } }, internal = 'local' }
end

local model = 'claude-sonnet-4-5-20250929'
local cfg = {
  getModel = function() return model end,
  getMaxTokens = function() return 512 end,
  getTemperature = function() return 1.6 end,
  getBuiltinTools = function() return { tool('read_file') } end,
  getMcpTools = function() return { tool('list_files') } end,
}

local empty = protocol.buildRequest(cfg, { { role = 'system', content = 'Rules' }, { role = 'developer', content = 'Details' } })
assert(empty.system == 'Rules\n\nDetails' and empty.stream == true and empty.model == model)
assert(empty.max_tokens == 512 and empty.temperature == 1)
assert(#empty.messages == 1 and empty.messages[1].role == 'user' and empty.messages[1].content ~= '')
assert(#empty.tools == 2 and empty.tools[1].name == 'read_file' and empty.tools[2].name == 'list_files')
assert(empty.tools[1].input_schema.properties.path.type == 'string'
  and empty.tools[1].internal == nil and empty.tools[1].type == nil)

local prefill = protocol.buildRequest(cfg, { { role = 'assistant', content = 'Partial' } },
  { maxTokens = 16, builtinTools = { tool('find_file') } })
assert(prefill.max_tokens == 16 and #prefill.tools == 1 and prefill.tools[1].name == 'find_file')
assert(prefill.messages[1].role == 'user' and prefill.messages[2].content == 'Partial'
  and prefill.messages[3].role == 'user')
model = 'claude-sonnet-4-6'
assert(protocol.buildRequest(cfg, {}, { disableTools = true }).temperature == 1)
model = 'vendor/claude-opus-4-7'
assert(protocol.buildRequest(cfg, {}, { disableTools = true }).temperature == nil)

-- Supply the desktop runner with the argument fixtures normally decoded by the app.
local savedJson, savedLuajava = json, luajava
luajava = nil
json = { decode = function(encoded)
  if encoded == '{}' then return {} end
  if encoded == '{"path":"main.lua"}' then return { path = 'main.lua' } end
  error('Unexpected argument fixture')
end }
local function history()
  return {
    { role = 'user', content = 'Read the files.' },
    { role = 'assistant', content = 'Checking both.', response_origin = scope,
      response_output = {
        { type = 'thinking', thinking = '', signature = 'opaque-signature', internal = 'local' },
        { type = 'redacted_thinking', data = 'opaque-data' },
        { type = 'text', text = 'Checking both.' },
        { type = 'tool_use', id = 'toolu_a', name = 'read_file', input = { path = 'main.lua' }, local_data = 'private' },
        { type = 'tool_use', id = 'toolu_b', name = 'list_files', input = {} },
      },
      tool_calls = {
        { id = 'toolu_a', ['function'] = { name = 'read_file', arguments = '{"path":"main.lua"}' } },
        { id = 'toolu_b', ['function'] = { name = 'list_files', arguments = '{}' } },
      },
    },
    { role = 'tool', tool_call_id = 'toolu_b', content = 'Not permitted', tool_ok = false, internal = 'local' },
    { role = 'tool', tool_call_id = 'toolu_a', content = 'Hello from Lua', tool_ok = true },
  }
end

local original = history()
local request = protocol.buildRequest(cfg, original, {}, scope)
assert(#request.messages == 3 and request.messages[2].role == 'assistant' and request.messages[3].role == 'user')
local output, results = request.messages[2].content, request.messages[3].content
assert(#output == 5 and output[1].thinking == '' and output[1].signature == 'opaque-signature')
assert(output[1].internal == nil and output[2].data == 'opaque-data' and output[3].text == 'Checking both.')
assert(output[4].id == 'toolu_a' and output[4].input.path == 'main.lua' and output[4].local_data == nil)
assert(output[5].id == 'toolu_b' and next(output[5].input) == nil)
assert(#results == 2 and results[1].type == 'tool_result' and results[1].tool_use_id == 'toolu_a')
assert(results[1].content == 'Hello from Lua' and results[1].is_error == nil)
assert(results[2].tool_use_id == 'toolu_b' and results[2].content == 'Not permitted' and results[2].is_error == true)
assert(results[2].internal == nil and original[3].internal == 'local' and original[2].response_output[1].internal == 'local')
output[4].input.path = 'changed.lua'
assert(original[2].response_output[4].input.path == 'main.lua')

local function portable(messages, origin, callbacks)
  local body = protocol.buildRequest(cfg, messages, callbacks, origin)
  assert(body.messages[2].role == 'assistant' and body.messages[2].content == 'Checking both.')
  assert(body.messages[3].role == 'user' and body.messages[3].content:find('Not permitted', 1, true))
  for _, message in ipairs(body.messages) do assert(type(message.content) == 'string') end
  return body
end

portable(original, 'other-endpoint:model:profile')
assert(portable(original, scope, { disableTools = true }).tools == nil)
local partial = history()
table.remove(partial, 4)
portable(partial, scope)
local mismatched = history()
mismatched[2].response_output[4].input.path = 'wrong.lua'
portable(mismatched, scope)
local reordered = history()
local blocks = reordered[2].response_output
blocks[4], blocks[5] = blocks[5], blocks[4]
portable(reordered, scope)
local unsupported = history()
unsupported[2].response_output[2] = { type = 'unrecognized_block', data = 'private' }
portable(unsupported, scope)
local emptyText = history()
table.insert(emptyText[2].response_output, 1, { type = 'text', text = '' })
local emptyTextRequest = protocol.buildRequest(cfg, emptyText, {}, scope)
assert(emptyTextRequest.messages[3].content[1].tool_use_id == 'toolu_a')

json, luajava = savedJson, savedLuajava
print('ALL-PASS Anthropic Messages encoding, discovery, scoped replay and portable history')
