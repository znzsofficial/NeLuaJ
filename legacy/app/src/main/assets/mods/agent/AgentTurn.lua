--- Agent 回合状态机：generation 守卫、加载状态、keepalive、压缩触发、
--- 请求生命周期与工具循环。UI 通过 configure 注入视图钩子参与渲染与确认，
--- 本模块不持有任何视图引用；后台执行（前台服务）可直接观察和驱动本模块。
local _M = {}

local AgentChat = require("mods.agent.AgentChat")
local Session = require("mods.agent.SessionState")
local AsyncScope = require("mods.agent.AsyncScope")
local TodoManager = require("mods.agent.TodoManager")
local SubagentRunner = require("mods.agent.SubagentRunner")
local Contracts = require("mods.agent.Contracts")
local ToolRegistry = require("mods.agent.ToolRegistry")
local McpJson = require("mods.agent.McpJson")
local S = res.string


-- ─── 视图钩子（ChatUI 在 configure 时注入）──

local hooks = {}

-- ─── 回合状态 ──
-- loading 与原 ChatUI.isLoading 语义一致；generation/stopRequested/
-- activeStream/failedToolCalls/retryInfo 亦与原模块级状态一一对应。

local state = {
  loading = false,
  loadingStatus = nil,
  generation = 0,
  stopRequested = false,
  activeStream = nil,
  activeModelRequest = nil,
  activeToolStop = nil,
  retryInfo = setmetatable({}, { __mode = "k" }),
  failedToolCalls = {},
}
local nextStreamId = 0

local function streamSnapshot()
  local stream = state.activeStream
  if not stream then return nil end
  return { id = stream.id, generation = stream.generation, text = stream.text }
end

local function publishStream()
  if hooks.onStreamChanged then pcall(hooks.onStreamChanged, streamSnapshot()) end
end

local function clearStream()
  state.activeStream = nil
  publishStream()
end

local function beginModelRequest()
  local request = {}
  state.activeModelRequest = request
  return request
end

local function finishModelRequest(request)
  if state.activeModelRequest == request then state.activeModelRequest = nil end
end

local function attachModelHandle(request, handle)
  if request.cancelled and handle then pcall(handle.cancel)
  elseif state.activeModelRequest == request then request.handle = handle end
end

local function cancelModelRequest(savePartial)
  local request = state.activeModelRequest
  if not request then return end
  state.activeModelRequest = nil
  request.cancelled = true
  if savePartial and request.savePartial then request.savePartial() end
  if request.handle then pcall(request.handle.cancel) end
end

local function getMessages() return Session.messages() end

local function captureScope()
  state.scope = AsyncScope.capture(Session.projectPath(), Session.id(), state.generation)
end

local function isCurrentScope(scope)
  return scope and AsyncScope.matches(scope, Session.projectPath(), Session.id(), state.generation)
end

-- generation 相同只说明没有被 invalidate。还要核对请求开始时的工程和会话。
local function isCurrent(generation)
  return generation == state.generation
    and AsyncScope.matches(state.scope, Session.projectPath(), Session.id(), generation)
end

-- ─── 前台保活服务：回合进行中提升进程优先级并持有唤醒锁，息屏也能继续。
-- pcall 兜底：旧安装或类缺失时静默降级，绝不影响对话本身。

local function keepAliveAcquire()
  pcall(function()
    luajava.bindClass("com.nekolaska.ai.AgentKeepAliveService").acquire(activity)
  end)
end

local function keepAliveRelease()
  pcall(function()
    luajava.bindClass("com.nekolaska.ai.AgentKeepAliveService").release(activity)
  end)
end

-- ─── 加载状态 ──

function _M.showLoading()
  local was = state.loading
  state.loading = true
  if not was then state.loadingStatus = S.ai_generating end
  -- 会话级“任务进行中”标记：进程被杀后用于中断提示；仅在状态翻转时落盘
  if not was and hooks.setConversationRunning then pcall(hooks.setConversationRunning, true) end
  if hooks.showViews then pcall(hooks.showViews) end
end

function _M.setLoadingStatus(text)
  if state.loading then state.loadingStatus = text end
  if hooks.setLoadingStatusView then pcall(hooks.setLoadingStatusView, text, state.loading) end
end

function _M.hideLoading(saveResult)
  local was = state.loading
  state.loading = false
  state.loadingStatus = nil
  keepAliveRelease()
  if saveResult then
    -- Commit the final message and the idle marker together before settlement callbacks.
    pcall(hooks.saveHistory, { running = false })
  elseif was and hooks.setConversationRunning then
    pcall(hooks.setConversationRunning, false)
  end
  -- 回合从进行中转为空闲时通知 UI（会话标题生成等收尾动作）
  if was and hooks.onTurnSettled then pcall(hooks.onTurnSettled) end
  if hooks.hideViews then pcall(hooks.hideViews) end
end

function _M.isActive() return state.loading end
function _M.loadingStatus() return state.loadingStatus end

function _M.hasPendingFileResult()
  -- Delegated file work shares the turn scope, even when only the parent tool
  -- has a message. Its native transaction can outlive parent cancellation.
  if AgentChat.hasPendingFileMutation and isCurrentScope(state.scope)
      and AgentChat.hasPendingFileMutation(state.scope) then return true end
  if not AgentChat.getTaskSnapshot then return false end
  local messages = getMessages()
  for i = #messages, 1, -1 do
    local message = messages[i]
    if message.role == "user" then break end
    local info = message.task_info
    if message.role == "tool" and not message.file_result and type(info) == "table" and info.fileMutation and info.taskId then
      local live = AgentChat.getTaskSnapshot(info.taskId)
      if live and (live.executionState == "queued" or live.executionState == "running") then return true end
    end
  end
  return false
