--- 当前会话的工作集：消息、用量、身份和回合撤销。
--- 不持有视图；原文持久化仍由 ChatUI 调用 AgentChat。
local _M = {}
local Checkpoint = require("mods.agent.CompactionCheckpoint")

local state = {
  messages = {},
  undo = {},
  redo = {},
  id = nil,
  projectPath = nil,
  loaded = false,
  hadMessages = false,
  usage = { requests = 0, tokens = 0, reportedRequests = 0, reportedInputTokens = 0 },
}

local function freshUsage(saved)
  return {
    requests = tonumber(saved and saved.requests) or 0,
    tokens = tonumber(saved and saved.tokens) or 0,
    reportedRequests = tonumber(saved and saved.reportedRequests) or 0,
    reportedInputTokens = tonumber(saved and saved.reportedInputTokens) or 0,
  }
end

function _M.messages() return state.messages end

local function checkLocalCheckpoint()
  local checkpoint = state.checkpoint
  if checkpoint and not Checkpoint.matchesPrefix(checkpoint, state.id, state.projectPath, state.messages) then
    state.checkpoint = nil
  end
  return state.checkpoint
end

function _M.checkpoint()
  local checkpoint = state.checkpoint
  if not checkpoint then return nil end
  -- A second Lua VM may have edited, removed, or reassociated this session.
  -- The current workset and the authoritative record must both still agree.
  local store = require("mods.agent.ConversationStore")
  local current = store.getCheckpoint(state.id, state.projectPath, state.messages)
  if not current then checkLocalCheckpoint()
  elseif current.revision ~= checkpoint.revision then _M.setCheckpoint(current) end
  return current
end

function _M.setCheckpoint(checkpoint)
  if checkpoint == nil then
    state.checkpoint = nil
    return true
  end
  if not state.loaded or not state.id or not state.projectPath
      or not Checkpoint.matchesPrefix(checkpoint, state.id, state.projectPath, state.messages) then return false end
  -- Keep only the local evidence fields; the caller cannot mutate the retained checkpoint.
  state.checkpoint = {
    id = checkpoint.id, projectPath = checkpoint.projectPath, through = checkpoint.through,
    version = checkpoint.version, fingerprint = checkpoint.fingerprint, revision = checkpoint.revision,
    summary = checkpoint.summary,
  }
  return true
end

function _M.setMessages(list)
  state.messages = type(list) == "table" and list or {}
  checkLocalCheckpoint()
  return state.messages
end

function _M.usage() return state.usage end

function _M.usageRecord()
  return freshUsage(state.usage)
end

function _M.addUsage(tokens)
  state.usage.requests = state.usage.requests + 1
  state.usage.tokens = state.usage.tokens + math.max(0, tonumber(tokens) or 0)
end

function _M.addReportedUsage(usage)
  if type(usage) ~= "table" or type(usage.input_tokens) ~= "number" then return end
  local input = usage.input_tokens
  if usage.protocol == "anthropic" then
    input = input + (usage.cache_read_input_tokens or 0) + (usage.cache_creation_input_tokens or 0)
  end
  state.usage.reportedInputTokens = state.usage.reportedInputTokens + input
  state.usage.reportedRequests = state.usage.reportedRequests + 1
end

function _M.id() return state.id end
function _M.projectPath() return state.projectPath end
function _M.loaded() return state.loaded end
function _M.hadMessages() return state.hadMessages end

function _M.syncHadMessages()
  state.hadMessages = #state.messages > 0
end

function _M.canPersist(projectPath, updates)
  if not state.loaded or not state.id or state.id == "" then return false end
  if state.projectPath ~= projectPath then return false end
  local allowEmpty = type(updates) == "table" and updates.__allow_empty == true
  if #state.messages == 0 and state.hadMessages and not allowEmpty then return false end
  return true
end

--- 用存储记录替换工作集。调用方仍可随后原地追加消息。
function _M.activate(conv, projectPath)
  state.id = conv and conv.id or nil
  state.projectPath = conv and projectPath or nil
  state.loaded = conv ~= nil
  state.messages = conv and type(conv.messages) == "table" and conv.messages or {}
  local saved = type(conv and conv.usage) == "table" and conv.usage or nil
  state.usage = freshUsage(saved)
  state.hadMessages = #state.messages > 0
  state.checkpoint = nil
  _M.setCheckpoint(conv and conv.checkpoint)
  return state.messages
