--- 子代理运行器：以隔离上下文执行主代理委派的单个任务并回传精简结果。
--- 能力（模型请求/工具执行/确认钩子/主线程投递）全部经 configure 注入，
--- 本模块不 require 其他 agent 模块，无循环依赖，可在独立 LuaJ 运行时测试。
--- 线程模型：run() 在工具执行线程同步等待（同 run_project 的阻塞模式），
--- 内部步骤经 postToMain 在主线程异步推进，与 UI/确认对话框同线程。
local _M = {}

local config = nil
local current = nil
local subSerial = 0

local function c()
  if not config then error("SubagentRunner 未配置") end
  return config
end

--- 合并式配置：ChatUI 可在 AgentChat 配置后再补 UI 钩子（状态条/用量上报）
function _M.configure(options)
  config = config or {}
  for key, value in pairs(options or {}) do config[key] = value end
end

function _M.isRunning()
  return current ~= nil
end

--- 用户停止/回合作废时由 AgentTurn 调用：立即中止当前子代理并唤醒阻塞等待
function _M.cancel(parentTaskId)
  if parentTaskId ~= nil and (not current or current.parentTaskId ~= parentTaskId) then return end
  if current and not current.done then
    current.cancelled = true
    if current.finish then
      pcall(function() current.finish("子任务已被用户停止", false) end)
    end
  end
end

--- 当前子代理运行快照；无运行中子代理返回 nil。
--- 供 UI 在消息列表重建后恢复实时卡片。
function _M.progressInfo()
  if not current then return nil end
  return {
    task = current.task,
    rounds = current.rounds,
    tool = current.currentTool,
    done = current.done,
  }
end

local postToMain
local function notifyProgress(state)
  local report = config and config.onProgress
  if not report then return end
  local snapshot = {
    task = state.task,
    rounds = state.rounds,
    tool = state.currentTool,
    done = state.done,
  }
  pcall(postToMain, function()
    if state.serial ~= subSerial then return end
    if current and current ~= state then return end
    if state.done and not snapshot.done then return end
    pcall(report, snapshot)
  end)
end

postToMain = function(fn)
  local post = config and config.postToMain
  if post then return post(fn) end
  if activity then
    pcall(function() activity.runOnUiThread(fn) end)
  else
    fn()
  end
end

--- 创建轻量同步等待/唤醒原语：
--- 优先使用 JSE 原生标准的 java.util.concurrent.CountDownLatch(1)，出让 CPU 挂起，零忙等消耗；
--- 同步测试不需要等待；生产环境由 CountDownLatch 唤醒。
local function createSyncEvent()
  local ok, LatchClass = pcall(function()
    return luajava.bindClass("java.util.concurrent.CountDownLatch")
  end)
  local latch = ok and LatchClass and LatchClass(1)
  return {
    notify = function()
      if latch then pcall(function() latch.countDown() end) end
    end,
    await = function(timeoutSec)
      if latch then
        pcall(function()
          local TimeUnit = luajava.bindClass("java.util.concurrent.TimeUnit")
          latch.await(timeoutSec or 180, TimeUnit.SECONDS)
        end)
      end
    end,
  }
end

