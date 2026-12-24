local ASSETS = ASSETS or "legacy/app/src/main/assets/"

-- SubagentRunner 行为测试：脚本化假模型与假工具执行器，同步驱动整个循环
package.preload["mods.utils.TextUtil"] = assert(loadfile(ASSETS .. "mods/utils/TextUtil.lua"))
local SR = assert(loadfile(ASSETS .. "mods/agent/SubagentRunner.lua"))()
json = { decode = function(raw)
  if raw == "{}" or raw == "[]" then return {} end
  error("invalid JSON")
end }

local failures = 0
local function check(name, cond, detail)
  if cond then
    print("PASS  " .. name)
  else
    failures = failures + 1
    print("FAIL  " .. name .. (detail ~= nil and ("  [" .. tostring(detail) .. "]") or ""))
  end
end

local script, fake, captured, executed, seenMessages, progressLog

local function reset(script_)
  script = script_
  fake = { auto = {}, confirm = {}, destructive = {}, onTool = nil, onConfirm = nil }
  captured = { overrides = {}, tools = {}, usage = {}, status = {} }
  executed = {}
  progressLog = {}
  SR.configure({
    getBuiltinTools = function()
      local tools = {
        { type = "function", ["function"] = { name = "read_file" } },
        { type = "function", ["function"] = { name = "update_todos" } },
        { type = "function", ["function"] = { name = "run_subtask" } },
      }
      if fake.confirm.apply_patch or fake.auto.apply_patch then
        tools[#tools + 1] = { type = "function", ["function"] = { name = "apply_patch" } }
      end
      return tools
    end,
    getSystemPrompt = function() return "BASE-PROMPT" end,
    getAuxModelConfig = function() return { model = "aux-m", url = "https://aux/v1", key = "aux-k", responses = false } end,
    sendStream = function(messages, callbacks)
      captured.overrides[#captured.overrides + 1] = callbacks.modelOverride
      captured.tools[#captured.tools + 1] = callbacks.builtinTools
      if callbacks.onPrepared then callbacks.onPrepared({ used = 100 }) end
      local stepDef = table.remove(script, 1)
      if not stepDef then error("脚本耗尽：未预期的第 " .. (#captured.overrides + 1) .. " 次请求") end
      return stepDef(messages, callbacks)
    end,
    normalizeToolName = function(name) return name end,
    executeToolAsync = function(name, args, onResult, options)
      executed[#executed + 1] = { name = name, args = args, options = options }
      return fake.onTool(name, args, onResult, options)
    end,
    cancelToolJob = function(job)
      captured.cancelToolCount = (captured.cancelToolCount or 0) + 1
      job.cancel()
    end,
    cancelToolConfirm = function() captured.confirmCancelled = true end,
    shouldAutoApprove = function(name) return fake.auto[name] == true end,
    requiresConfirmation = function(name) return fake.confirm[name] == true end,
    isDestructiveTool = function(name) return fake.destructive[name] == true end,
    showToolConfirm = function(name, args, onAllow, onDeny)
      return fake.onConfirm(name, args, onAllow, onDeny)
    end,
    setStatus = function(text) captured.status[#captured.status + 1] = text end,
    reportUsage = function(used) captured.usage[#captured.usage + 1] = used end,
    onProgress = function(info)
      progressLog[#progressLog + 1] = {
        rounds = info.rounds,
        tool = info.tool,
        done = info.done,
        hasTask = type(info.task) == "string" and #info.task > 0,
      }
    end,
    postToMain = function(fn) fn() end,
    sleepMs = function() end,
  })
end

local function stepTool(id, name)
  return function(messages, cb)
    cb.onToolCalls({ { id = id, name = name, arguments = "{}" } }, "")
  end
end

local function stepDone(text)
  return function(messages, cb)
    seenMessages = messages
    cb.onDone(text)
  end
end

-- 1. 直接完成
reset({ stepDone("简单结论") })
local r, ok = SR.run("做点什么", false)
check("direct done", ok == true and r == "简单结论", r)
check("not running after done", SR.isRunning() == false)
check("usage reported", #captured.usage == 1 and captured.usage[1] == 100)
check("status line shown", captured.status[1] and captured.status[1]:find("子任务", 1, true) ~= nil)

-- 2. 工具循环（自动批准）
reset({
  stepTool("t1", "read_file"),
  stepDone("调研结论"),
})
seenMessages = nil
fake.auto.read_file = true
fake.onTool = function(name, args, onResult) onResult("文件内容") end
r, ok = SR.run("查找文件", false)
check("tool loop completes", ok == true and r == "调研结论", r)
check("tool executed once", #executed == 1 and executed[1].name == "read_file")
check("portable tool history", seenMessages and #seenMessages == 4
  and seenMessages[3].role == "assistant" and seenMessages[3].tool_calls[1]["function"].name == "read_file"
  and seenMessages[4].role == "tool" and seenMessages[4].content == "文件内容"
  and seenMessages[4].tool_call_id == "t1")

-- 3. 确认后执行（需要确认的工具）
reset({
  stepTool("t2", "apply_patch"),
  stepDone("已修复"),
})
seenMessages = nil
fake.confirm.apply_patch = true
fake.onTool = function(name, args, onResult) onResult("已应用") end
fake.onConfirm = function(name, args, onAllow, onDeny) onAllow() end
r, ok = SR.run("修复代码", false)
check("confirm allow executes", ok == true and #executed == 1 and seenMessages[4].content == "已应用", r)

-- 4. 用户拒绝确认
reset({
  stepTool("t3", "apply_patch"),
  stepDone("改为说明"),
})
seenMessages = nil
fake.confirm.apply_patch = true
fake.onTool = function(name, args, onResult) onResult("不应执行") end
fake.onConfirm = function(name, args, onAllow, onDeny) onDeny() end
r, ok = SR.run("修复代码", false)
check("confirm deny recorded", ok == true and #executed == 0
  and seenMessages[4].content == "用户拒绝执行此操作" and seenMessages[4].tool_ok == false, r)

reset({ function(_, cb) cb.onDone("已收到部分回复", true) end })
r, ok = SR.run("调研", false)
check("truncated reply retains text without reporting success", ok == false and r:find("已收到部分回复", 1, true), r)

-- 5. 工具执行期间取消
reset({
  stepTool("t4", "read_file"),
  function() error("不应继续第二轮") end,
})
fake.auto.read_file = true
fake.onTool = function(name, args, onResult)
  SR.cancel()
  onResult("部分结果")
end
r, ok = SR.run("会被停止的任务", false)
check("cancel mid-tool stops", ok == false and r == "子任务已被用户停止", r)
check("cancelled not running", SR.isRunning() == false)

-- 6. 模型请求被取消
reset({ function(messages, cb) cb.onError("cancelled") end })
r, ok = SR.run("任务", false)
check("request cancelled", ok == false and r == "子任务已被用户停止", r)

-- 7. 模型请求失败
reset({ function(messages, cb) cb.onError("HTTP 500: bad gateway") end })
r, ok = SR.run("任务", false)
check("request failure", ok == false and r:find("子任务请求失败", 1, true) ~= nil, r)

-- 8. 工具后空回复
reset({
  stepTool("t5", "read_file"),
  stepDone(""),
})
fake.auto.read_file = true
fake.onTool = function(name, args, onResult) onResult("ok") end
r, ok = SR.run("任务", false)
check("empty after tools noted", ok == true and r:find("未返回总结文本", 1, true) ~= nil, r)

-- 9. 工具集排除
reset({ stepDone("done") })
SR.run("任务", false)
local names = {}
for _, tool in ipairs(captured.tools[1]) do
  names[#names + 1] = tool["function"].name
end
check("subtools exclude delegation", #names == 1 and names[1] == "read_file", table.concat(names, ","))

-- 10. 系统提示 = 基础 + 子代理模式
reset({ function(messages, cb) seenMessages = messages; cb.onDone("x") end })
SR.run("任务", false)
check("prompt has base + subagent mode",
  seenMessages[1].content:find("BASE-PROMPT", 1, true) ~= nil
    and seenMessages[1].content:find("子代理模式", 1, true) ~= nil)

-- 11. lightweight 路由
reset({ stepDone("ok") })
SR.run("任务", true)
check("lightweight uses aux", captured.overrides[1] ~= nil and captured.overrides[1].model == "aux-m")
reset({ stepDone("ok") })
SR.run("任务", false)
check("default uses main model", captured.overrides[1] == nil)

-- 12. 结果截断
reset({ stepDone(string.rep("好", 3000)) })
r, ok = SR.run("任务", false)
check("result capped", ok == true and #r <= 4020 and r:find("已截断", 1, true) ~= nil, #r)

-- 13. 空任务
reset({})
r, ok = SR.run("", false)
check("empty task rejected", ok == false and r:find("描述为空", 1, true) ~= nil and #captured.overrides == 0, r)

-- 14. 进度上报：启动/轮次/工具/完成各节点
reset({
  stepTool("t9", "read_file"),
  stepDone("结论"),
})
fake.auto.read_file = true
fake.onTool = function(name, args, onResult) onResult("文件内容") end
r, ok = SR.run("调查任务", false)
local startInfo, roundInfo, toolInfo, doneInfo = progressLog[1], progressLog[2], progressLog[3], progressLog[#progressLog]
check("progress start reported", startInfo ~= nil and startInfo.hasTask and startInfo.rounds == 0
  and startInfo.done == false, startInfo and startInfo.rounds)
check("progress round reported", roundInfo ~= nil and roundInfo.rounds == 1, roundInfo and roundInfo.rounds)
check("progress tool reported", toolInfo ~= nil and toolInfo.tool == "read_file", toolInfo and toolInfo.tool)
check("progress done reported", doneInfo ~= nil and doneInfo.done == true and doneInfo.tool == nil)
check("progress snapshot cleared", SR.progressInfo() == nil)

-- Controllable latch: drive cancellation/timeout without waiting 180 seconds.
local originalBridge = luajava
local onAwait
luajava = { bindClass = function(name)
  if name == "java.util.concurrent.CountDownLatch" then
    return function()
      return { countDown = function() end, await = function() if onAwait then onAwait() end end }
    end
  end
  if name == "java.util.concurrent.TimeUnit" then return { SECONDS = "seconds" } end
  error("Unexpected class " .. name)
end }
local requestCallback, networkCancelled = nil, 0
local waits = 0
onAwait = function() waits = waits + 1 end
for _, invalid in ipairs({
  { name = "run_subtask", arguments = "{}" },
  { name = "update_todos", arguments = "{}" },
  { name = "read_file", arguments = "[]" },
  { name = "read_file", arguments = "{" },
  { name = "apply_patch", arguments = "{}" },
}) do
  reset({ function(_, cb)
    cb.onToolCalls({ { id = "first", name = "read_file", arguments = "{}" }, invalid },
      "", nil, nil, nil, { read_file = true, run_subtask = true, update_todos = true })
  end })
  fake.auto.apply_patch = true
  r, ok = SR.run("validate batch", false)
  check("reject entire batch before dispatch: " .. invalid.name, not ok and #executed == 0 and waits == 0)
end
reset({ function() error("model launch failed") end })
r, ok = SR.run("launch failure", false)
check("launch failure releases ownership without waiting", not ok and not SR.isRunning() and waits == 0)
reset({ stepTool("confirm", "apply_patch") })
fake.confirm.apply_patch = true
fake.onConfirm = function() error("dialog unavailable") end
r, ok = SR.run("confirmation failure", false)
check("confirmation exception releases ownership", not ok and not SR.isRunning() and #executed == 0 and waits == 0)
reset({ stepTool("empty", "read_file"), function(_, cb) cb.onEmptyAfterTools() end })
fake.onTool = function(_, _, done) done("ok", true) end
r, ok = SR.run("empty after tools callback", false)
check("new task accepts the real empty-after-tools callback", ok and waits == 0 and r:find("未返回总结文本", 1, true))

reset({ function(_, cb)
  requestCallback = cb
  return { cancel = function() networkCancelled = networkCancelled + 1; cb.onError("cancelled") end }
end })
onAwait = function() SR.cancel() end
r, ok = SR.run("pending network", false)
check("cancel stops the returned network handle", not ok and networkCancelled == 1 and not SR.isRunning())
requestCallback.onDone("late success")
check("cancelled request cannot report late usage", not SR.isRunning())

local lateAllow, lateDeny
reset({ stepTool("late", "apply_patch") })
fake.confirm.apply_patch = true
fake.onConfirm = function(_, _, allow, deny) lateAllow, lateDeny = allow, deny end
fake.onTool = function() error("expired confirmation must not execute") end
onAwait = function() end
r, ok = SR.run("pending confirmation", false)
check("pending confirmation times out", not ok and r:find("超时", 1, true) and not SR.isRunning())
lateAllow(); lateDeny()
check("old confirmation is inert after timeout", #executed == 0)
reset({ function(_, cb) lateAllow(); cb.onDone("new task") end })
r, ok = SR.run("new owner", false)
check("old allow cannot execute in a new subagent", ok and #executed == 0)

reset({ function(_, cb)
  requestCallback = cb
  return { cancel = function() networkCancelled = networkCancelled + 1 end }
end })
local before = networkCancelled
r, ok = SR.run("network timeout", false)
check("timeout stops the live network handle", not ok and networkCancelled == before + 1)

reset({ stepTool("child", "read_file") })
fake.auto.read_file = true
local lateToolResult, childCancelled = nil, 0
fake.onTool = function(_, _, cb)
  lateToolResult = cb
  return { cancel = function() childCancelled = childCancelled + 1 end }
end
r, ok = SR.run("tool timeout", false)
check("timeout delegates child cancellation to its executor", not ok and captured.cancelToolCount == 1 and childCancelled == 1)
lateToolResult("late result")
check("late child result cannot resume the timed-out subagent", not SR.isRunning())

reset({ function() end })
local queue, inMain, wrongThread = {}, false, false
SR.configure({
  postToMain = function(fn) queue[#queue + 1] = fn end,
  onProgress = function() if not inMain then wrongThread = true end end,
})
local function drainMain()
  inMain = true
  while #queue > 0 do table.remove(queue, 1)() end
  inMain = false
end
onAwait = drainMain
r, ok = SR.run("timeout progress", false)
drainMain()
check("timeout progress and cleanup are posted to the main thread", not ok and not wrongThread)
reset({ stepTool("write-child", "apply_patch") })
fake.auto.apply_patch = true
local waitEnd, lateFile
fake.onTool = function(_, _, cb, options)
  waitEnd, lateFile = options.onWaitEnd, cb
  return { taskId = "child-id", cancel = function() end }
end
onAwait = function() waitEnd({ taskId = "child-id", waitState = "timed_out", fileMutation = true }) end
local scope = { projectPath = "/proj", conversationId = "conv", generation = 5 }
r, ok = SR.run("write with identity", false, { taskId = "parent-id", scope = scope })
local metadata = executed[1].options
check("child inherits parent scope and identity", metadata.scope == scope
  and metadata.parentId == "parent-id" and metadata.toolCallId == "write-child")
check("timeout does not claim file termination", not ok and r:find("文件事务结果待确认", 1, true)
  and not r:find("自动终止", 1, true))
lateFile("committed", true, { outcome = "committed" }, { taskId = "child-id" })
check("late file callback cannot restart child", not SR.isRunning())

reset({ stepTool("thread-child", "read_file") })
fake.auto.read_file = true
fake.onTool = function() return { cancel = function() if not inMain then wrongThread = true end end } end
queue, wrongThread = {}, false
SR.configure({ postToMain = function(fn) queue[#queue + 1] = fn end })
onAwait = drainMain
r, ok = SR.run("worker timeout cancellation", false)
check("timeout cancellation waits for owner thread", not ok and captured.cancelToolCount == nil)
drainMain()
check("child cancellation only on main", captured.cancelToolCount == 1 and not wrongThread)

reset({ function(_, cb) requestCallback = cb end })
onAwait = function() requestCallback.onDone("won race") end
r, ok = SR.run("completion at timeout boundary", false)
check("completion wins before timeout observation", ok and r == "won race" and not SR.isRunning())
reset({ function(_, cb) requestCallback = cb end })
onAwait = function()
  SR.cancel("unrelated-parent")
  check("parent-filtered cancel ignores another task", SR.isRunning())
  SR.cancel("owned-parent")
end
r, ok = SR.run("parent cancellation", false, { taskId = "owned-parent", scope = scope })
check("matching parent cancels child loop", not ok and not SR.isRunning())
requestCallback.onDone("late parent success")
check("cancelled parent cannot resume child", not SR.isRunning())
reset({ stepTool("late-file-child", "apply_patch") })
fake.auto.apply_patch = true
local childCallback, childOptions, forwarded
fake.onTool = function(_, _, cb, opts)
  childCallback, childOptions = cb, opts
  return { taskId = "late-child", cancel = function() end }
end
onAwait = function() childOptions.onWaitEnd({ waitState = "timed_out" }) end
local context = { taskId = "late-parent", scope = scope, onLateFileResult = function(text, flag, effects, info)
  forwarded = { text = text, ok = flag, effects = effects, info = info, main = inMain }
end }
r, ok = SR.run("late child facts", false, context)
queue = {}
SR.configure({ postToMain = function(fn) queue[#queue + 1] = fn end })
local finalFact = { transactionId = "late-tx", outcome = "committed" }
childCallback("committed", true, finalFact, { taskId = "late-child" })
check("late child observer is posted rather than called from worker", forwarded == nil)
drainMain()
check("late child observer receives fact on owner without resuming", forwarded and forwarded.main
  and forwarded.effects == finalFact and forwarded.ok and forwarded.info.taskId == "late-child" and not SR.isRunning())
luajava = originalBridge

if failures == 0 then print("ALL-PASS") else print("FAILURES: " .. failures) end
