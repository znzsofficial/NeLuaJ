local assets = ASSETS or "legacy/app/src/main/assets/"
local callbacks, published, saved, refreshes, released
local function noop() end
local agent = {
  sendStream = function(_, options) callbacks = options end,
  cancelPendingRequest = noop, cancelPendingTools = noop,
  normalizeToolName = function(name) return name end,
  classifyParallelBatch = function() return nil end,
  shouldAutoApprove = function() return true end,
  isDestructiveTool = function() return false end,
  executeToolAsync = function(_, _, callback) callback("once", true); callback("twice", true) end,
  buildCompressedApiMessages = function() end,
  captureContextOptions = function(path, checkpoint)
    return { requestSnapshot = {}, mcpSnapshot = {}, checkpoint = checkpoint, projectPath = path }
  end,
}
package.loaded["mods.agent.AgentChat"] = agent
package.loaded["mods.agent.TodoManager"] = {}
package.loaded["mods.agent.SubagentRunner"] = { cancel = noop }
package.loaded["mods.utils.EditorUtil"] = {}
package.loaded["mods.agent.SessionState"] = assert(loadfile(assets .. "mods/agent/SessionState.lua"))()
package.loaded["mods.agent.AsyncScope"] = assert(loadfile(assets .. "mods/agent/AsyncScope.lua"))()
local Session = package.loaded["mods.agent.SessionState"]
local contracts = assert(loadfile(assets .. "mods/agent/Contracts.lua"))()
package.loaded["mods.agent.Contracts"] = contracts
json = { encode = function() return "{}" end, decode = function() return {} end }
res = { string = setmetatable({}, { __index = function(_, key) return key end }) }
activity = {}
luajava = { bindClass = function()
  return { acquire = noop, release = function() released = released + 1 end }
end }
local turn = assert(loadfile(assets .. "mods/agent/AgentTurn.lua"))()
local function options(render)
  return {
    saveHistory = function() saved = saved + 1 end,
    refreshMessageList = function() refreshes = refreshes + 1 end,
    isToolError = function() return false end,
    showToolConfirm = function() error("unexpected confirmation") end,
    onStreamChanged = render,
  }
end
local function reset(render)
  published, saved, refreshes, released = {}, 0, 0, 0
  turn.configure(options(render))
  turn.invalidate()
  Session.activate({ id = "conv", messages = { { role = "user", content = "hello" } } }, "/proj")
  turn.sendRaw(Session.messages(), false)
end

