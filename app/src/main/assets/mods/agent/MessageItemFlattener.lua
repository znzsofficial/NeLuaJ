--- 视觉卡片流展平器：将 Session.messages() 转换为 RecyclerView 的数据源卡片列表。
--- 严密继承 ChatUI.lua 原有的工具回填算法，为每个卡片分配唯一的 stableId，供 DiffUtil 精准比对。
local _M = {}

local S = res.string

function _M.latestUserIndex(messages)
  for i = #messages, 1, -1 do
    if messages[i].role == "user" and not messages[i].compressed_summary then return i end
  end
end

function _M.regeneratableIndex(messages)
  local user = _M.latestUserIndex(messages)
  if not user or messages[user].request_error then return nil end
  local reply = messages[#messages]
  if reply.role == "assistant" and not reply.tool_calls and not reply.continuation_state
      and not reply.local_notice and tostring(reply.content or "") ~= "" then return #messages, user end
end

function _M.toolOutcome(card, isToolError)
  local file = card.fileResult
  if type(file) == "table" and file.outcome then return file.outcome end
  local message = card.message
  if message and message.tool_state then return message.tool_state end
  local result = card.result
  if result == nil then return "pending" end
  local info = message and message.task_info
  if (info and (info.waitState == "timed_out" or info.executionState == "unknown" or info.resultUnconfirmed))
      or result == S.ai_tool_result_unconfirmed
      or tostring(result):find("执行结果未确认", 1, true)
      or tostring(result):find("文件事务结果待确认", 1, true) then return "unconfirmed" end
  if result == S.ai_stopped or result == S.ai_tool_skipped_confirmation or result == S.ai_tool_skipped_history
      or result == S.ai_tool_skipped_repeated_failure then return "not_run" end
  if result == S.ai_user_denied or tostring(result):find("用户拒绝", 1, true)
      or tostring(result):lower():find("user declined", 1, true) then return "denied" end
  if card.toolOk == false or (card.toolOk == nil and isToolError and isToolError(card.toolName, result)) then
    return "failed"
  end
  return "success"
end

local function groupToolCards(cards, expanded)
  local rows, groups, group = {}, {}, nil
  for _, card in ipairs(cards) do
    if card.viewType == 0 and not card.message.compressed_summary then group = nil end
    if card.viewType ~= 2 then
      rows[#rows + 1] = card
    else
      if not group then
        local id = "tool_group_" .. card.stableId
        group = { viewType = 8, stableId = id, expanded = expanded[id] == true, toolMessages = {},
          total = 0, failed = 0, unconfirmed = 0, pending = 0 }
        rows[#rows + 1] = group
        groups[#groups + 1] = group
      end
      group.total = group.total + 1
      if card.message then group.toolMessages[card.message] = true end
      local outcome = card.text
      if outcome == "failed" or outcome == "rejected" or outcome == "rolled_back" then
        group.failed = group.failed + 1
      elseif outcome == "unconfirmed" or outcome == "partial" then
        group.unconfirmed = group.unconfirmed + 1
      elseif outcome == "pending" then
        group.pending = group.pending + 1
      end
      if group.expanded then rows[#rows + 1] = card end
    end
  end
  for _, summary in ipairs(groups) do
    -- title and text are part of the adapter's immutable comparison snapshot.
    local labels = { S.ai_tool_group_count:format(summary.total) }
    if summary.failed > 0 then labels[#labels + 1] = S.ai_tool_group_failed:format(summary.failed) end
    if summary.unconfirmed > 0 then labels[#labels + 1] = S.ai_tool_group_unconfirmed:format(summary.unconfirmed) end
    if summary.pending > 0 then labels[#labels + 1] = S.ai_tool_group_pending:format(summary.pending) end
    summary.title = table.concat(labels, " · ")
    summary.text = summary.expanded and S.ai_tool_tap_collapse or S.ai_tool_tap_expand
  end
  return rows
end

function _M.flatten(messages, opts)
  opts = opts or {}
  local cards = {}

  -- 1. 空会话欢迎卡片展平
  if (not messages or #messages == 0) and opts.welcome then
    cards[1] = {
      viewType = 6, -- TYPE_WELCOME
      stableId = "welcome_card",
      title = opts.welcome.title,
      body = opts.welcome.body,
    }
    return cards
  end

  if not messages or #messages == 0 then
    return cards
  end

  local lastUserIndex = _M.latestUserIndex(messages)
  local lastAssistantIndex = _M.regeneratableIndex(messages)
  local actionsEnabled = opts.actionsEnabled ~= false
  local requestError

  local consumedTools = {}
  local function appendTool(card)
    card.text = _M.toolOutcome(card, opts.isToolError)
    cards[#cards + 1] = card
  end

  local function appendRequestError()
    if requestError then cards[#cards + 1] = requestError end
    requestError = nil
  end

  for messageIndex, msg in ipairs(messages) do
    if msg.role == "user" then
      if not msg.compressed_summary then
        appendRequestError()
        if msg.request_error then
          requestError = {
            viewType = 5, stableId = "error_" .. tostring(messageIndex), error = tostring(msg.request_error),
            text = msg.request_error_kind, errorKind = msg.request_error_kind, message = msg, messageIndex = messageIndex,
            isLastUser = actionsEnabled and messageIndex == lastUserIndex,
          }
        end
      end
      cards[#cards + 1] = {
        viewType = 0, -- TYPE_USER
        stableId = "user_" .. (msg.id or tostring(messageIndex)),
        role = "user",
        content = tostring(msg.content or ""),
        message = msg,
        messageIndex = messageIndex,
        isLastUser = actionsEnabled and messageIndex == lastUserIndex,
      }
    elseif msg.role == "assistant" then
      local content = msg.content or ""
      -- 仅当助手消息有正文或存在 continuation_state（如中断续写）时才展示气泡
      if content ~= "" or msg.continuation_state then
        cards[#cards + 1] = {
          viewType = 1, -- TYPE_ASSISTANT
          stableId = "asst_" .. (msg.id or tostring(messageIndex)),
          role = "assistant",
          content = content,
          message = msg,
          messageIndex = messageIndex,
          isLastAssistant = actionsEnabled and messageIndex == lastAssistantIndex,
          isLastUser = actionsEnabled and lastUserIndex ~= nil and messageIndex == #messages,
        }
      end

      -- 严格移植原工具配对算法：扫描后续连续的 tool 消息
      if msg.tool_calls then
        local resultById, resultWithoutId = {}, {}
        local scanIndex = messageIndex + 1
        while scanIndex <= #messages and messages[scanIndex].role == "tool" do
          local candidate = messages[scanIndex]
          if candidate.tool_call_id and candidate.tool_call_id ~= "" then
            resultById[candidate.tool_call_id] = { index = scanIndex, content = candidate.content or "", message = candidate }
          else
            resultWithoutId[#resultWithoutId + 1] = { index = scanIndex, content = candidate.content or "", message = candidate }
          end
          scanIndex = scanIndex + 1
        end

        local missingIndex = 1
        for tcIndex, tc in ipairs(msg.tool_calls) do
          local fn = tc["function"]
          local toolName = fn and fn.name or tc.name or ""
          local args = {}
          pcall(function() args = json.decode(fn and fn.arguments or tc.arguments or "{}") end)
          if type(args) ~= "table" then args = {} end
          local tid = tc.id or ""
          local matched = tid ~= "" and resultById[tid] or nil
          if not matched then
            matched = resultWithoutId[missingIndex]
            if matched then missingIndex = missingIndex + 1 end
          end
          local result = matched and matched.content or nil
          local toolOk, fileResult
          if matched then toolOk, fileResult = matched.message.tool_ok, matched.message.file_result end
          if matched then consumedTools[matched.index] = true end

          appendTool({
            viewType = 2, -- TYPE_TOOL
            stableId = "tool_" .. messageIndex .. "_" .. tcIndex,
            role = "tool",
            toolName = toolName,
            args = args,
            result = result,
            toolOk = toolOk,
            fileResult = fileResult,
            message = matched and matched.message,
            messageIndex = messageIndex,
          })
        end
      end
    elseif msg.role == "tool" then
      -- 孤立工具结果兜底展示（未被任何 assistant 关联的 tool 结果）
      local result = msg.content or ""
      if not consumedTools[messageIndex] and result ~= "" then
        appendTool({
          viewType = 2, -- TYPE_TOOL
          stableId = "tool_orphan_" .. tostring(messageIndex),
          role = "tool",
          toolName = "tool_result",
          args = {},
          result = result,
          toolOk = msg.tool_ok,
          fileResult = msg.file_result,
          message = msg,
          messageIndex = messageIndex,
        })
      end
      if msg.continuation_state then
        cards[#cards + 1] = {
          viewType = 1, -- TYPE_ASSISTANT
          stableId = "asst_cont_" .. tostring(messageIndex),
          role = "assistant",
          content = "",
          message = msg,
          messageIndex = messageIndex,
          isLastUser = actionsEnabled and lastUserIndex ~= nil and messageIndex == #messages,
        }
      end
    end
  end

  appendRequestError()

  -- 4. 子代理实时任务进度卡片
  if opts.subtask and not opts.subtask.done then
    cards[#cards + 1] = {
      viewType = 7, -- TYPE_SUBTASK
      stableId = "subtask_active",
      subtask = opts.subtask,
    }
  end

  -- 5. 若有活动中的流式生成任务，压入独立的流式卡片
  if opts.activeStream and opts.activeStream.text then
    cards[#cards + 1] = {
      viewType = 4, -- TYPE_STREAMING
      stableId = "stream_active",
      text = opts.activeStream.text,
      streamId = opts.activeStream.id,
    }
  end

  return opts.expandedTools and groupToolCards(cards, opts.expandedTools) or cards
end

return _M
