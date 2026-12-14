local Context = require("mods.agent.ContextManager")
local ModelProtocol = require("mods.agent.ModelProtocol")

-- Desktop JSON fixture: count escaped wire bytes, not object references or the
-- original portable history. Only the structured arguments below need decoding.
local function encode(value)
  if type(value) == "string" then
    return '"' .. value:gsub('[%z\1-\31\\"]', function(byte)
      if byte == '"' or byte == "\\" then return "\\" .. byte end
      return string.format("\\u%04x", byte:byte())
    end) .. '"'
  end
  if type(value) ~= "table" then return tostring(value) end
  local parts = {}
  if #value > 0 then
    for i, item in ipairs(value) do parts[i] = encode(item) end
    return "[" .. table.concat(parts, ",") .. "]"
  end
  for key, item in pairs(value) do parts[#parts + 1] = encode(key) .. ":" .. encode(item) end
  return "{" .. table.concat(parts, ",") .. "}"
end

local arguments = { path = "src/示例.lua" }
local argumentJson = encode(arguments)
json = { encode = encode, decode = function(value)
  if value == argumentJson then return arguments end
  assert(value == "{}")
  return {}
end }

local function withEncoder(protocol, budget, description, requestCallbacks, model)
  local wire = { budget = budget, probes = 0, largest = 0 }
  local configuration = {
    getProtocol = function() return protocol end,
    getApiUrl = function() return "https://example.test/v1" end,
    getApiKey = function() return "key" end,
    getModel = function() return model or (protocol == "gemini" and "gemini-3-pro" or "test-model") end,
    getMaxTokens = function() return 192 end,
    getTemperature = function() return 0.7 end,
    getBuiltinTools = function() return {{ type = "function", ["function"] = {
      name = "read_file", description = description or "Read a project file", parameters = { type = "object" },
    } }} end,
  }
  function wire.body(messages)
    return ModelProtocol.request(configuration, messages, requestCallbacks or {}, true)
  end
  function wire.estimate(messages)
    local body = wire.body(messages)
    local bytes = encode(body)
    wire.probes = wire.probes + 1
    wire.largest = math.max(wire.largest, #bytes)
    return { used = Context.estimateTokens(bytes), budget = wire.budget }
  end
  return { systemPrompt = "Frozen system 系统", estimate = wire.estimate }, wire
end

local function configure(send)
  Context.configure({
    getSystemPrompt = function() return "Legacy system" end,
    getContextLength = function() return 5000 end,
    getMaxTokens = function() return 500 end,
    sendStream = send or function() error("unexpected summary stream") end,
  })
end

local function prepare(history, options, force)
  local outcome
  local handle = Context.buildCompressedApiMessages(history, function(messages, compressed, checkpoint, err)
    assert(not outcome, "result delivered twice")
    outcome = { messages = messages, compressed = compressed, checkpoint = checkpoint, err = err }
  end, force, options)
  assert(outcome and not handle, "expected synchronous preparation")
  return outcome
end

local function message(role, content)
  return { role = role, content = content }
end

local function contains(text, expected)
  return text:find(expected, 1, true) ~= nil
end

local function call(id)
  return { id = id, type = "function", ["function"] = { name = "read_file", arguments = argumentJson } }
end

local function recordedBatch(ids, origin)
  local assistant = { role = "assistant", tool_calls = {}, response_origin = origin, response_output = {} }
  for i, id in ipairs(ids) do
    assistant.tool_calls[i] = call(id)
    assistant.response_output[i] = { thoughtSignature = "signature-" .. id,
      functionCall = { id = id, name = "read_file", args = arguments } }
  end
  return assistant
end

configure()
local hugeSchema, schemaWire = withEncoder("chat", 230, string.rep("tool description\n", 300))
local startCount = 0
hugeSchema.onSummaryStart = function() startCount = startCount + 1 end
local oneGoal = { message("user", "Keep this goal 原样保留") }
local failed = prepare(oneGoal, hugeSchema, true)
assert(failed.err == "context_budget_exceeded" and not failed.messages and failed.compressed == false)
assert(schemaWire.probes == 1 and startCount == 0)
local unfittable, syncError = Context.buildApiMessages(oneGoal, hugeSchema)
assert(not unfittable and syncError == failed.err)
local badEncoder = { systemPrompt = "Frozen", estimate = function() error("private encoding detail") end }
assert(prepare(oneGoal, badEncoder).err == "context_estimate_failed")
badEncoder.estimate = function() return { used = 0/0, budget = 100 } end
assert(prepare(oneGoal, badEncoder).err == "context_estimate_failed")
local small = withEncoder("chat", 180)
assert(prepare({ message("user", string.rep("真实目标", 300)) }, small).err == "context_budget_exceeded")
print("PASS wire schema, system, newest goal and encoder failures settle preparation")

local options, wire = withEncoder("gemini", 850)
local _, target = wire.body(oneGoal)
local mixed = string.rep("中😀", 1000)
local latestGoal = "继续检查 src/示例.lua (do not rewrite)"
local continuation = {
  message("user", latestGoal),
  recordedBatch({ "old-result" }, target.origin),
  { role = "tool", tool_call_id = "old-result", content = mixed, tool_ok = true },
  recordedBatch({ "active-a", "active-b" }, target.origin),
  { role = "tool", tool_call_id = "active-a", content = "verbatim active result A" },
  { role = "tool", tool_call_id = "active-b", content = "活跃结果 B", tool_ok = false,
    continuation_state = "empty_after_tools" },
}
local continued = assert(Context.buildApiMessages(continuation, options))
assert(#continued == #continuation + 1 and continued[2].content == latestGoal)
assert(continued[4].tool_call_id == "old-result" and contains(continued[4].content, "#3"))
local excerpt = string.rep("中😀", 36) .. "中"
assert(continued[4].content:sub(-#excerpt) == excerpt, "old tool result split a UTF-8 character")
assert(continuation[3].content == mixed and continued[4] ~= continuation[3])
assert(continued[5].tool_calls == continuation[4].tool_calls)
assert(continued[5].response_output == continuation[4].response_output)
assert(continued[6].content == continuation[5].content and continued[7].content == continuation[6].content)
assert(continued[7].continuation_state == "empty_after_tools" and continued[7].tool_ok == false)
local nativeBody = wire.body(continued)
local native = encode(nativeBody)
assert(contains(native, "signature-old-result") and contains(native, "signature-active-a"))
assert(contains(native, "active-b") and contains(native, "verbatim active result A") and contains(native, "src/示例.lua"))
assert(contains(native, options.systemPrompt) and wire.estimate(continued).used <= wire.budget)
wire.budget = wire.estimate(continued).used - 20
local referencesOnly = assert(Context.buildApiMessages(continuation, options))
assert(contains(referencesOnly[4].content, "old-result") and not contains(referencesOnly[4].content, "中😀"))
assert(referencesOnly[7].content == continuation[6].content and wire.estimate(referencesOnly).used <= wire.budget)
wire.budget = 850
local oldActiveResult = continuation[6].content
continuation[6].content = mixed
assert(prepare(continuation, options).err == "context_budget_exceeded")
continuation[6].content = oldActiveResult

local compat, compatWire = withEncoder("chat", 500, nil, nil, "gemini-compatible")
-- OpenAI-compatible Gemini needs the retained continuation marker to append
-- a user continuation prompt rather than discard the partial assistant text.
local stopped = { message("user", "latest goal"), { role = "assistant", content = "partial 答复", continuation_state = "stopped" } }
local preparedStopped = assert(Context.buildApiMessages(stopped, compat))
local stoppedBody = encode(compatWire.body(preparedStopped))
assert(preparedStopped[3].continuation_state == "stopped" and contains(stoppedBody, "partial 答复"))
assert(contains(stoppedBody, "Continue from where you stopped"))
print("PASS old result projection preserves UTF-8, signed batches and continuation state")

local boundedOptions, bounded = withEncoder("chat", 490)
local history = { message("user", "ancient"), message("assistant", mixed) }
for i = 1, 250 do
  history[#history + 1] = message("user", "turn " .. i)
  history[#history + 1] = message("assistant", "completed " .. i .. string.rep('\n"', 15))
end
history[#history + 1] = message("user", "current")
local regular = assert(Context.buildApiMessages(history, boundedOptions))
assert(regular[2].role == "user" and regular[#regular].content == "current" and #regular > 2)
for i = 2, #regular do assert(regular[i].content == history[#history - #regular + i].content) end
assert(bounded.probes <= 10 and bounded.largest <= 12 * bounded.budget)
boundedOptions.overflow, boundedOptions.overflowUsed = true, bounded.estimate(regular).used
local reduced = prepare(history, boundedOptions, true)
assert(not reduced.err and not reduced.compressed and #reduced.messages < #regular)
assert(bounded.estimate(reduced.messages).used < boundedOptions.overflowUsed)
boundedOptions.overflowUsed = bounded.estimate({ regular[1], regular[#regular] }).used
assert(prepare({ history[#history] }, boundedOptions).err == "context_overflow_unreducible")
print("PASS bounded preview work, contiguous user suffix and strict overflow reduction")

do
  local long, meter = withEncoder("chat", 900)
  local history = {}
  for i = 1, 5000 do
    history[#history + 1] = message("user", "earlier " .. i)
    history[#history + 1] = message("assistant", "answer " .. i)
  end
  history[#history + 1] = message("user", "current goal")
  history[#history + 1] = { role = "assistant", tool_calls = {
    { id = "latest", type = "function", ["function"] = { name = "read_file", arguments = "{}" } },
  } }
  local body = string.rep("original output ", 70)
  history[#history + 1] = { role = "tool", tool_call_id = "latest", content = body }
  local tail = assert(Context.buildApiMessages(history, long))
  assert(tail[#tail - 2].content == "current goal" and tail[#tail - 1].tool_calls[1].id == "latest")
  assert(tail[#tail].content == body and tail[#tail].tool_call_id == "latest")
  assert(meter.probes <= 20 and meter.estimate(tail).used <= meter.budget)
end
print("PASS a 5000-turn workspace keeps the last goal and unabridged tool batch within budget")

local manualOptions, manualWire = withEncoder("chat", 900)
local shortHistory = { message("user", "Hi"), message("assistant", "Hello"), message("user", "Latest goal") }
local original = assert(Context.buildApiMessages(shortHistory, manualOptions))
local longSummary = string.rep("Expanded historical notes. ", 55)
local attempted = false
configure(function(_, callbacks) attempted = true; callbacks.onDone(longSummary) end)
local inflated = prepare(shortHistory, manualOptions, true)
assert(attempted and not inflated.compressed and not inflated.checkpoint and not inflated.err)
assert(inflated.messages[2].content == "Hi" and inflated.messages[3].content == "Hello")
assert(manualWire.estimate(inflated.messages).used == manualWire.estimate(original).used)

local function paddedHistory(bytes)
  return { shortHistory[1], message("assistant", "Hello" .. string.rep("x", bytes)), shortHistory[3] }
end
configure(function(_, callbacks) callbacks.onDone("Short historical notes") end)
local compact = prepare(paddedHistory(400), manualOptions, true)
assert(compact.checkpoint.through == 2)
local compactCost = manualWire.estimate(compact.messages).used
local tie = paddedHistory((compactCost - manualWire.estimate(original).used) * 4)
assert(manualWire.estimate(assert(Context.buildApiMessages(tie, manualOptions))).used == compactCost)
assert(not prepare(tie, manualOptions, true).compressed, "an equal-size summary is not a saving")
tie[2].content = tie[2].content .. "xxxx"
local marginal = prepare(tie, manualOptions, true)
assert(marginal.checkpoint.through == 2 and manualWire.estimate(marginal.messages).used == compactCost)
print("PASS forced compaction rejects inflation and accepts a strictly smaller wire request")

manualOptions.manualRetry = { transient = true }
assert(manualWire.estimate(tie).used < compactCost)
assert(not prepare(tie, manualOptions, true).compressed, "raw retry must shrink the original payload")
assert(prepare(paddedHistory(400), manualOptions, true).checkpoint.through == 2)
manualOptions.manualRetry = nil

local summaryOptions, main = withEncoder("chat", 350)
local _, auxiliary = withEncoder("anthropic", 950, nil, { disableTools = true, maxTokens = 177 })
local snapshot = {}
summaryOptions.summaryOptions = { estimate = auxiliary.estimate, requestSnapshot = snapshot, maxTokens = 177 }
manualOptions.summaryOptions = summaryOptions.summaryOptions
local protectedTail = { shortHistory[1], shortHistory[2], message("user", "Uncovered middle turn"),
  message("assistant", string.rep("Evidence the continuation still needs. ", 65)), shortHistory[3] }
local fullTail = assert(Context.buildApiMessages(protectedTail, manualOptions))
assert(#fullTail == #protectedTail + 1)
local partialTranscript
configure(function(messages, callbacks)
  partialTranscript = messages[2].content
  callbacks.onDone(longSummary)
end)
local noRoom = prepare(protectedTail, manualOptions, true)
assert(contains(partialTranscript, "Hello") and not contains(partialTranscript, "Uncovered middle turn"))
assert(not noRoom.compressed and not noRoom.checkpoint and #noRoom.messages == #fullTail)
assert(noRoom.messages[5].content == protectedTail[4].content)

local comparisonOptions, comparisonWire = withEncoder("chat", 500)
comparisonOptions.summaryOptions = summaryOptions.summaryOptions
local omittedTool = {
  message("user", "Read a project file once"), { role = "assistant", tool_calls = { call("old-read") } },
  { role = "tool", tool_call_id = "old-read", content = string.rep("Raw file evidence. ", 512) },
  message("user", "A separate omitted turn"), message("assistant", mixed), shortHistory[3],
}
local projected, projectedCost, proposalCost
comparisonOptions.estimate = function(messages)
  local usage = comparisonWire.estimate(messages)
  for _, item in ipairs(messages) do
    if item.tool_call_id == "old-read" then projected, projectedCost = item.content, usage.used end
    if item.compressed_summary then proposalCost = usage.used end
  end
  return usage
end
configure(function(_, callbacks) callbacks.onDone(string.rep("Expanded old detail. ", 48)) end)
local tooVerbose = prepare(omittedTool, comparisonOptions, true)
assert(projected and contains(projected, "old-read") and #projected < #omittedTool[3].content)
assert(proposalCost <= comparisonWire.budget and proposalCost > projectedCost)
assert(not tooVerbose.compressed and not tooVerbose.checkpoint and #tooVerbose.messages == 2)

local omittedReasoning = { shortHistory[1], message("assistant", "Short answer"), shortHistory[3] }
local comparisonProbes = 0
comparisonOptions.estimate = function(messages)
  for _, item in ipairs(messages) do
    if item.reasoning_content then comparisonProbes = comparisonProbes + 1 end
  end
  return comparisonWire.estimate(messages)
end
omittedReasoning[2].reasoning_content = string.rep("unsent reasoning ", 512)
assert(not prepare(omittedReasoning, comparisonOptions, true).compressed and comparisonProbes == 1)
omittedReasoning[2].reasoning_content = string.rep("unsent reasoning ", 20000)
assert(not prepare(omittedReasoning, comparisonOptions, true).compressed and comparisonProbes == 1)
print("PASS equal-coverage comparisons preserve omitted tool projections and bound replay encoding")

local transcript, invocations, sentSummary, sentAt, sentInput = nil, 0
summaryOptions.onSummaryStart = function() invocations = invocations + 1 end
configure(function(messages, callbacks)
  transcript, sentSummary, sentAt, sentInput = messages[2].content, callbacks, invocations, messages
  callbacks.onDone(" \n## 目标\nUpdate the client 客户端\n ")
end)
local older = {
  message("user", "first old goal"), message("assistant", string.rep("first old answer details. ", 17)),
  message("user", "second unseen goal " .. mixed), message("assistant", "second unseen answer"),
  message("user", "current transient editor user"),
}
local summarized = prepare(older, summaryOptions, true)
assert(sentAt == 1 and sentSummary.requestSnapshot == snapshot and sentSummary.maxTokens == 177 and sentSummary.disableTools,
  "summary stream was not called with the frozen auxiliary request after its basis (probes "
    .. auxiliary.probes .. ", max bytes " .. auxiliary.largest .. ")")
assert(auxiliary.estimate(sentInput).used <= auxiliary.budget and not auxiliary.body(sentInput).tools)
assert(summarized.compressed and summarized.checkpoint.through == 2 and not summarized.err, "expected the auxiliary summary to fit")
assert(summarized.checkpoint.summary == "## 目标\nUpdate the client 客户端")
assert(contains(transcript, "first old goal") and not contains(transcript, "second unseen") and not contains(transcript, "transient editor"))
assert(summarized.messages[2].compressed_summary and contains(summarized.messages[2].content, "#3–#4"))
assert(summarized.messages[#summarized.messages].content == older[5].content)
local summarizedCost = main.estimate(summarized.messages).used
local currentOnly = assert(Context.buildApiMessages(older, summaryOptions))
local equivalent = assert(Context.buildApiMessages({ older[1], older[2], older[5] }, summaryOptions))
assert(#currentOnly == 2 and #equivalent == 4)
assert(main.estimate(currentOnly).used < summarizedCost and summarizedCost < main.estimate(equivalent).used)
assert(summarizedCost <= main.budget, "a longer-than-fallback request can recover omitted coverage economically")

local recoveryOptions = {
  systemPrompt = summaryOptions.systemPrompt, estimate = summaryOptions.estimate,
  summaryOptions = summaryOptions.summaryOptions, manualRetry = {},
}
local reducedCost = main.estimate(currentOnly).used
for _, used in ipairs({ reducedCost, summarizedCost }) do
  recoveryOptions.manualRetry.used = used
  local retry = prepare(older, recoveryOptions, true)
  assert(not retry.compressed and not retry.checkpoint and #retry.messages == #currentOnly)
end
recoveryOptions.manualRetry.used = nil
assert(not prepare(older, recoveryOptions, true).compressed, "retry without a failed estimate must shrink the fallback")
recoveryOptions.manualRetry.used = summarizedCost + 1
assert(prepare(older, recoveryOptions, true).checkpoint.through == 2)

local prior = summarized.checkpoint
prior.facts = { { path = "src/示例.lua", version = 7, state = "file", other = "private" } }
summaryOptions.checkpoint = prior
local shorter = { older[1], older[2], older[5] }
local cached = prepare(shorter, summaryOptions, true)
assert(cached.compressed and not cached.checkpoint and invocations == 1)
summaryOptions.manualRetry = {}
local cachedRetry = prepare(shorter, summaryOptions, true)
assert(not cachedRetry.compressed and not cachedRetry.checkpoint and invocations == 1)
summaryOptions.manualRetry = nil
assert(contains(cached.messages[2].content, "src/示例.lua | version=7 | state=file"))
assert(not contains(cached.messages[2].content, "private"))
local facts = prior.facts
prior.facts = nil
local bare = assert(Context.buildApiMessages(shorter, summaryOptions))
prior.facts = facts
main.budget = main.estimate(bare).used
assert(not contains(assert(Context.buildApiMessages(shorter, summaryOptions))[2].content, "src/示例.lua"))
main.budget = 350

configure(function(messages, callbacks)
  transcript = messages[2].content
  callbacks.onDone("Newest old facts")
end)
local extended = { older[1], older[2], message("user", "uncovered turn"), message("assistant", "second reply"), older[5] }
local cumulative = prepare(extended, summaryOptions, true)
assert(cumulative.checkpoint.through == 4 and contains(transcript, prior.summary))
assert(contains(transcript, "uncovered turn") and not contains(transcript, "first old answer"))
assert(not contains(transcript, "transient editor") and not cumulative.checkpoint.facts)

local memoCost = main.estimate(cumulative.messages).used
prior.facts = nil
local previousMemoCost = main.estimate(assert(Context.buildApiMessages(extended, summaryOptions))).used
prior.facts = facts
assert(previousMemoCost > memoCost)
local paddedMemo = cumulative.checkpoint.summary .. string.rep("x", (previousMemoCost - memoCost) * 4)
configure(function(_, callbacks) callbacks.onDone(paddedMemo) end)
local unchanged = prepare(extended, summaryOptions, true)
assert(not unchanged.compressed and not unchanged.checkpoint and unchanged.messages[3].content == "uncovered turn")
assert(contains(unchanged.messages[2].content, prior.summary) and contains(unchanged.messages[2].content, "version=7"))
assert(main.estimate(unchanged.messages).used > previousMemoCost, "dropping optional facts must not count as a summary saving")
print("PASS auxiliary budget, exact summary coverage, checkpoint reuse and verified facts")

summaryOptions.checkpoint = nil
auxiliary.budget = 1200
configure(function(messages, callbacks)
  transcript = messages[2].content
  assert(auxiliary.estimate(messages).used <= auxiliary.budget)
  callbacks.onDone("Older task successfully prepared")
end)
local hugeTurn = {
  message("user", "Old goal " .. mixed), { role = "assistant", tool_calls = { call("old-a"), call("old-b") } },
  { role = "tool", tool_call_id = "old-a", content = mixed },
  { role = "tool", tool_call_id = "old-b", content = "Old result B" }, older[5],
}
local hugeSummary = prepare(hugeTurn, summaryOptions, true)
assert(hugeSummary.checkpoint.through == 4 and contains(transcript, "Old goal 中😀"))
assert(contains(transcript, "[见原消息]") and contains(transcript, "[原消息 #3] tool old-a"))
assert(contains(transcript, "[原消息 #4] tool old-b: Old result B") and contains(transcript, argumentJson))
assert(contains(hugeSummary.messages[2].content, "完整会话消息：#1–#4"))

local automatic = prepare(hugeTurn, summaryOptions, false)
assert(automatic.checkpoint.through == 4 and automatic.messages[#automatic.messages].content == older[5].content)
local invalidPrefix = { hugeTurn[1], hugeTurn[2], hugeTurn[3], older[5] }
local startsBeforeInvalid = invocations
assert(prepare(invalidPrefix, summaryOptions, true).compressed == false and invocations == startsBeforeInvalid)

local function summaryOutcome(text, incomplete)
  configure(function(_, callbacks) callbacks.onDone(text, incomplete) end)
  return prepare(shorter, summaryOptions, true)
end
for _, result in ipairs({ summaryOutcome("truncated", true), summaryOutcome(" \n", false), summaryOutcome(mixed, false) }) do
  assert(not result.err and result.compressed == false and not result.checkpoint)
  assert(result.messages[2].content == "first old goal", "failed summary replaced original history")
end
summaryOptions.checkpoint = prior
configure(function(_, callbacks) callbacks.onError("summary rejected") end)
local rejected = prepare(extended, summaryOptions, true)
assert(not rejected.err and rejected.compressed == false and not rejected.checkpoint)
assert(rejected.messages[2].compressed_summary and contains(rejected.messages[2].content, prior.summary))
local previousStarts = invocations
summaryOptions.summaryOptions.estimate = function() error("auxiliary encoder failed") end
assert(prepare(extended, summaryOptions, true).compressed == false and invocations == previousStarts)
summaryOptions.summaryOptions.estimate = auxiliary.estimate
summaryOptions.onSummaryStart = function() error("could not capture checkpoint basis") end
configure(function(_, callbacks) callbacks.onDone("Usable in this request") end)
local ephemeral = prepare(extended, summaryOptions, true)
assert(ephemeral.compressed and not ephemeral.checkpoint and contains(ephemeral.messages[2].content, "Usable in this request"))
configure(function() error("transport launch failed") end)
assert(prepare(extended, summaryOptions, true).compressed == false)
print("PASS long single-turn excerpts and safe fallback on incomplete/invalid summaries")

local pending, cancelled, delivered = nil, 0, 0
configure(function(_, callbacks)
  pending = callbacks
  return { cancel = function() cancelled = cancelled + 1; callbacks.onError("cancelled") end }
end)
local scopeCurrent = true
summaryOptions.isScopeCurrent = function() return scopeCurrent end
local handle = Context.buildCompressedApiMessages(extended, function() delivered = delivered + 1 end, true, summaryOptions)
assert(pending.validateRequest())
scopeCurrent = false
assert(not pending.validateRequest(), "a queued summary retry must recheck its original scope")
summaryOptions.isScopeCurrent = nil
assert(handle and pending)
handle.cancel()
handle.cancel()
pending.onDone("late summary")
assert(cancelled == 1 and delivered == 0)

summaryOptions.onSummaryStart = nil
local newCandidate
Context.buildCompressedApiMessages(extended, function(_, compressed, checkpoint)
  assert(compressed)
  newCandidate, delivered = checkpoint, delivered + 1
end, true, summaryOptions)
pending.onDone("Deferred summary")
pending.onError("late failure")
assert(newCandidate.through == 4 and delivered == 1)

configure(function(_, callbacks) callbacks.onDone("truncated legacy", true) end)
local legacy = prepare(shorter, nil, true)
assert(legacy.messages[1].content == "Legacy system" and legacy.messages[2].content == "first old goal")
assert(not legacy.compressed and not legacy.err and not legacy.checkpoint)
print("ALL-PASS ContextManager budgets, summary checkpoints and cancellation")
