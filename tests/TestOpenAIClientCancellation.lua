local assets = ASSETS or "legacy/app/src/main/assets/"
local retryTimer, removedTimer
package.loaded["mods.agent.TaskRuntime"] = { scheduleTimeout = function(_, callback)
  retryTimer = callback
  return function() removedTimer = true end
end }
json = { encode = function() return "{}" end }
local errors, chunks, done, retries = 0, 0, 0, 0
local requests = {}
local client = assert(loadfile(assets .. "mods/agent/OpenAIClient.lua"))()
client.configure({
  getApiKey = function() return "key" end,
  getApiUrl = function() return "https://example.com/v1" end,
  getModel = function() return "model" end,
  getRetryCount = function() return retries end,
  getHttpClient = function() return {
    openModelStream = function(_, _, _, protocol, chunk, complete)
      assert(protocol == "chat")
      local request = { onChunk = chunk, onDone = complete, cancelled = 0 }
      requests[#requests + 1] = request
      return { cancel = function() request.cancelled = request.cancelled + 1 end }
    end,
  } end,
})
local function callbacks()
  return {
    onError = function() errors = errors + 1 end,
    onChunk = function() chunks = chunks + 1 end,
    onDone = function() done = done + 1 end,
  }
end
local handle = client.sendStream({}, callbacks())
assert(type(handle) == "table" and type(handle.cancel) == "function")
local sibling = client.sendStream({}, callbacks())
handle.cancel(); handle.cancel()
requests[1].onChunk("late"); requests[1].onDone("late")
assert(requests[1].cancelled == 1 and requests[2].cancelled == 0 and errors == 1 and chunks == 0 and done == 0)
requests[2].onDone("answer")
client.sendStream({}, callbacks())
sibling.cancel()
assert(requests[3].cancelled == 0 and done == 1)
client.cancelPending()
assert(requests[3].cancelled == 1 and errors == 2)
print("PASS exact cancellation suppresses late events and preserves sibling requests")

retries = 1
local waiting = client.sendStream({}, callbacks())
requests[4].onDone("HTTP 503", nil, true)
requests[4].onDone("duplicate")
assert(retryTimer and done == 1)
waiting.cancel()
assert(removedTimer and errors == 3)
retryTimer()
assert(#requests == 4, "cancelled retry started another request")
print("PASS cancellation while waiting for retry prevents a new transport")

local current, reason = true
client.sendStream({}, {
  validateRequest = function() return current end,
  onError = function(_, errorInfo) reason = errorInfo.code end,
})
requests[5].onDone("HTTP 503", nil, true)
current = false
retryTimer()
assert(reason == "context_changed" and #requests == 5, "retired tool scope was reused during a network retry")
print("PASS transport retry rechecks the frozen request's current access")
print("ALL-PASS")