-- A UI callback receives copies, never the mutable runtime object.
reset(function(snapshot)
  if snapshot then
    published[#published + 1] = snapshot.text
    snapshot.text, snapshot.container = "UI mutation", {}
  end
end)
callbacks.onChunk("one")
assert(turn.activeStream().text == "one")
local snapshot = turn.activeStream()
snapshot.bubble, snapshot.textView, snapshot.render = {}, {}, noop
assert(turn.activeStream().bubble == nil and turn.activeStream().render == nil)
callbacks.onRetry()
assert(turn.activeStream().text == "")
callbacks.onChunk("two")
turn.rerenderStream()
assert(published[#published] == "two")
callbacks.onDone("two", false)
assert(Session.messages()[2].content == "two" and #Session.messages() == 2)
assert(turn.activeStream() == nil and not turn.isActive())
print("PASS stream snapshots are isolated and retries replace partial text")

-- No render hook is needed for request execution or persistence.
reset(nil)
callbacks.onChunk("headless")
callbacks.onDone("headless", false)
assert(Session.messages()[2].content == "headless" and saved > 0)
print("PASS request lifecycle works without a stream renderer")

-- Stop must not rely on a transport delivering a cancellation callback.
reset(nil)
callbacks.onChunk("partial")
local generation = turn.generation()
turn.requestStop()
assert(turn.generation() == generation)
assert(#Session.messages() == 2 and not turn.isActive() and turn.activeStream() == nil)
callbacks.onError("cancelled")
assert(#Session.messages() == 2)
assert(Session.messages()[2].content == "partial" and Session.messages()[2].continuation_state == "stopped")
assert(turn.activeStream() == nil)
print("PASS stop saves partial output")

reset(nil)
callbacks.onChunk("interrupted answer")
callbacks.onRetry()
assert(turn.activeStream().text == "")
turn.requestStop()
assert(Session.messages()[2].content == "interrupted answer" and not turn.isActive())
reset(nil)
callbacks.onChunk("discarded attempt")
callbacks.onRetry()
callbacks.onChunk("replacement")
turn.requestStop()
assert(Session.messages()[2].content == "replacement")
print("PASS stop during retry retains the last attempt without merging answers")

do
  reset(nil)
  local original = Session.messages()
  local wiring = options(nil)
  local writes, recorded, running = 0
  wiring.saveHistory = function(updates)
    writes = writes + 1
    recorded, running = Session.messages()[2], updates and updates.running
  end
  wiring.setConversationRunning = function() writes = writes + 1 end
  wiring.onTurnSettled = function()
    Session.activate({ id = "after-settle", messages = {} }, "/other")
  end
  turn.configure(wiring)
  callbacks.onDone("belongs to original", false)
  assert(writes == 1 and recorded == original[2] and running == false)
  assert(#Session.messages() == 0 and original[2].content == "belongs to original")
  turn.configure(options(nil))
end
print("PASS completion commits to its owner before settlement changes the active conversation")

turn.invalidate()
Session.activate({ id = "preparing", messages = { { role = "user", content = "prepare" } } }, "/proj")
local interruptedPreparation
agent.buildCompressedApiMessages = function(_, done) interruptedPreparation = done end
turn.send(false, "prepare")
turn.requestStop()
assert(Session.messages()[2].continuation_state == "stopped" and not turn.isActive())
interruptedPreparation(Session.messages())
assert(#Session.messages() == 2 and turn.activeStream() == nil)
print("PASS stopping before streaming leaves a resumable turn and rejects late preparation")

-- Switching contexts invalidates every callback from the old request.
reset(nil)
local old = callbacks
turn.invalidate()
Session.activate({ id = "next", messages = { { role = "user", content = "new conversation" } } }, "/proj")
turn.sendRaw(Session.messages(), false)
local current = turn.activeStream().id
old.onChunk("stale")
old.onDone("stale", false)
old.onError("stale error")
assert(#Session.messages() == 1 and turn.activeStream().id == current and turn.activeStream().text == "")
callbacks.onDone("current", false)
assert(Session.messages()[2].content == "current")
print("PASS invalidated request cannot modify the new conversation")

reset(nil)
old = callbacks
Session.activate({ id = "other", messages = { { role = "user", content = "other" } } }, "/proj")
old.onChunk("stale")
old.onDone("stale", false)
assert(#Session.messages() == 1 and Session.messages()[1].content == "other")
print("PASS session change rejects callbacks without waiting for generation")

reset(nil)
old = callbacks
Session.activate({ id = "rebound", messages = { { role = "user", content = "other" } } }, "/proj")
turn.sendRaw(Session.messages(), false)
current = turn.activeStream().id
old.onDone("previous session", false)
assert(turn.isActive() and turn.activeStream().id == current and #Session.messages() == 1)
callbacks.onDone("rebound response", false)
assert(Session.messages()[2].content == "rebound response")
print("PASS a new request in another session cannot revive an old callback in the same generation")

reset(function(snapshot)
  if snapshot then published[#published + 1] = snapshot.text end
end)
callbacks.onChunk("alive")
turn.configure(options(function(snapshot)
  if snapshot then published[#published + 1] = "reopen:" .. snapshot.text end
end))
turn.rerenderStream()
assert(published[#published] == "reopen:alive")
print("PASS reopening the panel receives the active stream again")

reset(nil)
callbacks.onToolCalls({ { id = "call-1", name = "read_file", arguments = "{}" } }, "")
local toolCount = 0
for _, message in ipairs(Session.messages()) do
  if message.role == "tool" then
    toolCount = toolCount + 1
    assert(message.content == "once")
  end
end
assert(toolCount == 1)
print("PASS a repeated tool callback does not append a second result")

local ok, err = pcall(turn.configure, {})
assert(not ok and tostring(err):find("saveHistory", 1, true))
local bad = options(nil)
bad.onStremChanged = noop
ok, err = pcall(turn.configure, bad)
assert(not ok and tostring(err):find("onStremChanged", 1, true))
bad = options(nil); bad.saveHistory = true
assert(not pcall(turn.configure, bad))
-- A rejected reconfiguration must not destroy the last valid wiring.
turn.sendRaw(messages, false)
callbacks.onDone("still wired", false)
assert(Session.messages()[#Session.messages()].content == "still wired")
print("PASS invalid callback contracts fail before replacing live hooks")
turn.invalidate()
local partial = { role = "assistant", content = "partial", continuation_state = "stopped" }
Session.activate({ id = "continue", messages = { { role = "user", content = "question" }, partial } }, "/proj")
local requestHistory, compressionDone
agent.buildCompressedApiMessages = function(history, callback)
  requestHistory, compressionDone = history, callback
end
turn.send(true)
partial.continuation_state = nil
assert(requestHistory[2] ~= partial and requestHistory[2].continuation_state == "stopped")
compressionDone(requestHistory, false)
callbacks.onDone("continued", false)
print("PASS asynchronous continuation snapshots survive clearing the UI marker")

-- Recovery actions use real APIs, keep request-only editor context off disk,
-- and do not discard the error card when forced compression is unavailable.
turn.invalidate()
local request = { role = "user", content = "original", request_error = "HTTP 500" }
Session.activate({ id = "retry", messages = { request } }, "/proj")
local sent
agent.sendStream = function(history, opts) sent, callbacks = history, opts end
local payload = { { role = "user", content = "original + editor context" } }
assert(turn.retry(payload))
assert(sent == payload and request.request_error == nil)
assert(Session.messages()[1].content == "original")
assert(not turn.retry(payload), "active requests cannot be retried twice")
callbacks.onError("context too long")
local originalError = request.request_error
assert(turn.retryPayloadFor(request) == payload)
local compressor
agent.buildCompressedApiMessages = function(history, cb, force)
  assert(history == payload and force == true)
  compressor = cb
end
assert(turn.compressAndRetry(payload))
compressor(payload, false)
assert(not turn.isActive() and request.request_error == originalError)
assert(turn.compressAndRetry(payload))
local compact = { { role = "user", content = "summary + latest request" } }
compressor(compact, true)
assert(sent == compact and request.request_error == nil)
assert(Session.messages()[1] == request and request.content == "original")
callbacks.onDone("recovered", false)
assert(Session.messages()[2].content == "recovered")
print("PASS retry and forced compression preserve request context and conversation ownership")

turn.invalidate()
assert(turn.compressAndRetry(payload))
local expiredCompression, oldSent = compressor, sent
turn.invalidate()
Session.activate({ id = "new", messages = { { role = "user", content = "new" } } }, "/proj")
expiredCompression(compact, true)
assert(sent == oldSent and #Session.messages() == 1)
print("PASS stale compression cannot restart a request in another session")

-- A cancelled parallel batch has no completion-callback guarantee.
local pending = {}
agent.classifyParallelBatch = function(calls)
  local out = {}
  for i, call in ipairs(calls) do out[i] = { name = call.name, id = call.id, args = {} } end
  return out
end
agent.executeToolAsync = function(_, _, callback) pending[#pending + 1] = callback end
agent.cancelPendingTools = noop
turn.sendRaw(Session.messages(), false)
callbacks.onToolCalls({
  { id = "p1", name = "read_file", arguments = "{}" },
  { id = "p2", name = "read_file", arguments = "{}" },
}, "")
assert(#pending == 2)
pending[1]("completed before stop", true)
turn.requestStop()
assert(not turn.isActive() and #Session.messages() == 4)
assert(Session.messages()[3].tool_call_id == "p1" and Session.messages()[3].content == "completed before stop")
assert(Session.messages()[4].tool_call_id == "p2" and Session.messages()[4].content == res.string.ai_stopped)
assert(Session.messages()[4].continuation_state == "stopped")
pending[2]("late result", true); pending[1]("duplicate", true)
assert(#Session.messages() == 4)
print("PASS parallel stop persists collected results, pairs every tool, and rejects late callbacks")
agent.classifyParallelBatch = function() return nil end
agent.buildCompressedApiMessages = function() end
agent.resolveToolPath = function(path) return "/proj/" .. path end
json.decode = function() return { path = "main.lua" } end
local prepared, refreshed, executed = 0, 0, 0
local snapshot = {}
local executor = assert(loadfile(assets .. "mods/agent/ToolExecutor.lua"))()
local mutationService = require("mods.files.FileMutationService")
local locked
local settings = {
  json = { encode = function(value) return value end },
  context = { snapshot = function() return { scopePath = "/proj", directory = "/proj", projectGeneration = 1 } end },
  storage = function() return "/storage" end,
  prepare = function(_, args)
    assert(args.path == "/proj/main.lua")
    prepared = prepared + 1
    return snapshot
  end,
  finish = function(value)
    assert(value == snapshot)
    refreshed = refreshed + 1
    return true
  end,
  backend = {
  tryAcquire = function(id) if locked then return "" end; locked = id; return id end,
  release = function() locked = nil end,
  recover = function() return { recovered = true } end,
  observe = function(path) return { path = path, kind = "file", text = "original", version = "v1" } end,
  execute = function(_, _, request)
    executed = executed + 1
    assert(prepared == executed)
    return { transactionId = request.transactionId, scopeId = "/proj", outcome = "committed", changes = {}, warnings = {} }
  end,
  },
}
mutationService.configure(settings)
assert(mutationService.recover().recovered)
executor.configure({ scheduleTimeout = function() return noop end })
agent.executeToolAsync = executor.executeToolAsync
agent.normalizeToolName = executor.normalizeToolName
settings.scheduler = function(work, done)
  local result = work()
  done(result)
  done(result)
  return { cancel = noop }
end
reset(nil)
callbacks.onToolCalls({ { id = "write", name = "create_file", arguments = "{}" } }, "")
assert(prepared == 1 and refreshed == 1 and executed == 1)
assert(Session.messages()[3].tool_ok == true and Session.messages()[3].file_result.outcome == "committed")
settings.prepare = function() error("save conflict") end
reset(nil)
callbacks.onToolCalls({ { id = "blocked", name = "apply_patch", arguments = "{}" } }, "")
assert(executed == 1 and refreshed == 1)
assert(Session.messages()[3].content:find("save conflict", 1, true))
settings.prepare = function() return snapshot end
settings.backend.execute = function() return { outcome = "rejected", error = { message = "write failed" }, changes = {} } end
reset(nil)
callbacks.onToolCalls({ { id = "failed", name = "create_file", arguments = "{}" } }, "")
assert(refreshed == 1, "failed writes must not reload the editor")
print("PASS writes prepare and refresh once; save conflicts and failed tools never reload")
-- Stop/timeout retain the exact placeholder for late file transaction facts.
local late, executionOptions, allow, deny
agent.executeToolAsync = function(_, _, cb, opts)
  late, executionOptions = cb, opts
  return { taskId = "task-write", cancel = noop }
end
agent.getTaskSnapshot = function(id)
  return { taskId = id, fileMutation = true, waitState = "cancelled", executionState = "running" }
end
reset(nil)
callbacks.onToolCalls({ { id = "late-write", name = "create_file", arguments = "{}" },
  { id = "not-started", name = "read_file", arguments = "{}" } }, "")
assert(executionOptions.scope.conversationId == "conv" and executionOptions.toolCallId == "late-write")
turn.requestStop()
local stoppedMessage = Session.messages()[3]
assert(stoppedMessage.content == res.string.ai_file_result_unconfirmed and stoppedMessage.tool_state == "unconfirmed")
assert(stoppedMessage.task_info.taskId == "task-write")
assert(stoppedMessage.tool_ok == false and Session.messages()[4].tool_ok == false)
assert(turn.hasPendingFileResult(), "a live file transaction must be checked before continuing")
local stoppedGeneration = turn.generation()
assert(not turn.compress() and not turn.compressAndRetry())
assert(turn.generation() == stoppedGeneration and not turn.isActive(), "compaction invalidated the pending write")
assert(Session.messages()[4].content == res.string.ai_stopped)
callbacks.onError("cancelled") -- stale network cancellation must not invalidate the file owner
local fact = { transactionId = "tx", outcome = "committed" }
late("committed after stop", true, fact, { taskId = "task-write", transactionId = "tx" })
assert(#Session.messages() == 4 and Session.messages()[3] == stoppedMessage)
assert(stoppedMessage.file_result == fact and stoppedMessage.tool_ok == true and stoppedMessage.tool_state == nil)
assert(not turn.hasPendingFileResult())
assert(stoppedMessage.task_info.transactionId == "tx" and not turn.isActive())
late("duplicate", false, fact)
assert(stoppedMessage.content == "committed after stop")
print("PASS stopped file result updates its original placeholder exactly once")

reset(nil)
local legacyWrite = { id = "timeout", name = "write_file", arguments = "{}" }
callbacks.onToolCalls({ legacyWrite,
  { id = "remaining", name = "read_file", arguments = "{}" } }, "")
assert(legacyWrite.name == "create_file")
executionOptions.onWaitEnd({ taskId = "task-write", waitState = "timed_out" })
assert(not turn.isActive() and #Session.messages() == 4)
assert(Session.messages()[3].content == res.string.ai_file_timeout_unconfirmed)
assert(Session.messages()[3].tool_state == "unconfirmed" and Session.messages()[4].tool_state == "not_run")
late("committed", true, fact, { taskId = "task-write" })
assert(Session.messages()[3].file_result == fact and #Session.messages() == 4)
print("PASS timeout of a normalized write alias preserves the pending fact and never resumes the model")

reset(nil)
callbacks.onToolCalls({ { id = "stale", name = "create_file", arguments = "{}" } }, "")
turn.invalidate()
local oldPlaceholder = Session.messages()[3]
assert(not turn.isActive() and oldPlaceholder.tool_call_id == "stale" and oldPlaceholder.tool_ok == false)
Session.activate({ id = "another", messages = {} }, "/other")
late("stale commit", true, fact)
assert(#Session.messages() == 0 and oldPlaceholder.file_result == nil)
print("PASS invalidation closes the old tool batch and late file facts cannot cross scope or generation")

reset(nil)
agent.shouldAutoApprove = function() return false end
agent.requiresConfirmation = function() return true end
local opts = options(nil)
opts.showToolConfirm = function(_, _, yes, no) allow, deny = yes, no end
turn.configure(opts)
local dispatches = 0
agent.executeToolAsync = function(_, _, cb) dispatches = dispatches + 1; late = cb end
callbacks.onToolCalls({ { id = "confirm", name = "create_file", arguments = "{}" } }, "")
allow(); allow(); deny()
assert(dispatches == 1 and #Session.messages() == 2)
late("done", true)
assert(#Session.messages() == 3)
print("PASS repeated confirmation cannot execute twice or deny a started write")
agent.shouldAutoApprove = function() return true end
reset(nil)
agent.executeToolAsync = function(_, _, cb, opts)
  late, executionOptions = cb, opts
  return { taskId = "race-write", cancel = noop }
end
callbacks.onToolCalls({ { id = "race", name = "create_file", arguments = "{}" } }, "")
-- Cancelling the underlying transaction may complete before onWaitEnd is delivered.
late("committed at timeout", true, fact, { taskId = "race-write", waitState = "timed_out", fileMutation = true })
executionOptions.onWaitEnd({ taskId = "race-write", waitState = "timed_out" })
assert(not turn.isActive() and #Session.messages() == 3 and Session.messages()[3].file_result == fact)
assert(Session.messages()[3].continuation_state == "stopped")
print("PASS timeout final callback racing wait-end retains fact without continuation")

reset(nil)
pending = {}
agent.classifyParallelBatch = function(calls)
  local out = {}
  for i, call in ipairs(calls) do out[i] = { id = call.id, name = call.name, args = {} } end
  return out
end
agent.executeToolAsync = function(_, _, cb, opts)
  pending[#pending + 1] = { result = cb, options = opts }
  return { taskId = "parallel-" .. #pending }
end
callbacks.onToolCalls({ { id = "pa", name = "read_file", arguments = "{}" },
  { id = "pb", name = "read_file", arguments = "{}" } }, "")
assert(pending[1].options.scope.conversationId == "conv" and pending[2].options.toolCallId == "pb")
pending[1].result("first", true, nil, { taskId = "parallel-1" })
pending[2].options.onWaitEnd({ taskId = "parallel-2", waitState = "timed_out" })
assert(not turn.isActive() and #Session.messages() == 4)
assert(Session.messages()[3].task_info.taskId == "parallel-1")
assert(Session.messages()[4].task_info.waitState == "timed_out")
pending[2].result("late", true)
assert(#Session.messages() == 4)
print("PASS parallel identity and timeout pair all calls without continuation")
-- Exact batch cancellation, including timeout before execute returns its handle.
reset(nil)
local cancelCounts = {}
pending = {}
agent.executeToolAsync = function(_, _, cb, opts)
  local i = #pending + 1
  pending[i] = { result = cb, options = opts }
  return { taskId = "batch-" .. i, cancel = function()
    cancelCounts[i] = (cancelCounts[i] or 0) + 1
    cb("cancel reentrant", false)
  end }
end
local batch = { { id = "b1", name = "read_file", arguments = "{}" },
  { id = "b2", name = "read_file", arguments = "{}" },
  { id = "b3", name = "read_file", arguments = "{}" } }
callbacks.onToolCalls(batch, "")
pending[1].result("done", true)
pending[2].options.onWaitEnd({ taskId = "batch-2", waitState = "timed_out" })
pending[2].options.onWaitEnd({ taskId = "batch-2", waitState = "timed_out" })
assert(cancelCounts[1] == nil and cancelCounts[2] == 1 and cancelCounts[3] == 1)
assert(#Session.messages() == 5)
reset(nil)
pending, cancelCounts = {}, {}
callbacks.onToolCalls(batch, "")
local staleTimeout = pending[2].options.onWaitEnd
Session.activate({ id = "replacement", messages = {} }, "/proj")
staleTimeout({ taskId = "batch-2", waitState = "timed_out" })
assert(next(cancelCounts) == nil and #Session.messages() == 0)
reset(nil)
local syncCancelled, launches = 0, 0
agent.executeToolAsync = function(_, _, cb, opts)
  launches = launches + 1
  opts.onWaitEnd({ taskId = "sync", waitState = "timed_out" })
  return { taskId = "sync", cancel = function() syncCancelled = syncCancelled + 1 end }
end
callbacks.onToolCalls(batch, "")
assert(launches == 1 and syncCancelled == 1 and #Session.messages() == 5)
print("PASS parallel timeout cancels only unfinished batch handles exactly once, including synchronous dispatch")

agent.classifyParallelBatch = function() return nil end
agent.executeToolAsync = function(_, _, cb, opts)
  late, executionOptions = cb, opts
  return { taskId = "parent", cancel = noop }
end
reset(nil)
callbacks.onToolCalls({ { id = "parent-call", name = "run_subtask", arguments = "{}" } }, "")
late("子任务等待超时，文件事务结果待确认", false, nil, { taskId = "parent" })
local parent = Session.messages()[3]
local parentFact = { transactionId = "child-tx", outcome = "committed" }
executionOptions.onLateFileResult("真实提交", true, parentFact, { taskId = "child" }, { taskId = "parent" })
executionOptions.onLateFileResult("真实提交（更新）", true, parentFact, { taskId = "child" }, { taskId = "parent" })
assert(#Session.messages() == 3 and parent == Session.messages()[3] and parent.tool_ok == false)
assert(parent.file_result == nil and parent.task_info.taskId == "parent")
assert(#parent.child_file_results == 1 and parent.child_file_results[1].task_info.taskId == "child")
assert(parent.content:find("真实提交（更新）", 1, true))
local previousContent = parent.content
turn.invalidate()
executionOptions.onLateFileResult("stale", true, { transactionId = "other" }, {}, {})
assert(parent.content == previousContent and #parent.child_file_results == 1)
print("PASS late child facts update original completed parent, deduplicate, preserve failure and reject stale scope")

reset(nil)
callbacks.onToolCalls({ { id = "stopped-parent", name = "run_subtask", arguments = "{}" } }, "")
-- A child fact may arrive before the parent timeout/stop message exists.
executionOptions.onLateFileResult("committed early", true, parentFact, { taskId = "child" }, { taskId = "parent" })
assert(#Session.messages() == 2)
turn.requestStop()
parent = Session.messages()[3]
assert(#parent.child_file_results == 1 and parent.content:find("committed early", 1, true))
local originalParentContent = parent.content
local reopenedParent = { role = "tool", tool_call_id = "stopped-parent", content = parent.content,
  tool_ok = false, continuation_state = "stopped", task_info = { taskId = "parent" },
  child_file_results = { parent.child_file_results[1] } }
local workset = Session.messages()
local reopened = { workset[1], workset[2], reopenedParent }
Session.activate({ id = "conv", messages = reopened }, "/proj")
local stoppedRequest = callbacks
executionOptions.onLateFileResult("committed late", true, parentFact, { taskId = "child" }, { taskId = "parent" })
assert(#reopened == 3 and reopenedParent.file_result == nil and reopenedParent.tool_ok == false)
assert(reopenedParent.content:find("committed late", 1, true) and #reopenedParent.child_file_results == 1)
assert(reopenedParent.child_file_results[1].tool_ok and parent.content == originalParentContent
  and parent.child_file_results[1].content == "committed early")
assert(reopenedParent.continuation_state == "stopped" and not turn.isActive() and callbacks == stoppedRequest)
local reopenedContent = reopenedParent.content
executionOptions.onLateFileResult("wrong parent", true, parentFact, { taskId = "child" }, { taskId = "other" })
assert(reopenedParent.content == reopenedContent)
turn.bumpGeneration()
executionOptions.onLateFileResult("wrong generation", true, parentFact, { taskId = "child" }, { taskId = "parent" })
assert(reopenedParent.content == reopenedContent)
print("PASS stopped parent keeps early and late child facts across reopen without updating detached cards or resuming")

local requestCancellations = 0
agent.cancelPendingRequest = function() error("global cancellation could stop another model request") end
agent.sendStream = function(_, options)
  callbacks = options
  return { cancel = function() requestCancellations = requestCancellations + 1 end }
end
reset(nil)
callbacks.onChunk("partial native response")
turn.requestStop()
assert(requestCancellations == 1)
callbacks.onDone("late answer", false)
assert(#Session.messages() == 2 and Session.messages()[2].content == "partial native response")
callbacks.onError("cancelled")
assert(#Session.messages() == 2 and Session.messages()[2].continuation_state == "stopped")

local stoppedSummary
local saves, applied = 0, nil
agent.captureCheckpointBasis = function(id, path, messages)
  assert(path == "/proj" and id == "conv" and messages ~= Session.messages() and messages[1].content == "hello")
  return { revision = "test" }
end
agent.saveCheckpoint = function(id, path, candidate, basis, messages)
  assert(path == "/proj" and id == "conv" and messages == Session.messages() and basis.revision == "test")
  saves = saves + 1
  return true, candidate
end
Session.setCheckpoint = function(value) applied = value end
res.string.ai_compress_done = "checkpoint covers %d"
agent.buildCompressedApiMessages = function(_, done, _, context)
  context.onSummaryStart()
  stoppedSummary = done
  return { cancel = function() requestCancellations = requestCancellations + 1 end }
end
assert(turn.compress())
turn.requestStop()
assert(requestCancellations == 2 and not turn.isActive())
stoppedSummary({}, true, {through=1, summary="late summary"})
assert(Session.messages()[1].content == "hello" and saves == 0)
assert(turn.compress(), "a stopped summary must not block a fresh one")
stoppedSummary({}, true, {through=1, summary="fresh summary"})
assert(Session.messages()[1].content == "hello" and saves == 1 and applied.summary == "fresh summary")
assert(not turn.isActive())
print("PASS stop cancels the owned summary and successful compression keeps the original messages")

turn.invalidate()
local latest = { role = "user", content = "Inspect both files" }
Session.activate({ id = "round", messages = { latest } }, "/proj")
local sentRequests, toolsRun, rebuilds = {}, 0, 0
agent.shouldAutoApprove = function() return true end
agent.classifyParallelBatch = function() return nil end
agent.executeToolAsync = function(_, _, done)
  toolsRun = toolsRun + 1
  done("file contents", true, nil, nil, { kind = "file", version = "current" })
end
agent.sendStream = function(history, options)
  callbacks = options
  sentRequests[#sentRequests + 1] = { history = history, model = options.requestSnapshot }
end
agent.buildCompressedApiMessages = function(history, done, _, context)
  assert(history[1].content == "frozen editor\nInspect both files")
  assert(latest.content == "Inspect both files")
  if context.overflow then
    assert(context.overflowUsed == 5000 and #history == 3 and history[3].tool_call_id == "read-1")
    rebuilds = rebuilds + 1
    history = { history[1], history[2], { role = "tool", content = "shorter contents", tool_call_id = "read-1" } }
  end
  done(history, false)
end
turn.send(false, "frozen editor\nInspect both files")
callbacks.onToolCalls({{ id = "read-1", name = "read_file", arguments = "{}" }}, "")
assert(#sentRequests == 2 and toolsRun == 1 and Session.messages()[3].file_read.version == "current")
callbacks.onPrepared({ used = 5000 })
callbacks.onUsage({ protocol = "anthropic", input_tokens=40, cache_read_input_tokens=15, cache_creation_input_tokens=5 })
assert(Session.usageRecord().reportedInputTokens == 60 and Session.usageRecord().reportedRequests == 1)
callbacks.onError("context limit", { code = "context_overflow" })
assert(#sentRequests == 3 and rebuilds == 1 and sentRequests[2].model == sentRequests[3].model)
assert(sentRequests[3].history[3].content == "shorter contents" and Session.messages()[3].content == "file contents")
callbacks.onPrepared({ used = 3200 })
callbacks.onError("still too large", { code = "context_overflow" })
assert(#sentRequests == 3 and rebuilds == 1 and toolsRun == 1 and not turn.isActive())
assert(latest.request_error == "still too large" and latest.request_error_kind == "context_overflow")
print("PASS a provider overflow rebuilds one frozen request without running the completed tool again")

local forcedContext
agent.buildCompressedApiMessages = function(history, done, force, context)
  forcedContext = force and context
  done(history, true) -- Existing checkpoint reused; nothing new to send.
end
assert(turn.compressAndRetry())
assert(forcedContext and forcedContext.manualRetry.used == 3200 and not forcedContext.manualRetry.transient)
assert(#sentRequests == 3 and not turn.isActive() and latest.request_error == "still too large")
print("PASS forced recovery uses the last failed estimate and a checkpoint reuse leaves the error card intact")

turn.invalidate()
local edited = { role = "user", content = "old goal", evidence = { value = "before" } }
local user = { role = "user", content = "latest goal" }
Session.activate({ id = "edit", messages = { edited, { role = "assistant", content = "earlier answer" }, user } }, "/proj")
agent.captureCheckpointBasis = function(_, _, original)
  assert(original[1].content == "old goal" and original[1].evidence.value == "before")
  assert(original[3].content == "latest goal", "temporary editor content reached durable basis")
  return {}
end
agent.saveCheckpoint = function(_, _, _, _, live)
  assert(live[1].content == "changed")
  return false, "checkpoint_history_changed"
end
agent.buildCompressedApiMessages = function(history, done, _, context)
  assert(history[3].content == "private editor copy\nlatest goal")
  edited.content, edited.evidence.value = "changed", "after"
  context.onSummaryStart()
  done({{role="user",content="stale compressed request"}}, true, {through=2, summary="stale"})
end
turn.send(false, "private editor copy\nlatest goal")
assert(#sentRequests == 3 and not turn.isActive(), "stale checkpoint was sent")
assert(Session.messages()[1] == edited and user.request_error_kind == "context_changed")
print("PASS async compaction takes its basis from the frozen original and never sends stale summaries")

do
  reset(nil)
  local writes = 0
  agent.executeToolAsync = function(_, _, done)
    writes = writes + 1
    late = done
  end
  local failSave, settled = false, 0
  local wiring = options(nil)
  wiring.saveHistory = function()
    if failSave then error("simulated history write error") end
  end
  wiring.onTurnSettled = function() settled = settled + 1 end
  turn.configure(wiring)
  callbacks.onToolCalls({ { id = "published", name = "create_file", arguments = "{}" },
    { id = "never-dispatched", name = "read_file", arguments = "{}" } }, "")
  failSave = true
  late("committed", true, fact)
  local history = Session.messages()
  assert(writes == 1 and settled == 1 and not turn.isActive() and turn.activeStream() == nil)
  assert(history[3].tool_ok == true and history[3].file_result == fact)
  assert(history[4].tool_call_id == "never-dispatched" and history[4].tool_ok == false
    and history[4].continuation_state == "stopped")

  reset(nil)
  agent.classifyParallelBatch = function(calls)
    return { { id = calls[1].id, name = calls[1].name, args = {} },
      { id = calls[2].id, name = calls[2].name, args = {} } }
  end
  pending = {}
  agent.executeToolAsync = function(_, _, done) pending[#pending + 1] = done end
  local failRefresh = false
  wiring = options(nil)
  wiring.refreshMessageList = function()
    if failRefresh then return false end
  end
  turn.configure(wiring)
  callbacks.onToolCalls({ { id = "read-a", name = "read_file", arguments = "{}" },
    { id = "read-b", name = "read_file", arguments = "{}" } }, "")
  pending[2]("b", true)
  failRefresh = true
  pending[1]("a", true)
  history = Session.messages()
  assert(not turn.isActive() and #history == 4 and history[3].content == "a" and history[4].content == "b")
  assert(history[4].continuation_state == "stopped")
  print("PASS tool settlement preserves real results and pairs unstarted calls even if save or refresh throws")
end

do
  reset(nil)
  agent.classifyParallelBatch = function() return nil end
  local rawCalls = {
    [=[ { "obj": { "a": 9007199254740992, "b": {} }, "arr": [] } ]=],
    '{"arr":{},"obj":{"a":9007199254740992,"b":{}}}',
    '{"arr":[],"obj":{"a":9007199254740993,"b":{}}}',
    '{"arr":[],"obj":{"a":9007199254740992,"b":[]}}',
    '{"arr":[1,2],"obj":{}}',
    '{"arr":[2,1],"obj":{}}',
    [=[{"arr" : [ ], "obj" : { "b": { }, "\u0061": 9007199254740992 }}]=],
    '{"must_not_execute":true}',
  }
  local toolCalls = {}
  for i, raw in ipairs(rawCalls) do
    toolCalls[i] = { id = "mcp-" .. i, name = "mcp__demo__tool", arguments = raw }
  end
  local dispatches = 0
  agent.executeToolAsync = function(name, _, done, opts)
    dispatches = dispatches + 1
    assert(name == toolCalls[dispatches].name and opts.rawArguments == rawCalls[dispatches])
    done("remote failure " .. dispatches, false)
  end
  callbacks.onToolCalls(toolCalls, "")
  local history = Session.messages()
  assert(dispatches == 6 and not turn.isActive() and #history == 11)
  assert(history[2].tool_calls[1]["function"].arguments == rawCalls[1])
  assert(history[9].content:find("remote failure 1", 1, true))
  assert(history[10].tool_call_id == "mcp-8" and history[10].tool_ok == false
    and history[10].content == res.string.ai_tool_skipped_repeated_failure)
  print("PASS MCP duplicate failures ignore formatting and object key order, preserve wire arguments, and close the batch")
end
do
  reset(nil)
  agent.classifyParallelBatch = function() return nil end
  local dispatched, original = 0, callbacks
  agent.executeToolAsync = function(_, _, done)
    dispatched = dispatched + 1
    done("check remote state", false, nil, { resultUnconfirmed = true })
    done("late answer", true)
  end
  callbacks.onToolCalls({ { id = "remote", name = "mcp__demo__tool", arguments = "{}" },
    { id = "dependent", name = "create_file", arguments = "{}" } }, "")
  local history = Session.messages()
  assert(dispatched == 1 and not turn.isActive() and callbacks == original)
  assert(#history == 4 and history[3].content == "check remote state" and history[3].tool_state == "unconfirmed")
  assert(history[4].tool_call_id == "dependent" and history[4].tool_state == "not_run")
  assert(history[4].continuation_state == "stopped")
end
print("PASS unknown remote outcome stops dependent calls without model continuation")
print("ALL-PASS")