--- 子代理可用工具：完整内置工具，但排除委派与任务计划（防递归、计划归主代理）
local function subTools()
  local source = c().getBuiltinTools and c().getBuiltinTools() or {}
  local tools, names = {}, {}
  for _, tool in ipairs(source) do
    local fn = tool["function"]
    local name = fn and fn.name or tool.name
    if name and name ~= "run_subtask" and name ~= "update_todos" then
      tools[#tools + 1] = tool
      names[name] = true
    end
  end
  return tools, names
end

local function buildPrompt()
  local base = c().getSystemPrompt and c().getSystemPrompt() or ""
  return base .. [[

# 子代理模式
你正以子代理身份独立执行一个委派任务，不与用户直接对话：
- 只完成给定任务并把最终结果输出给主代理；结果应自包含：结论、关键文件位置、遇到的阻塞。不相关的过程细节不要写。
- 你的回复不会进入用户界面，主代理只会收到你的最终文本。
- 你没有 run_subtask 与 update_todos；任务计划由主代理维护，不要建议用户修改计划。
- 工具确认策略与主代理完全一致；被拒绝时调整方案或说明阻塞，不要重试相同调用。]]
end

local TextUtil = require("mods.utils.TextUtil")

local function capResult(text, limit)
  local raw = tostring(text or "")
  local capped = TextUtil.utf8Cap(raw, limit)
  if #capped < #raw then capped = capped .. "…（已截断）" end
  return capped
end

--- 执行子任务。在工具执行线程调用，同步阻塞直至完成或被取消。
--- 返回 (resultText, ok)；ok=false 表示被停止/失败。
function _M.run(task, lightweight, taskContext)
  if current then return "已有一个子代理在运行，请等待其完成后再委派", false end
  task = tostring(task or "")
  if task == "" then return "子任务描述为空，未执行", false end

  subSerial = subSerial + 1
  taskContext = type(taskContext) == "table" and taskContext or {}
  local state = { cancelled = false, done = false, result = nil, ok = false, rounds = 0 }
  state.serial = subSerial
  state.parentTaskId = taskContext.taskId
  state.task = task
  local messages

  -- 跟踪当前子代理派发的活跃网络请求句柄与工具 Job，取消或超时时联动中止底层任务
  local activeStreamCall = nil
  local activeToolJob = nil

  local syncEvent = createSyncEvent()
  local requestSerial = 0
  local function cancelHandle(handle)
    if handle then pcall(function() if handle.cancel then handle.cancel() end end) end
  end
  local function cancelToolJob(job)
    if not job then return end
    pcall(postToMain, function()
      if c().cancelToolJob then pcall(c().cancelToolJob, job)
      else cancelHandle(job) end
    end)
  end

  local function finish(result, ok)
    if state.done then return end
    state.done = true
    state.result = result
    state.ok = ok == true
    state.currentTool = nil
    -- 中止可能仍在后台狂奔的网络请求或工具任务
    local stream = activeStreamCall
    if stream then pcall(postToMain, function() cancelHandle(stream) end) end
    cancelToolJob(activeToolJob)
    activeStreamCall, activeToolJob = nil, nil
    if not state.ok and c().cancelToolConfirm then
      pcall(postToMain, function()
        if state.serial == subSerial and (not current or current == state) then pcall(c().cancelToolConfirm) end
      end)
    end
    notifyProgress(state)
    if current == state then current = nil end
    syncEvent.notify()
  end
  state.finish = finish

  -- These callbacks cross owner-thread boundaries. A thrown launch or UI
  -- callback must wake the worker even when the caller swallows the error.
  local function guarded(fn)
    return function(...)
      if not pcall(fn, ...) then finish("子任务执行异常，已停止", false) end
    end
  end

  local function setStatus(text)
    local report = c().setStatus
    if report then pcall(report, text) end
  end

  -- 取消观察点统一终结：任何回调观察到 cancelled 都必须 finish，
  -- 否则工具线程的等待循环会悬空
  local function stopIfCancelled()
    if state.cancelled and not state.done then
      finish("子任务已被用户停止", false)
    end
  end

  local runToolCalls

  local step
  step = guarded(function()
    stopIfCancelled()
    if state.done then return end
    if not messages then
      messages = {
        { role = "system", content = buildPrompt() },
        { role = "user", content = task },
      }
    end
    state.rounds = state.rounds + 1
    -- 可选回合上限（默认 0 = 不限制）：超出即结束子任务
    local maxRounds = c().getMaxRounds and c().getMaxRounds() or 0
    if maxRounds > 0 and state.rounds > maxRounds then
      finish("已达到子代理回合上限（" .. maxRounds .. "），任务结束", false)
      return
    end
    state.currentTool = nil
    notifyProgress(state)
    local override = lightweight and c().getAuxModelConfig and c().getAuxModelConfig() or nil
    setStatus("子任务 #" .. subSerial .. " · 第 " .. state.rounds .. " 轮")
    requestSerial = requestSerial + 1
    local serial = requestSerial
    local completed = false
    local function liveRequest()
      return not state.done and not state.cancelled and current == state and serial == requestSerial
    end
    local tools, allowed = subTools()
    local call = c().sendStream(messages, {
      builtinTools = tools,
      validateRequest = liveRequest,
      modelOverride = override,
      onPrepared = function(usage)
        if not liveRequest() then return end
        local report = c().reportUsage
        if report and type(usage) == "table" and usage.used then pcall(report, usage.used) end
      end,
      onUsage = function(usage)
        local report = c().reportMeasuredUsage
        if liveRequest() and report then pcall(report, usage) end
      end,
      onToolCalls = guarded(function(toolCalls, text, reasoningContent, responseOutput, responseOrigin, advertised)
        stopIfCancelled()
        if not liveRequest() or completed then return end
        completed = true
        activeStreamCall = nil
        -- 与主回合一致的可移植工具历史格式
        local assistantMsg = { role = "assistant" }
        if text and text ~= "" then assistantMsg.content = text end
        if reasoningContent and tostring(reasoningContent) ~= "" then
          assistantMsg.reasoning_content = tostring(reasoningContent)
        end
        if type(responseOutput) == "table" and #responseOutput > 0 and responseOrigin and responseOrigin ~= "" then
          assistantMsg.response_output = responseOutput
          assistantMsg.response_origin = responseOrigin
        end
        assistantMsg.tool_calls = {}
        local prepared = {}
        for _, tc in ipairs(toolCalls) do
          local raw = tc.arguments
          local decoded, args = pcall(json.decode, raw)
          if not decoded or type(args) ~= "table" or type(raw) ~= "string" or not raw:match("^%s*{") then
            finish("子任务工具参数无效，未执行本批工具", false)
            return
          end
          local name = c().normalizeToolName(tc.name, args)
          if not allowed[name] or (advertised and not advertised[name]) then
            finish("子任务请求了本轮不可用的工具，未执行本批工具", false)
            return
          end
          prepared[#prepared + 1] = { id = tc.id, name = name, args = args }
          assistantMsg.tool_calls[#assistantMsg.tool_calls + 1] = {
            id = tc.id,
            item_id = tc.item_id,
            type = "function",
            ["function"] = { name = tc.name, arguments = tc.arguments },
          }
          if tc.legacy_function_call then assistantMsg.legacy_function_call = true end
        end
        messages[#messages + 1] = assistantMsg
        runToolCalls(prepared, 1, function()
          postToMain(step)
        end)
      end),
      onEmptyAfterTools = function()
        if not liveRequest() or completed then return end
        completed, activeStreamCall = true, nil
        finish("子代理已完成工具操作，但未返回总结文本。可直接检查相关文件或让其补充说明。", true)
      end,
      onDone = function(text, incomplete)
        if not liveRequest() or completed then return end
        completed = true
        activeStreamCall = nil
        text = tostring(text or ""):match("^%s*(.-)%s*$") or ""
        if incomplete then
          finish("子代理回复未完成" .. (text ~= "" and ("：\n" .. text) or "。"), false)
        elseif text == "" then
          finish("子代理已完成工具操作但未返回总结文本；可直接检查相关文件或让其补充说明。", true)
        else
          finish(text, true)
        end
      end,
      onError = function(err)
        if not liveRequest() or completed then return end
        completed = true
        activeStreamCall = nil
        if tostring(err):lower():match("cancel") then
          finish("子任务已被用户停止", false)
        else
          finish("子任务请求失败: " .. tostring(err), false)
        end
      end,
    })
    if state.done or state.cancelled then
      if not state.ok then cancelHandle(call) end
    elseif not completed and serial == requestSerial then activeStreamCall = call end
  end)

  runToolCalls = function(toolCalls, index, onAll)
    stopIfCancelled()
    if state.done then return end
    if index > #toolCalls then onAll() return end
    local tc = toolCalls[index]
    local args = tc.args
    local accepted, started = false, false
    local function waitTimedOut(info)
      return info and info.fileMutation and "子任务等待超时，已请求取消；文件事务结果待确认"
        or "子任务等待超时，已请求取消；执行结果未确认"
    end
    local function forwardLateFile(resultStr, toolOk, fileResult, taskInfo)
      if type(fileResult) ~= "table" or type(taskContext.onLateFileResult) ~= "function" then return end
      postToMain(function()
        pcall(taskContext.onLateFileResult, resultStr, toolOk, fileResult, taskInfo)
      end)
    end
    local function proceedWithResult(resultStr, toolOk, fileResult, taskInfo)
      stopIfCancelled()
      if state.done then
        forwardLateFile(resultStr, toolOk, fileResult, taskInfo)
        return
      end
      if current ~= state or accepted then return end
      if taskInfo and taskInfo.waitState == "timed_out" then
        finish(waitTimedOut(taskInfo), false)
        forwardLateFile(resultStr, toolOk, fileResult, taskInfo)
        return
      end
      accepted = true
      activeToolJob = nil
      messages[#messages + 1] = {
        role = "tool",
        tool_call_id = tc.id,
        content = tostring(resultStr or ""),
        tool_ok = toolOk,
        file_result = fileResult,
        task_info = taskInfo,
      }
      runToolCalls(toolCalls, index + 1, onAll)
    end
    local function execute()
      stopIfCancelled()
      if state.done or current ~= state or accepted or started then return end
      started = true
      state.currentTool = tc.name
      notifyProgress(state)
      local job = c().executeToolAsync(tc.name, args, guarded(proceedWithResult), {
        scope = taskContext.scope,
        parentId = taskContext.taskId or taskContext.parentId,
        toolCallId = tc.id,
        mcpToolNames = {}, -- Subagents receive only their restricted built-in tool list.
        onWaitEnd = function(info)
          if state.done or accepted or current ~= state then return end
          state.taskInfo = info
          finish(waitTimedOut(info), false)
        end,
      })
      if state.done or state.cancelled then
        if not state.ok then cancelToolJob(job) end
      elseif not accepted then activeToolJob = job end
    end
    -- 确认策略与主代理一致：自动批准直通；需确认的走全局确认钩子
    if c().shouldAutoApprove(tc.name, args) then
      execute()
    elseif c().requiresConfirmation(tc.name, args) or c().isDestructiveTool(tc.name) then
      c().showToolConfirm(tc.name, args, guarded(execute), guarded(function()
        if not started then proceedWithResult("用户拒绝执行此操作", false) end
      end))
    else
      execute()
    end
  end

  current = state
  notifyProgress(state)
  if not pcall(postToMain, step) then finish("子任务启动失败", false) end

  -- 若单测等环境已同步完成，直接返回；否则通过 CountDownLatch 挂起出让 CPU，直到主线程 finish() 精准唤醒
  if not state.done then
    syncEvent.await(180)
  end
  -- 若等待超时仍未完成，主动收口为超时状态，杜绝死锁与无谓轮询
  if not state.done then
    finish("子任务等待超时（180秒），已请求取消；已开始的操作可能尚未返回结果", false)
  end
  if current == state then current = nil end
  return capResult(state.result, 4000), state.ok
end

return _M