end

--- 历史记录里的工具可能在回合中断前已派发；没有结果时保留这一不确定性。
function _M.closeInterruptedTools(content)
  local messages, repaired = state.messages, {}
  local index = 1
  while index <= #messages do
    local message = messages[index]
    repaired[#repaired + 1] = message
    index = index + 1
    local calls = message.role == "assistant" and message.tool_calls
    if type(calls) == "table" and #calls > 0 then
      local paired, anonymous = {}, 0
      while messages[index] and messages[index].role == "tool" do
        local result = messages[index]
        local id = result.tool_call_id
        if id and id ~= "" then paired[id] = true else anonymous = anonymous + 1 end
        repaired[#repaired + 1] = result
        index = index + 1
      end
      for _, call in ipairs(calls) do
        if type(call) == "table" and not paired[call.id] then
          if anonymous > 0 then
            anonymous = anonymous - 1
          else
            repaired[#repaired + 1] = { role = "tool", tool_call_id = call.id, content = content,
              tool_ok = false, tool_state = "unconfirmed" }
          end
        end
      end
    end
  end
  if #repaired == #messages then return false end
  _M.setMessages(repaired)
  return true
end

function _M.resetTurns()
  state.undo = {}
  state.redo = {}
end

function _M.clearRedo()
  state.redo = {}
end

function _M.canRedo()
  return #state.redo > 0
end

function _M.undoTurn()
  local messages = state.messages
  local start
  for index = #messages, 1, -1 do
    if messages[index].role == "user" and not messages[index].compressed_summary then start = index break end
  end
  if not start then return nil end
  local removed = {}
  for index = start, #messages do removed[#removed + 1] = messages[index] end
  for index = #messages, start, -1 do table.remove(messages, index) end
  if state.checkpoint and start <= state.checkpoint.through then state.checkpoint = nil end
  state.undo[#state.undo + 1] = removed
  table.insert(state.redo, 1, removed)
  return removed
end

function _M.redoTurn()
  if #state.redo == 0 then return nil end
  local restored = table.remove(state.redo, 1)
  for _, message in ipairs(restored) do state.messages[#state.messages + 1] = message end
  state.undo[#state.undo + 1] = restored
  return restored
end

--- 切换前先清空工作消息，避免旧列表在 loadHistory 前被保存。
function _M.beginSwitch(id, projectPath)
  _M.resetTurns()
  state.id = id
  state.projectPath = projectPath
  state.loaded = false
  state.hadMessages = false
  state.messages = {}
  state.usage = freshUsage(nil)
  state.checkpoint = nil
  return state.messages
end

function _M.beginCreated(conv, projectPath)
  state.id = conv and conv.id or nil
  state.projectPath = conv and projectPath or nil
  state.loaded = conv ~= nil
  state.hadMessages = false
  state.messages = conv and type(conv.messages) == "table" and conv.messages or {}
  state.usage = freshUsage(nil)
  state.checkpoint = nil
  return state.messages
end

function _M.select(id, projectPath)
  state.id = id
  state.projectPath = projectPath
  state.loaded = true
  state.hadMessages = false
  state.checkpoint = nil
end

function _M.clearMessages()
  state.messages = {}
  state.hadMessages = false
  state.checkpoint = nil
  return state.messages
end

--- 未保存的新会话。loaded 为 false，因此关闭面板或切换工程都不会落盘。
function _M.beginDraft(projectPath)
  state.messages = {}
  state.undo = {}
  state.redo = {}
  state.id = nil
  state.projectPath = projectPath
  state.loaded = false
  state.hadMessages = false
  state.usage = freshUsage(nil)
  state.checkpoint = nil
  return state.messages
end

--- 工程切换前只解除身份，消息表留到下一次 activate 替换。
function _M.suspend()
  state.loaded = false
  state.id = nil
  state.projectPath = nil
  state.hadMessages = false
  state.checkpoint = nil
end

function _M.reset()
  state.messages = {}
  state.undo = {}
  state.redo = {}
  state.id = nil
  state.projectPath = nil
  state.loaded = false
  state.hadMessages = false
  state.usage = freshUsage(nil)
  state.checkpoint = nil
  return state.messages
end

return _M