end

function _M.generation() return state.generation end

function _M.activeStream() return streamSnapshot() end

function _M.rerenderStream()
  local stream = state.activeStream
  if stream and stream.generation == state.generation then
    publishStream()
  end
end

function _M.bumpGeneration()
  state.generation = state.generation + 1
  return state.generation
end

local function retryInfoFor(message)
  local info = message and message.request_error and state.retryInfo[message]
  if info and info.conversationId == Session.id() and info.projectPath == Session.projectPath() then
    return info
  end
end

function _M.retryPayloadFor(message)
  local info = retryInfoFor(message)
  return info and info.payload
end

local function finishActiveTool()
  local stopTool = state.activeToolStop
  state.activeToolStop = nil
  if stopTool then pcall(stopTool) end
end

-- 用户主动停止时立即保存部分文本，网络层可能不会回调。
function _M.requestStop()
  local duringPreparation = state.loading and state.activeModelRequest and state.activeModelRequest.preparingTurn
  state.stopRequested = true
  finishActiveTool()
  pcall(SubagentRunner.cancel)
  if hooks.cancelToolConfirm then pcall(hooks.cancelToolConfirm) end
  cancelModelRequest(true)
  if duringPreparation and isCurrentScope(state.scope) then
    local messages = getMessages()
    messages[#messages + 1] = { role = "assistant", content = "", continuation_state = "stopped" }
    pcall(hooks.saveHistory)
    pcall(hooks.refreshMessageList)
  end
  if AgentChat.cancelPendingTools then pcall(AgentChat.cancelPendingTools) end
  _M.hideLoading()
end

-- 彻底作废当前回合：切工程、清空会话、新建会话时调用。
function _M.invalidate()
  state.stopRequested = true
  -- 旧会话仍绑定时先配对已声明的工具，再拒绝旧回调。
  finishActiveTool()
  state.generation = state.generation + 1
  state.editorMessage, state.editorContent = nil, nil
  clearStream()
  pcall(SubagentRunner.cancel)
  if hooks.cancelToolConfirm then pcall(hooks.cancelToolConfirm) end
  cancelModelRequest()
  if AgentChat.cancelPendingTools then pcall(AgentChat.cancelPendingTools) end
  _M.hideLoading()
  state.stopRequested = false
  return state.generation
end

-- ─── 工具循环（确认对话框在 UI 钩子里做）──

local executeToolCalls

local function appendStoppedTools(toolCalls, index, pendingText, taskInfo, remainingText, pendingState)
  local messages = getMessages()
  local placeholder
  -- Responses API 要求每个 function_call 都有配对的 function_call_output，
  -- 即使中途停止也要为剩余调用补上结果。
  for remaining = index, #toolCalls do
    local call = toolCalls[remaining]
    messages[#messages + 1] = {
      role = "tool",
      tool_call_id = call.id,
      content = remaining == index and pendingText or remainingText or S.ai_stopped,
      tool_ok = false,
      tool_state = remaining == index and pendingState or "not_run",
      task_info = remaining == index and taskInfo or nil,
    }
    if remaining == index then placeholder = messages[#messages] end
  end
  return placeholder
end

local function markToolsStopped()
  local messages = getMessages()
  local stateMessage = messages[#messages]
  if stateMessage and stateMessage.role == "tool" then
    stateMessage.continuation_state = "stopped"
  end
end

local function refreshEditor()
  pcall(function()
    if MainActivity and MainActivity.RecyclerView then MainActivity.RecyclerView.update() end
  end)
end

local function publishToolHistory()
  local called, saved = pcall(hooks.saveHistory)
  local refreshed, rendered = pcall(hooks.refreshMessageList)
  return called and saved ~= false and refreshed and rendered ~= false
end

local function stopToolTurn(turnScope)
  if not isCurrentScope(turnScope) then return end
  state.stopRequested = true
  _M.hideLoading()
  if isCurrentScope(turnScope) then clearStream() end
end

local function stopForHistoryError(toolCalls, index, turnScope)
  if not isCurrentScope(turnScope) then return end
  appendStoppedTools(toolCalls, index, nil, nil, S.ai_tool_skipped_history)
  markToolsStopped()
  stopToolTurn(turnScope)
  publishToolHistory()
  if hooks.onRequestError then pcall(hooks.onRequestError, S.ai_tool_turn_history_failed) end
end

-- 并行批次执行：整批只读工具并发调度，结果全部回调后按调用顺序落盘，
-- 产生的历史与串行路径完全一致（配对顺序确定）。停止时先结算批次，
-- 再精确取消尚未完成的本批句柄，避免同步取消回调重新推进回合。
local function executeToolCallsParallel(calls, toolCalls, results, onAllDone, generation, turnScope)
  local total = #calls
  local pending = total
  local collected = {}
  local taskInfos = {}
  local handles, cancelled = {}, {}
  local stoppingBatch = false
  local function cancelPending(i)
    local handle = handles[i]
    if not collected[i] and not cancelled[i] and type(handle) == "table" and handle.cancel then
      cancelled[i] = true
      pcall(handle.cancel)
    end
  end
  local settled = false
  local stopBatch
  local function flush(stopping)
    if settled or not isCurrentScope(turnScope) then return end
    settled = true
    stoppingBatch = stopping
    if stopping then
      for i = 1, total do cancelPending(i) end
    end
    if not isCurrentScope(turnScope) then return end
    if state.activeToolStop == stopBatch then state.activeToolStop = nil end
    local messages = getMessages()
    for j = 1, total do
      local entry = collected[j]
      local content = entry and tostring(entry.result or "") or S.ai_stopped
      local toolOk, fileResult = false, nil
      if entry then toolOk, fileResult = entry.ok, entry.fileResult end
      local info = entry and entry.taskInfo or taskInfos[j]
      local toolState
      if info and info.waitState == "timed_out" then toolState = "unconfirmed"
      elseif not entry then toolState = info and "unconfirmed" or "not_run" end
      messages[#messages + 1] = { role = "tool", tool_call_id = calls[j].id, content = content,
        tool_ok = toolOk, file_result = fileResult, file_read = entry and entry.readFact,
        task_info = info, tool_state = toolState }
      results[#results + 1] = { tool_call_id = calls[j].id, content = content,
        tool_ok = toolOk, file_result = fileResult, task_info = entry and entry.taskInfo or taskInfos[j] }
      if entry then
        state.failedToolCalls[entry.key] = entry.ok == false and content:sub(1, 1000) or nil
      end
    end
    if stopping then markToolsStopped() end
    local published = publishToolHistory()
    if not stopping then
      if published then onAllDone(results)
      else stopForHistoryError(toolCalls, total + 1, turnScope) end
    end
  end
  stopBatch = function() flush(true) end
  state.activeToolStop = stopBatch
  _M.setLoadingStatus(S.ai_tool_pending .. " · " .. S.ai_parallel_batch:format(total))
  for i = 1, total do
    if settled or state.stopRequested or not isCurrentScope(turnScope) then break end
    local call = calls[i]
    local tc = toolCalls[i]
    tc.name = call.name
    local argsEncoded, encodedArgs = pcall(json.encode, call.args)
    local toolCallKey = call.name .. "\n"
      .. (argsEncoded and tostring(encodedArgs) or tostring(tc.arguments or ""))
    local handle = AgentChat.executeToolAsync(call.name, call.args, function(resultStr, toolOk, fileResult, taskInfo, readFact)
      -- 严格时空守卫：世代或会话作用域已失效时，绝对禁止向活跃会话追加数据
      if settled or collected[i] or (generation and not isCurrent(generation)) or not isCurrentScope(turnScope) then return end
      collected[i] = { id = call.id, result = resultStr, ok = toolOk, key = toolCallKey,
        fileResult = fileResult, taskInfo = taskInfo, readFact = readFact }
      pending = pending - 1
      if taskInfo and taskInfo.waitState == "timed_out" then
        state.stopRequested = true
        flush(true)
        _M.hideLoading()
        return
      end
      if state.stopRequested then flush(true)
      elseif pending == 0 then flush(false) end
    end, { scope = turnScope, toolCallId = call.id, onWaitEnd = function(info)
      if settled or not isCurrentScope(turnScope) or collected[i] then return end
      taskInfos[i] = info
      state.stopRequested = true
      flush(true)
      _M.hideLoading()
    end })
    handles[i] = handle
    if stoppingBatch then cancelPending(i) end
    if type(handle) == "table" then taskInfos[i] = taskInfos[i] or { taskId = handle.taskId, scope = turnScope, toolCallId = call.id } end
  end
end

executeToolCalls = function(toolCalls, index, results, onAllDone, generation, mcpContext)
  if generation and not isCurrent(generation) then return end
  if state.stopRequested then return end
  -- 首轮先尝试整批并行：全部为只读白名单且免确认时并发执行；
  -- 混批、含写入/需确认/重复失败调用时自动回退串行路径，语义不变
  if index == 1 and AgentChat.classifyParallelBatch then
    local calls = AgentChat.classifyParallelBatch(toolCalls, { failedToolCalls = state.failedToolCalls })
    if calls then
      local parallelScope = AsyncScope.capture(Session.projectPath(), Session.id(), generation or state.generation)
      executeToolCallsParallel(calls, toolCalls, results, onAllDone, generation, parallelScope)
      return
    end
  end
  if index > #toolCalls then
    -- 文件操作后刷新编辑器
    refreshEditor()
    onAllDone(results)
    return
  end

  local tc = toolCalls[index]
  local args = {}
  local argsOk, argsError = pcall(function() args = json.decode(tc.arguments) end)
  if not argsOk or type(args) ~= "table" then
    args = {}
    argsError = argsOk and "工具参数必须是 JSON 对象" or tostring(argsError)
  end
  tc.name = AgentChat.normalizeToolName(tc.name, args)
  local mcp = tc.name:match("^mcp::") or tc.name:match("^mcp__")
  if tc.name == "run_lua" and (not args.code or args.code == "") and args.content then
    args.code = args.content
    args.content = nil
  end
  local argumentKey = tostring(tc.arguments or "")
  if mcp then
    local key = McpJson.argumentKey(tc.arguments)
    argumentKey = key and ("json:" .. key) or ("raw:" .. argumentKey)
  else
    local encoded, value = pcall(json.encode, args)
    if encoded then argumentKey = tostring(value) end
  end
  local toolCallKey = tc.name .. "\n" .. argumentKey

  local stopped = false
  local accepted = false
  local started = false
  local taskHandle, taskInfo, placeholder
  local turnScope = AsyncScope.capture(Session.projectPath(), Session.id(), generation or state.generation)
  local parentTaskId, parentBaseContent
  local earlyChildFacts = {}
  local function applyChildFacts(message, childFacts)
    message.child_file_results = childFacts
    local lines = { parentBaseContent, "子任务文件事务最终事实（不代表父任务整体成功）：" }
    for _, fact in ipairs(childFacts) do
      lines[#lines + 1] = tostring(fact.file_result.transactionId or "未知事务") .. " · "
        .. tostring(fact.file_result.outcome or "结果已返回") .. "：" .. tostring(fact.content or "")
    end
    message.content = table.concat(lines, "\n")
  end
  local function recordParent(message)
    if tc.name ~= "run_subtask" then return end
    parentTaskId = message.task_info and message.task_info.taskId
    parentBaseContent = tostring(message.content or "")
    if #earlyChildFacts > 0 then applyChildFacts(message, earlyChildFacts) end
    earlyChildFacts = nil
  end
  local function onLateFileResult(text, ok, fileResult, childInfo, parentInfo)
    if tc.name ~= "run_subtask" or type(fileResult) ~= "table" or not isCurrentScope(turnScope) then return end
    local parent, childFacts = nil, earlyChildFacts
    if parentBaseContent ~= nil then
      -- Reopening this conversation can reload its messages in the same generation.
      if not parentTaskId or (parentInfo and parentInfo.taskId ~= parentTaskId) then return end
      local messages = getMessages()
      for i = #messages, 1, -1 do
        local message = messages[i]
        local info = message.task_info
        if message.role == "tool" and message.tool_call_id == tc.id
            and type(info) == "table" and info.taskId == parentTaskId then
          parent = message
          break
        end
      end
      if not parent then return end
      childFacts = parent.child_file_results or {}
    end
    local id = fileResult.transactionId or (childInfo and childInfo.transactionId)
    local entry = { content = text, tool_ok = ok, file_result = fileResult, task_info = childInfo,
      parent_task_id = parentInfo and parentInfo.taskId }
    local replaced = false
    for i, fact in ipairs(childFacts) do
      local oldId = fact.file_result.transactionId or (fact.task_info and fact.task_info.transactionId)
      if (id and oldId == id) or (not id and fact.file_result == fileResult) then
        childFacts[i], replaced = entry, true
        break
      end
    end
    if not replaced then childFacts[#childFacts + 1] = entry end
    if parent then
      applyChildFacts(parent, childFacts)
      publishToolHistory()
    end
  end
  local function finish(pendingText)
    if not stopped and not accepted and isCurrentScope(turnScope) then
      stopped = true
      if not taskInfo and type(taskHandle) == "table" then
        taskInfo = AgentChat.getTaskSnapshot and AgentChat.getTaskSnapshot(taskHandle.taskId)
          or { taskId = taskHandle.taskId, scope = turnScope, toolCallId = tc.id }
      end
      local entry = ToolRegistry.get(tc.name)
      local writing = started and ((entry and entry.fileMutation)
        or (taskInfo and taskInfo.fileMutation))
      local text = pendingText or (writing and S.ai_file_result_unconfirmed or (started and S.ai_tool_result_unconfirmed))
      if taskInfo and taskInfo.waitState == "timed_out" then
        text = writing and S.ai_file_timeout_unconfirmed or S.ai_tool_wait_timeout
      end
      placeholder = appendStoppedTools(toolCalls, index, text, taskInfo, nil, started and "unconfirmed" or nil)
      markToolsStopped()
      recordParent(placeholder)
      publishToolHistory()
      refreshEditor()
    end
  end

  local function proceedWithResult(resultStr, stopAfterResult, toolOk, fileResult, info, readFact, toolState)
    if not isCurrentScope(turnScope) then return end
    if info and info.resultUnconfirmed then toolState = "unconfirmed" end
    -- The final file fact may arrive during cancellation. Keep it in the
    -- stopped output rather than advancing the batch.
    if state.stopRequested and not stopped and not accepted and fileResult then
      taskInfo = info or taskInfo
      finish()
    end
    if not stopped and not accepted and info and info.waitState == "timed_out" then
      taskInfo = info
      state.stopRequested = true
      finish()
      if state.activeToolStop == finish then state.activeToolStop = nil end
      _M.hideLoading()
    end
    if stopped then
      if placeholder and fileResult and not accepted then
        accepted = true
        placeholder.content, placeholder.tool_ok = resultStr, toolOk
        placeholder.file_result, placeholder.task_info = fileResult, info or taskInfo
        placeholder.tool_state = nil
        publishToolHistory()
      end
      return
    end
    -- 仅清属于自己的停止句柄：过期回调不得抹掉当前回合的句柄
    if state.activeToolStop == finish then state.activeToolStop = nil end
    if stopped or accepted or state.stopRequested or not isCurrentScope(turnScope) then return end
    accepted = true
    results[#results + 1] = {
      tool_call_id = tc.id,
      content = resultStr,
      tool_ok = toolOk,
      file_result = fileResult,
      file_read = readFact,
      task_info = info,
      tool_state = toolState,
    }
    -- Persist each completed tool before proceeding. A later stop must not
    -- lose evidence of already-executed operations from the conversation.
    local messages = getMessages()
    messages[#messages + 1] = {
      role = "tool",
      tool_call_id = tc.id,
      content = resultStr,
      tool_ok = toolOk,
      file_result = fileResult,
      file_read = readFact,
      task_info = info,
      tool_state = toolState,
    }
    recordParent(messages[#messages])
    -- 任务计划状态在主线程提交：update 在工具线程只做规范化，
    -- 此处与下方 saveHistory 合并为一次落盘（携带 tool 结果与新计划）
    if tc.name == "update_todos" then pcall(TodoManager.commitPending) end
    -- 执行器的结构化标志优先（true=成功，false=失败）；旧式工具（nil）回退到文本嗅探
    local failed = toolOk == false
    if toolOk == nil then
      local classified, isError = pcall(hooks.isToolError, tc.name, resultStr)
      failed = classified and isError
    end
    if failed then
      state.failedToolCalls[toolCallKey] = tostring(resultStr):sub(1, 1000)
    else
      state.failedToolCalls[toolCallKey] = nil
    end
    -- The remote operation may have committed. Do not run dependent tools or
    -- ask the model to continue until the user has checked the remote state.
    if info and info.resultUnconfirmed then
      appendStoppedTools(toolCalls, index + 1)
      markToolsStopped()
      stopToolTurn(turnScope)
      publishToolHistory()
      return
    end
    if stopAfterResult then
      appendStoppedTools(toolCalls, index + 1, nil, nil, S.ai_tool_skipped_repeated_failure)
      messages[#messages + 1] = {
        role = "assistant",
        local_notice = true,
        content = "工具调用已停止：相同的工具名和参数已失败，未继续重复执行。请检查上一次错误并修改请求。",
      }
      stopToolTurn(turnScope)
      publishToolHistory()
      return
    end
    if not publishToolHistory() then
      stopForHistoryError(toolCalls, index + 1, turnScope)
    elseif state.stopRequested and isCurrentScope(turnScope) then
      -- 当前调用的真实结果已在上文落盘，补齐从下一条开始的停止占位
      appendStoppedTools(toolCalls, index + 1)
      markToolsStopped()
      publishToolHistory()
    else
      executeToolCalls(toolCalls, index + 1, results, onAllDone, generation, mcpContext)
    end
  end

  local function executeCurrentTool()
    if started or accepted or stopped or state.stopRequested or not isCurrentScope(turnScope) then return end
    started = true
    taskHandle = AgentChat.executeToolAsync(tc.name, args, function(resultStr, toolOk, fileResult, info, readFact)
      proceedWithResult(resultStr, nil, toolOk, fileResult, info, readFact)
    end, {
      scope = turnScope, toolCallId = tc.id, rawArguments = mcp and tc.arguments or nil,
      mcpSnapshot = mcpContext and mcpContext.snapshot,
      mcpToolNames = mcpContext and mcpContext.names,
      onLateFileResult = onLateFileResult, onWaitEnd = function(info)
      if accepted or stopped or not isCurrentScope(turnScope) then return end
      taskInfo = info
      state.stopRequested = true
      finish()
      if state.activeToolStop == finish then state.activeToolStop = nil end
      _M.hideLoading()
    end })
  end

  state.activeToolStop = finish
  local named, displayName
  if hooks.toolDisplayName then named, displayName = pcall(hooks.toolDisplayName, tc.name) end
  _M.setLoadingStatus(S.ai_tool_pending .. " · " .. (named and displayName or tc.name))
  if stopped or not isCurrentScope(turnScope) then return end
  if argsError then
    local errorText = "工具参数 JSON 无效，未执行 " .. tostring(tc.name) .. ": " .. tostring(argsError)
    state.failedToolCalls[toolCallKey] = errorText
    proceedWithResult(errorText, nil, false)
    return
  end

  local previousFailure = state.failedToolCalls[toolCallKey]
  if previousFailure then
    proceedWithResult("为防止重复失败，未再次执行相同工具调用。\n前一次错误: " .. previousFailure, true, false)
    return
  end

  if AgentChat.shouldAutoApprove(tc.name, args) then
    executeCurrentTool()
  elseif (AgentChat.requiresConfirmation and AgentChat.requiresConfirmation(tc.name, args))
      or AgentChat.isDestructiveTool(tc.name) then
    _M.setLoadingStatus(S.ai_waiting_for_approval .. " · " .. (named and displayName or tc.name))
    local shown = pcall(hooks.showToolConfirm, tc.name, args, function()
      if (generation and not isCurrent(generation)) or state.stopRequested then
        finish()
        return
      end
      _M.setLoadingStatus(S.ai_tool_pending .. " · " .. (named and displayName or tc.name))
      executeCurrentTool()
    end, function()
      if started or accepted or stopped then return end
      if (generation and not isCurrent(generation)) or state.stopRequested then
        finish()
        return
      end
      proceedWithResult(S.ai_user_denied, nil, false, nil, nil, nil, "denied")
    end)
    if not shown and not started and not accepted and not stopped and isCurrentScope(turnScope) then
      state.activeToolStop = nil
      state.stopRequested = true
      finish(S.ai_tool_skipped_confirmation)
      stopToolTurn(turnScope)
    end
  else
    executeCurrentTool()
  end
end

-- ─── 请求生命周期 ──

local function latestUser(messages)
  for i = #messages, 1, -1 do
    if messages[i].role == "user" and not messages[i].compressed_summary then return messages[i] end
  end
end

local function saveRequestError(message, err, retryPayload, kind, failedUsed)
  local scope = state.scope
  if message then
    message.request_error = tostring(err)
    message.request_error_kind = kind
    state.retryInfo[message] = (retryPayload or failedUsed) and {
      payload = retryPayload, used = failedUsed, conversationId = Session.id(), projectPath = Session.projectPath(),
    } or nil
  end
  clearStream()
  _M.hideLoading(true)
  if not isCurrentScope(scope) then return end
  hooks.refreshMessageList()
  if hooks.onRequestError then hooks.onRequestError(err) end
end

local function prepareContext(history, options, force, onResult, preparingTurn)
  local scope = state.scope
  local preparation = beginModelRequest()
  preparation.preparingTurn = preparingTurn
  local completed = false
  local function complete(messages, compressed, candidate, errorCode)
    if completed then return end
    completed = true
    finishModelRequest(preparation)
    if not isCurrentScope(scope) or preparation.cancelled or state.stopRequested then return end
    onResult(messages, compressed, candidate, errorCode)
  end
  local launched, handle = pcall(AgentChat.buildCompressedApiMessages, history, complete, force, options)
  if not launched then complete(nil, false, nil, "prepare_failed")
  else attachModelHandle(preparation, handle) end
end

local function copyRequestValue(value, seen)
  if type(value) ~= "table" then return value end
  if seen[value] then return seen[value] end
  local copy = {}
  seen[value] = copy
  for key, item in pairs(value) do copy[key] = copyRequestValue(item, seen) end
  return copy
end

local function captureContext(userMsg, includeEditor, overrideHistory)
  local messages = getMessages()
  local user = latestUser(messages)
  if user ~= state.editorMessage or (userMsg and userMsg ~= "") then
    state.editorMessage, state.editorContent = user, userMsg
  end

  local history, original = overrideHistory, nil
  if not history then
    history = {}
    original = {}
    for i, message in ipairs(messages) do
      local copy = copyRequestValue(message, {})
      original[i] = copy
      if includeEditor and message == user and state.editorContent and state.editorContent ~= "" then
        history[i] = { role = "user", content = state.editorContent }
      else
        history[i] = copy
      end
    end
  end

  local checkpoint = not overrideHistory and Session.checkpoint() or nil
  local id, path, scope = Session.id(), Session.projectPath(), state.scope
  local options = AgentChat.captureContextOptions(path, checkpoint)
  local request = { history = history, options = options, user = user, transient = overrideHistory ~= nil }
  options.isScopeCurrent = function() return isCurrentScope(scope) and not state.stopRequested end
  options.isCheckpointCurrent = function(revision)
    if not options.isScopeCurrent() then return false end
    local current = Session.checkpoint()
    return current and current.revision == revision
  end
  if options.summaryOptions then
    options.summaryOptions.onPrepared = function(usage)
      if options.isScopeCurrent() and hooks.reportUsage then pcall(hooks.reportUsage, usage.used) end
    end
    options.summaryOptions.onUsage = function(usage)
      if options.isScopeCurrent() then Session.addReportedUsage(usage) end
    end
  end
  if not overrideHistory then
    options.onSummaryStart = function()
      if options.isScopeCurrent() then
        local ok, basis, reason = pcall(AgentChat.captureCheckpointBasis, id, path, original)
        request.basis = ok and basis or nil
        request.basisError = ok and reason or "prepare_failed"
      end
    end
  end
  return request
end

local function persistCheckpoint(request, candidate)
  if not request.basis then return false, request.basisError or "checkpoint_history_unavailable" end
  local ok, saved, checkpoint = pcall(AgentChat.saveCheckpoint, Session.id(), Session.projectPath(), candidate,
    request.basis, getMessages())
  if not ok then return false, "prepare_failed" end
  if not saved then return false, checkpoint end
  Session.setCheckpoint(checkpoint)
  request.options.checkpoint = checkpoint
  return true
end

local function acceptCheckpoint(request, candidate)
  if not candidate or request.transient then return true end
  local saved, err = persistCheckpoint(request, candidate)
  if saved then
    print(S.ai_compress_auto_done:format(candidate.through))
    return true
  end
  if err == "checkpoint_write_failed" then
    print(S.ai_checkpoint_save_failed)
    return true
  end
  return false
end

local function contextError(code)
  if code == "context_budget_exceeded" then return S.ai_context_budget_exceeded end
  if code == "context_changed" then return S.ai_request_expired end
  return S.ai_context_preparation_failed
end

function _M.sendRaw(apiMessages, isContinue, request)
  local generation = state.generation
  captureScope()
  local requestScope = state.scope
  local requestMessage = request and request.user or latestUser(getMessages())
  if requestMessage and requestMessage.request_error then
    requestMessage.request_error = nil
    requestMessage.request_error_kind = nil
    state.retryInfo[requestMessage] = nil
    hooks.saveHistory()
    hooks.refreshMessageList()
  end
  state.stopRequested = false
  local function isCurrentRequest() return isCurrentScope(requestScope) end
  if not isContinue then
    state.failedToolCalls = {}
  end
  _M.showLoading()
  keepAliveAcquire()

  -- 上下文用量显示：估算本次将发送的 token 数
  if hooks.updateContextUsage and not request then
    hooks.updateContextUsage(AgentChat.estimateApiMessagesUsage(apiMessages))
  end

  local fullResponse, interruptedText = "", ""
  local settled, preparedUsage
  nextStreamId = nextStreamId + 1
  local streamState = { id = nextStreamId, generation = generation, text = "" }
  local modelRequest = beginModelRequest()
  state.activeStream = streamState

  local function settle()
    if settled or not isCurrentRequest() then return false end
    settled = true
    finishModelRequest(modelRequest)
    return true
  end

  local function saveStoppedStream()
    if not settle() then return end
    local messages = getMessages()
    local text = fullResponse ~= "" and fullResponse or interruptedText
    messages[#messages + 1] = { role = "assistant", content = text, continuation_state = "stopped" }
    clearStream()
    pcall(hooks.saveHistory)
    pcall(hooks.refreshMessageList)
    return true
  end
  modelRequest.savePartial = saveStoppedStream
  publishStream()
  if modelRequest.cancelled or not isCurrentRequest() then return end

  local context = request and request.options
  local callbacks = {
    requestSnapshot = context and context.requestSnapshot,
    validateRequest = context and context.validateToolSnapshot,
    onPrepared = function(usage)
      if settled or not isCurrentRequest() or modelRequest.cancelled or type(usage) ~= "table" then return end
      preparedUsage = usage
      -- 会话用量统计：累计主请求数与估算输入 token（纯展示，不做限制）
      if hooks.reportUsage then pcall(hooks.reportUsage, usage.used) end
      if hooks.updateContextUsage then hooks.updateContextUsage(usage) end
    end,
    onUsage = function(usage)
      if settled or not isCurrentRequest() or modelRequest.cancelled then return end
      Session.addReportedUsage(usage)
      if preparedUsage and hooks.updateContextUsage then hooks.updateContextUsage(preparedUsage) end
    end,
    onChunk = function(chunk)
      if settled or not isCurrentRequest() or modelRequest.cancelled then return end
      _M.setLoadingStatus(S.ai_generating)
      fullResponse = fullResponse .. chunk
      streamState.text = fullResponse
      publishStream()
    end,
    -- 自动重试前清空已流出的内容，避免失败段落重复拼接
    onRetry = function()
      if settled or not isCurrentRequest() or modelRequest.cancelled then return end
      if fullResponse ~= "" then interruptedText = fullResponse end
      fullResponse = ""
      streamState.text = ""
      _M.setLoadingStatus(S.ai_retrying)
      publishStream()
    end,
    onToolCalls = function(toolCalls, text, reasoningContent, responseOutput, responseOrigin, advertisedTools)
      if modelRequest.cancelled or state.stopRequested or not settle() then return end
      local turnScope = state.scope
      -- 不调用 hideLoading，保持加载状态直到续请求完成
      if text and text ~= "" and text ~= fullResponse then
        fullResponse = text
        streamState.text = text
      end

      -- 保存 assistant 消息（含 tool_calls）
      local assistantMsg = { role = "assistant" }
      if text and text ~= "" then
        assistantMsg.content = text
      end
      if reasoningContent and tostring(reasoningContent) ~= "" then
        assistantMsg.reasoning_content = tostring(reasoningContent)
      end
      if type(responseOutput) == "table" and #responseOutput > 0 and responseOrigin and responseOrigin ~= "" then
        assistantMsg.response_output = responseOutput
        assistantMsg.response_origin = responseOrigin
      end
      assistantMsg.tool_calls = {}
      for _, tc in ipairs(toolCalls) do
        assistantMsg.tool_calls[#assistantMsg.tool_calls + 1] = {
          id = tc.id,
          item_id = tc.item_id,
          type = "function",
          ["function"] = {
            name = tc.name,
            arguments = tc.arguments,
          },
        }
        if tc.legacy_function_call then assistantMsg.legacy_function_call = true end
      end
      local messages = getMessages()
      messages[#messages + 1] = assistantMsg
      clearStream()
      if not publishToolHistory() then
        stopForHistoryError(toolCalls, 1, turnScope)
        return
      end
      if state.stopRequested and isCurrentScope(turnScope) then
        appendStoppedTools(toolCalls, 1)
        markToolsStopped()
        publishToolHistory()
        return
      end

      -- 执行工具调用
      local mcpContext = (context or advertisedTools)
        and { snapshot = context and context.mcpSnapshot, names = advertisedTools or {} }
      executeToolCalls(toolCalls, 1, {}, function(results)
        if not isCurrentRequest() or state.stopRequested then return end
        -- 可选回合上限（ai_max_rounds，默认 0 = 不限制）：仅在工具续环时计数，
        -- 用户新消息即重置；手动“继续”不经过此处，不会被上限卡住
        local maxRounds = AgentChat.getMaxRounds and AgentChat.getMaxRounds() or 0
        state.roundsThisTurn = (state.roundsThisTurn or 0) + 1
        if maxRounds > 0 and state.roundsThisTurn > maxRounds then
          _M.hideLoading()
          local msgs = getMessages()
          msgs[#msgs + 1] = {
            role = "assistant",
            content = S.ai_round_limit:format(maxRounds),
            continuation_state = "round_limit",
          }
          hooks.saveHistory()
          hooks.refreshMessageList()
          state.generation = state.generation + 1
          state.stopRequested = false
          return
        end
        _M.send(true)
      end, generation, mcpContext)
    end,
    onEmptyAfterTools = function()
      if modelRequest.cancelled or not settle() then return end
      -- The tool result is already in history. Do not add a blank assistant
      -- message, otherwise the next continuation may lose the tool context.
      local messages = getMessages()
      local stateMessage = messages[#messages]
      if stateMessage and stateMessage.role == "tool" then
        stateMessage.continuation_state = "empty_after_tools"
      end
      clearStream()
      _M.hideLoading(true)
      if isCurrentRequest() then hooks.refreshMessageList() end
    end,
    onDone = function(text, incomplete, responseOutput, responseOrigin, reasoningContent)
      if modelRequest.cancelled or not settle() then return end
      local assistantMsg = { role = "assistant", content = text }
      if type(responseOutput) == "table" and #responseOutput > 0 and responseOrigin and responseOrigin ~= "" then
        assistantMsg.response_output = responseOutput
        assistantMsg.response_origin = responseOrigin
      end
      if reasoningContent and tostring(reasoningContent) ~= "" then
        assistantMsg.reasoning_content = tostring(reasoningContent)
      end
      if incomplete == true then assistantMsg.continuation_state = "incomplete" end
      local messages = getMessages()
      messages[#messages + 1] = assistantMsg
      clearStream()
      _M.hideLoading(true)
      if isCurrentRequest() then hooks.refreshMessageList() end
    end,
    onError = function(err, metadata)
      if modelRequest.cancelled then return end
      -- 用户主动停止：保留已生成部分，不显示错误
      if tostring(err) == "cancelled" then
        if saveStoppedStream() then _M.hideLoading() end
        return
      end
      if not settle() then return end
      local code = type(metadata) == "table" and metadata.code or nil
      local failedUsed = preparedUsage and preparedUsage.used
      if code == "context_overflow" and request and not request.rebuilt then
        request.rebuilt = true
        clearStream()
        _M.setLoadingStatus(S.ai_context_retrying)
        local smaller = {}
        for key, value in pairs(context) do smaller[key] = value end
        smaller.overflow, smaller.overflowUsed = true, failedUsed
        prepareContext(request.history, smaller, false, function(messages, _, candidate, errorCode)
          if errorCode or type(messages) ~= "table" or #messages == 0 then
            saveRequestError(requestMessage, err, nil, code, failedUsed)
            return
          end
          if not acceptCheckpoint(request, candidate) then
            saveRequestError(requestMessage, contextError("context_changed"), nil, "context_changed")
            return
          end
          _M.sendRaw(messages, isContinue, request)
        end, true)
        return
      end
      if code == "context_changed" then err = contextError(code) end
      saveRequestError(requestMessage, err, not request and apiMessages or nil, code or "request_failed",
        code == "context_overflow" and failedUsed or nil)
    end,
  }
  local launched, handle = pcall(AgentChat.sendStream, apiMessages, callbacks)
  if not launched then callbacks.onError(S.ai_context_preparation_failed)
  else attachModelHandle(modelRequest, handle) end
end

function _M.send(isContinue, userMsg)
  captureScope()
  -- 与旧 sendMessage/继续按钮的显式清位一致：上一回合的停止标记不能拦截新请求
  state.stopRequested = false
  if not isContinue then state.roundsThisTurn = 0 end
  _M.showLoading()
  -- 摘要请求本身也是一次模型调用，先保活再压缩，避免息屏时被 Doze 挂起
  keepAliveAcquire()
  local captured, request = pcall(captureContext, userMsg, true)
  if not captured then
    saveRequestError(latestUser(getMessages()), contextError("prepare_failed"), nil, "prepare_failed")
    return
  end
  prepareContext(request.history, request.options, false, function(apiMessages, _, candidate, errorCode)
    if errorCode or type(apiMessages) ~= "table" or #apiMessages == 0 then
      saveRequestError(request.user, contextError(errorCode), nil, errorCode or "prepare_failed")
      return
    end
    if not acceptCheckpoint(request, candidate) then
      saveRequestError(request.user, contextError("context_changed"), nil, "context_changed")
      return
    end
    _M.sendRaw(apiMessages, isContinue, request)
  end, true)
end

function _M.compress(onDone)
  if state.loading then return false end
  if _M.hasPendingFileResult() then print(S.ai_file_result_pending); return false end
  _M.bumpGeneration()
  captureScope()
  state.stopRequested = false
  _M.showLoading()
  keepAliveAcquire()
  local captured, request = pcall(captureContext, nil, false)
  if not captured then
    _M.hideLoading()
    print(contextError("prepare_failed"))
    return false
  end
  prepareContext(request.history, request.options, true, function(_, compressed, candidate, errorCode)
    if errorCode then
      _M.hideLoading()
      print(contextError(errorCode))
    elseif not compressed or not candidate then
      _M.hideLoading()
      print(S.ai_compress_unavailable)
    elseif not persistCheckpoint(request, candidate) then
      _M.hideLoading()
      print(S.ai_checkpoint_save_failed)
    else
      _M.hideLoading()
      print(S.ai_compress_done:format(candidate.through))
      if onDone then pcall(onDone) end
    end
  end)
  return true
end

function _M.retry(payload)
  if state.loading then return false end
  _M.bumpGeneration()
  state.roundsThisTurn = 0
  if type(payload) == "table" and #payload > 0 then _M.sendRaw(payload, false)
  else _M.send(false) end
  return true
end

function _M.compressAndRetry(payload)
  if state.loading then return false end
  if _M.hasPendingFileResult() then print(S.ai_file_result_pending); return false end
  _M.bumpGeneration()
  captureScope()
  state.stopRequested = false
  state.roundsThisTurn = 0
  _M.showLoading()
  keepAliveAcquire()
  local captured, request = pcall(captureContext, nil, true, payload)
  if not captured then
    _M.hideLoading()
    print(contextError("prepare_failed"))
    return false
  end
  request.rebuilt = true
  local previous = retryInfoFor(request.user)
  request.options.manualRetry = {
    used = previous and previous.payload == payload and previous.used or nil,
    transient = request.transient,
  }
  prepareContext(request.history, request.options, true, function(apiMessages, compressed, candidate, errorCode)
    if errorCode or not compressed or (not request.transient and not candidate)
        or type(apiMessages) ~= "table" or #apiMessages == 0 then
      _M.hideLoading()
      print(errorCode and contextError(errorCode) or S.ai_compress_unavailable)
      return -- Leave the error card and its retry payload intact.
    end
    if not acceptCheckpoint(request, candidate) then
      _M.hideLoading()
      print(contextError("context_changed"))
      return
    end
    _M.sendRaw(apiMessages, false, request)
  end, true)
  return true
end

-- ─── 配置 ──
-- 消息、用量和撤销栈直接来自 SessionState。保存、刷新和确认仍由界面注入。

function _M.configure(options)
  hooks = Contracts.callbacks("AgentTurn", options, {
    "saveHistory", "refreshMessageList", "isToolError", "showToolConfirm",
  }, {
    "showViews", "hideViews", "setLoadingStatusView", "isPanelVisible",
    "scrollDown", "updateContextUsage", "cancelToolConfirm",
    "toolDisplayName", "reportUsage", "onTurnSettled",
    "setConversationRunning", "onRequestError", "onStreamChanged",
  })
end

return _M
