--- 聊天视图、会话工作集装配和确认对话框。
local _M = {}

local BottomSheetDialog = luajava.bindClass("com.google.android.material.bottomsheet.BottomSheetDialog")
local BottomSheetBehavior = luajava.bindClass("com.google.android.material.bottomsheet.BottomSheetBehavior")
local MaterialAlertDialogBuilder = luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")
local ColorStateList = luajava.bindClass("android.content.res.ColorStateList")
local MaterialTextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local MaterialButton = luajava.bindClass("com.google.android.material.button.MaterialButton")
local MaterialCardView = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local EditText = luajava.bindClass("android.widget.EditText")
local ScrollView = luajava.bindClass("android.widget.ScrollView")
local Typeface = luajava.bindClass("android.graphics.Typeface")
local WindowManager = luajava.bindClass("android.view.WindowManager")

local AgentChat = require("mods.agent.AgentChat")
local ToolRegistry = require("mods.agent.ToolRegistry")
local ProjectContext = require("mods.project.ProjectContext")
local Session = require("mods.agent.SessionState")
local AgentTurn = require("mods.agent.AgentTurn")
local MCPClient = require("mods.agent.MCPClient")
local TodoManager = require("mods.agent.TodoManager")
local SubagentRunner = require("mods.agent.SubagentRunner")
local TextUtil = require("mods.utils.TextUtil")
-- 延迟或按需加载，避免在主界面启动加载 Actions 时提前触发非必要的深度依赖
local ActivityUtil = nil
local function getActivityUtil()
  if not ActivityUtil then ActivityUtil = require("mods.utils.ActivityUtil") end
  return ActivityUtil
end
import "mods.utils.EditorUtil"
local ColorUtil = this.themeUtil
local ColorPrimary = ColorUtil.primary.main
local ColorSurfaceContainerLow = ColorUtil.surface.containerLow
local ColorSurfaceContainerHigh = ColorUtil.surface.containerHigh
local ColorOnSurface = ColorUtil.surface.on
local ColorText = ColorUtil.surface.onVariant
local ColorError = ColorUtil.error.main
local ColorOnError = ColorUtil.error.on
local ColorErrorContainer = ColorUtil.error.container
local ColorOnErrorContainer = ColorUtil.error.onContainer
local S = res.string
local function dp(n) return this.dpToPx(n) end

local VISIBLE = 0
local GONE = 8

-- 消息数组只存在于 Session。每次读取都取当前表，避免替换后还拿着旧别名。
local function messages()
  return Session.messages()
end
local dialog, releasePanel
local views = {}
-- View ownership stays here; AgentTurn only publishes plain stream snapshots.
local streamView = {}
local activeToolConfirm = nil
local editingMessage
local titleInFlight = false
local activeFileAction, composerNotice, contextUsage
local followLatest, scrollQueued, alignTail = true, false, false
local expandedTools = {}
-- 回合状态（loading/generation/stopRequested/activeStream/failedToolCalls/
-- retryPayloads/activeToolStop）已迁至 AgentTurn；此处仅保留会话与视图状态。

-- 前向声明
local MessageItemFlattener = require("mods.agent.MessageItemFlattener")
local chatAdapter = nil
local currentVisualCards = {}

local saveHistory, loadHistory, renderCards, showModelManager, showModelPicker, showConvList, showSettings, updateProjectLabel, sendMessage, newConversation
local unsavedHistory
local regenerateLastTurn, editUserMessage
local refreshMessageList, updatePlanStrip

-- 任务计划随会话记录的 todos 字段持久化：saveHistory 每次落盘都镜像
-- TodoManager 的当前状态，因此工具更新只需在主线程 commit 状态即可。
-- 状态注入与重置分别由 loadHistory / 各会话切换路径负责。

local function convName(conv)
  local n = conv and conv.name or ""
  if n == "" then return S.ai_unnamed_conv end
  return n
end

-- ─── UI 辅助 ──

local function isPanelVisible()
  return dialog and dialog.isShowing()
end

local function previewText(value, maxBytes)
  local text = tostring(value or "")
  if #text <= maxBytes then return text end
  return TextUtil.utf8Cap(text, maxBytes) .. "\n…"
end

local function displayField(value)
  return tostring(value or "?"):gsub("%c", function(char) return ("\\x%02X"):format(char:byte()) end)
end

local function updateModelLabel()
  if not views.modelChip then return end
  local name = AgentChat.getCurrentModelName()
  local description = name ~= "" and (S.ai_cd_switch_model .. ": " .. name) or S.ai_add_model
  views.modelChip.setText(name ~= "" and name or S.ai_add_model)
  views.modelChip.setContentDescription(description)
  views.modelChip.setTooltipText(description)
end

local function currentProjectName()
  if AgentChat.currentProjectName then return AgentChat.currentProjectName() end
  return ""
end

updateProjectLabel = function()
  if not views.aiProject then return end
  local name = currentProjectName()
  if name == "" then
    views.aiProject.setText(S.ai_project_unknown)
  else
    views.aiProject.setText(S.ai_project:format(name))
  end
  views.sessionHeader.setContentDescription(tostring(views.aiTitle.text) .. ", "
    .. tostring(views.aiProject.text) .. ". " .. S.ai_cd_switch_conv)
end

local function isToolError(toolName, result)
  if not result then return false end
  local r = tostring(result):lower()
  if toolName == "read_file" or toolName == "read_files"
      or toolName == "list_dir" or toolName == "search_in_files" then
    return result:find("读取文件失败", 1, true)
      or result:find("读取目录失败", 1, true)
      or result:find("搜索失败", 1, true)
      or result:find("文件不存在", 1, true)
      or result:find("目录不存在", 1, true)
      or result:find("offset 超出", 1, true)
      or result:find("工具参数 JSON 无效", 1, true)
      or r:match("^error[:：]") ~= nil
      or r:match("^exception[:：]") ~= nil
  end
  return result:find("读取文件失败", 1, true)
    or result:find("读取目录失败", 1, true)
    or result:find("搜索失败", 1, true)
    or result:find("失败", 1, true)
    or result:find("异常", 1, true)
    or result:find("语法错误", 1, true)
    or result:find("找不到", 1, true)
    or result:find("未找到", 1, true)
    or result:find("无法识别", 1, true)
    or result:find("offset 超出", 1, true)
    or r:find("error", 1, true)
    or r:find("exception", 1, true)
    or r:find("not found", 1, true)
end

local function toolDisplayName(name)
  return ToolRegistry.displayName(name, S)
end

local function scrollDown(force)
  local recycler, adapter = views.msgRecycler, chatAdapter
  if force then followLatest = true end
  if not recycler or not adapter or not followLatest or scrollQueued then return end
  scrollQueued = true
  recycler.post(function()
    if views.msgRecycler ~= recycler then return end
    scrollQueued = false
    if not followLatest then return end
    local tail = adapter.getItemCount() - 1
    if tail >= 0 then
      alignTail = true
      recycler.scrollToPosition(tail)
      recycler.invalidate()
    end
  end)
end

local function bindMessageScroll(recycler, layoutManager)
  local adjusting = false
  local function updateJump()
    if views.msgRecycler ~= recycler then return end
    local canScroll = recycler.canScrollVertically(1)
    views.btnJumpLatest.setVisibility(not followLatest and canScroll and VISIBLE or GONE)
  end
  local ScrollListener = luajava.bindClass("androidx.recyclerview.widget.RecyclerView$OnScrollListener")
  local listener = ScrollListener.override({
    onScrolled = function(_, _, _, dy)
      if views.msgRecycler ~= recycler then return end
      if not adjusting and dy ~= 0 then followLatest = not recycler.canScrollVertically(1) end
      updateJump()
    end,
  })()
  recycler.addOnScrollListener(listener)
  local draw = luajava.createProxy("android.view.ViewTreeObserver$OnPreDrawListener", {
    onPreDraw = function()
      if views.msgRecycler == recycler and alignTail then
        alignTail = false
        if followLatest then
          -- A single streamed reply can be taller than the viewport. Position
          -- the end of that row, not just its adapter index.
          local tail = layoutManager.findViewByPosition(chatAdapter.getItemCount() - 1)
          local bottom = tail and (layoutManager.getDecoratedBottom(tail) - recycler.getHeight() + recycler.getPaddingBottom())
          if bottom and bottom > 0 then
            adjusting = true
            recycler.scrollBy(0, bottom)
            adjusting = false
          end
        end
        updateJump()
      end
      return true
    end,
  })
  recycler.getViewTreeObserver().addOnPreDrawListener(draw)
  return function()
    recycler.removeOnScrollListener(listener)
    local observer = recycler.getViewTreeObserver()
    if observer.isAlive() then observer.removeOnPreDrawListener(draw) end
  end
end

local function showAgentHelp()
  getActivityUtil().open("help", "agent")
end

-- ─── Markdown 渲染辅助（已抽到 mods/agent/Markdown）──
-- 气泡正文渲染在 BubbleRenderer 内直接 require Markdown；ChatUI 自身仅
-- 欢迎卡等纯文本展示，不再持有渲染别名。
--- 复制文本到剪贴板
-- ─── 气泡渲染层（已抽到 mods/agent/BubbleRenderer）──
-- 容器/消息表/回调节点经 configure 注入；渲染入口保持原局部名转发，
-- loadHistory / AgentTurn 钩子 / SubagentRunner 进度等调用点零改动。
local BubbleRenderer = require("mods.agent.BubbleRenderer")

--- 任务计划置顶条：显示当前计划的完成进度，点击弹出完整清单。
--- 数据源就是 TodoManager 的实时状态（系统提示注入的同一份）。
updatePlanStrip = function()
  if not views.planStrip then return end
  local todos = TodoManager.get()
  if not todos or #todos == 0 then
    views.planStrip.setVisibility(GONE)
    return
  end
  local done = 0
  for _, item in ipairs(todos) do
    if item.status == "completed" then done = done + 1 end
  end
  local todoTitle = S.ai_todo or S.ai_tool_todo or "任务计划"
  views.planLabel.setText(tostring(todoTitle))
  local progressPattern = S.ai_plan_progress or "%d/%d 已完成"
  views.planProgress.setText(string.format(progressPattern, done, #todos))
  views.planStrip.setVisibility(VISIBLE)
end

--- Show what the next turn will attach and let the user preview or skip it.
local skipContext = false

local function updateContextAction(context)
  local button = views.contextAction
  if not button then return end
  if (context or AgentChat.buildContext()) == "" then
    skipContext = false
    button.setVisibility(GONE)
    return
  end
  local path = tostring(Bean and Bean.Path and Bean.Path.this_file or "")
  local name = path ~= "" and displayField(path:match("[^/]+$") or path) or S.ai_ctx_env
  local label = skipContext and S.ai_ctx_skipped or S.ai_ctx_chip:format(name)
  local description = skipContext and (label .. " · " .. name) or label
  button.setText(label)
  button.setTooltipText(description)
  button.setContentDescription(description .. ". " .. S.ai_preview)
  button.setVisibility(VISIBLE)
end


-- ─── 加载状态 ──
-- 状态归 AgentTurn 所有；这里只负责控件更新（经钩子回调）。

local function waitingForFile()
  return activeFileAction ~= nil or AgentTurn.hasPendingFileResult()
end

local function updateComposer()
  if not views.loadingBar then return end
  local active = AgentTurn.isActive()
  local waiting = not active and waitingForFile()
  local status = active and AgentTurn.loadingStatus() or (activeFileAction and activeFileAction.label)
    or (waiting and S.ai_file_result_pending) or composerNotice
    or (unsavedHistory and unsavedHistory.messages == messages() and S.ai_chat_history_save_failed)
    or (editingMessage and S.ai_edit_request)
  views.loadingBar.setVisibility(status and VISIBLE or GONE)
  views.statusProgress.setVisibility((active or waiting) and VISIBLE or GONE)
  if tostring(views.loadingText.text) ~= (status or "") then views.loadingText.setText(status or "") end
  views.btnSend.setVisibility(active and GONE or VISIBLE)
  views.btnSend.setEnabled(not active and not waiting and tostring(views.msgInput.text):find("%S") ~= nil)
  views.btnStop.setVisibility(active and VISIBLE or GONE)
  views.btnStop.setEnabled(active)
  local canAdjust = not active and not waiting
  views.modelChip.setEnabled(canAdjust)
  views.contextAction.setEnabled(canAdjust)
  views.contextAction.setAlpha(canAdjust and 1 or 0.38)
end

local fmtTokens = TextUtil.fmtTokens

local function updateContextUsage(usage)
  if type(usage) ~= "table" then return end
  local used = tonumber(usage.used) or 0
  local budget = tonumber(usage.budget) or 0
  local ratio = budget > 0 and used / budget or 0
  local label = S.ai_ctx_ok
  if ratio >= 0.95 then
    label = S.ai_ctx_full
  elseif ratio >= 0.8 then
    label = S.ai_ctx_near_limit
  end
  local text = label .. " · " .. used .. "/" .. budget
  local usage = Session.usage()
  if usage.requests > 0 then
    text = text .. " · " .. S.ai_usage_total:format(usage.requests, fmtTokens(usage.tokens))
  end
  if usage.reportedRequests > 0 then
    text = text .. " · " .. S.ai_usage_reported:format(fmtTokens(usage.reportedInputTokens), usage.reportedRequests)
  end
  contextUsage = text
end

--- 首轮问答完成后用辅助模型异步生成简短会话标题（替换“首条消息前 30 字”默认名）。
--- 生成成功后落盘 name 与 titled 标记；失败保持默认名，下个回合结束时重试。
local function maybeGenerateTitle()
  if titleInFlight or AgentTurn.isActive() or not Session.loaded() then return end
  local conv = AgentChat.getCurrentConv()
  if not conv or conv.id ~= Session.id() or conv.titled then return end
  if #AgentChat.loadModels() == 0 then return end
  local convId = Session.id()
  local firstUser, firstAssistant
  for _, msg in ipairs(messages()) do
    if not firstUser and msg.role == "user" and not msg.compressed_summary
        and tostring(msg.content or "") ~= "" then
      firstUser = tostring(msg.content)
    elseif not firstAssistant and msg.role == "assistant"
        and tostring(msg.content or "") ~= "" then
      firstAssistant = tostring(msg.content)
    end
    if firstUser and firstAssistant then break end
  end
  if not firstUser or not firstAssistant then return end

  local function clip(text, limit)
    local capped = TextUtil.utf8Cap(text, limit)
    if #capped < #text then return capped .. "…" end
    return capped
  end
  local function settleTitle(raw)
    raw = tostring(raw or ""):gsub("[\r\n]+", " ")
    -- 去包裹符号与结尾标点：多字节字符逐个精确匹配，避免字节类误伤正文
    for _ = 1, 4 do
      local changed = false
      for _, lead in ipairs({ '"', "'", "“", "「", "『", "《" }) do
        if raw:sub(1, #lead) == lead then
          raw = raw:sub(#lead + 1); changed = true
        end
      end
      for _, tail in ipairs({ '"', "'", "”", "」", "』", "》", "。", ".", "！", "!", "？", "?" }) do
        if raw:sub(-#tail) == tail then
          raw = raw:sub(1, -#tail - 1); changed = true
        end
      end
      if not changed then break end
    end
    raw = raw:match("^%s*(.-)%s*$") or ""
    -- 与会话记录命名长度一致（30 字节），UTF-8 边界安全截断
    raw = TextUtil.utf8Cap(raw, 30)
    return raw
  end

  titleInFlight = true
  AgentChat.sendStream({
    { role = "system", content = "为下面的对话生成一个简短标题。要求：不超过 16 个字；概括用户的核心诉求；只输出标题文本本身，不要引号、解释或结尾标点；使用与对话相同的语言。" },
    { role = "user", content = "用户: " .. clip(firstUser, 400) .. "\n\n助手: " .. clip(firstAssistant, 400) },
  }, {
    disableTools = true,
    maxTokens = 60,
    modelOverride = AgentChat.getAuxModelConfig and AgentChat.getAuxModelConfig() or nil,
    onDone = function(title, incomplete)
      titleInFlight = false
      -- 会话已切换时不落盘，避免写错对象
      if incomplete or not Session.loaded() or Session.id() ~= convId then return end
      title = settleTitle(title)
      if title == "" then return end
      if saveHistory({ name = title, titled = true }) and views.aiTitle then
        views.aiTitle.setText(title)
        updateProjectLabel()
      end
      -- 静默更新标题栏即可，无需弹出全局 Toast 打断用户当前正在做的事情
    end,
    onError = function()
      titleInFlight = false
    end,
  })
end

local isRefreshing = false
local pendingRefresh = false

refreshMessageList = function()
  if not isPanelVisible() then return end
  if isRefreshing then
    pendingRefresh = true
    return
  end
  isRefreshing = true
  local rendered = true
  repeat
    pendingRefresh = false
    rendered = pcall(function()
      updatePlanStrip()
      if renderCards then
        renderCards()
      else
        loadHistory(false)
      end
    end)
  until not rendered or not pendingRefresh
  isRefreshing = false
  return rendered
end

local function undoLastTurn()
  if AgentTurn.isActive() or waitingForFile() then return false end
  if not Session.undoTurn() then return false end
  editingMessage = nil
  saveHistory(#Session.messages() == 0 and { __allow_empty = true } or nil)
  refreshMessageList()
  return true
end

local function redoLastTurn()
  if AgentTurn.isActive() or waitingForFile() or not Session.canRedo() then return false end
  if not Session.redoTurn() then return false end
  editingMessage = nil
  saveHistory()
  refreshMessageList()
  return true
end

local function applyFileChange(action, label)
  if AgentTurn.isActive() or waitingForFile() then return false end
  local scope = ProjectContext.snapshot()
  local pending = { label = S.ai_finishing_file_action:format(label) }
  activeFileAction, composerNotice = pending, nil
  updateComposer()
  local function finished(text, ok, result)
    if activeFileAction ~= pending then return end
    activeFileAction = nil
    if ProjectContext.isCurrent(scope) then
      local outcome = result and result.outcome
      if outcome == "partial" then composerNotice = S.ai_file_recovery_required
      elseif outcome == "rolled_back" then composerNotice = S.ai_file_rolled_back
      elseif outcome == "unchanged" then composerNotice = S.ai_file_unchanged
      elseif ok then composerNotice = S.ai_file_history_committed:format(label)
      else composerNotice = S.ai_file_history_failed:format(label, previewText(text, 240)) end
      if MainActivity and MainActivity.RecyclerView then MainActivity.RecyclerView.update() end
      refreshMessageList()
    end
    updateComposer()
  end
  local called, err = pcall(action, finished)
  if not called then finished(err, false) end
  return called
end

local function undoFileChange()
  if not AgentChat.hasFileUndo() then return false end
  return applyFileChange(AgentChat.undoFileChange, S.ai_undo_file)
end

local function redoFileChange()
  if not AgentChat.hasFileRedo() then return false end
  return applyFileChange(AgentChat.redoFileChange, S.ai_redo_file)
end

local function compressCurrentContext(onDone)
  return AgentTurn.compress(onDone)
end

--- 导出当前会话为 Markdown：写成真实本地文件并以文件流分享，零字符截断、无大小限制
local function exportConversation()
  local conv = AgentChat.getCurrentConv()
  if not conv or #messages() == 0 then return end
  local out = { "# " .. convName(conv), "" }
  for _, msg in ipairs(messages()) do
    if msg.role == "user" then
      out[#out + 1] = "## " .. S.ai_you
      out[#out + 1] = ""
      out[#out + 1] = tostring(msg.content or "")
      out[#out + 1] = ""
    elseif msg.role == "assistant" then
      local reasoning = tostring(msg.reasoning_content or "")
      if reasoning ~= "" then
        out[#out + 1] = "> " .. S.ai_thinking .. ": " .. reasoning:gsub("\n", "\n> ")
        out[#out + 1] = ""
      end
      out[#out + 1] = "## AI"
      out[#out + 1] = ""
      out[#out + 1] = tostring(msg.content or "")
      out[#out + 1] = ""
    elseif msg.role == "tool" then
      local text = tostring(msg.content or "")
      if text ~= "" then
        out[#out + 1] = "```"
        out[#out + 1] = "[tool] " .. text
        out[#out + 1] = "```"
        out[#out + 1] = ""
      end
    end
  end
  local fullMarkdown = table.concat(out, "\n")
  local fileName = (convName(conv):gsub("[^%w%._%-]+", "_")) .. ".md"
  if fileName == ".md" or fileName == "_.md" then fileName = "conversation.md" end

  -- 尝试通过真实文件 + FileProvider 分享（无任何 Binder 内存与字数限制）
  local sharedByFile = false
  pcall(function()
    local File = luajava.bindClass("java.io.File")
    local FileOutputStream = luajava.bindClass("java.io.FileOutputStream")
    local FileProvider = luajava.bindClass("androidx.core.content.FileProvider")
    local Intent = luajava.bindClass("android.content.Intent")

    -- 写入外部缓存目录（受 FileProvider 授权保护，系统完全可读）
    local cacheDir = activity.getExternalCacheDir() or activity.getCacheDir()
    local exportDir = File(cacheDir, "exports")
    if not exportDir.exists() then exportDir.mkdirs() end
    local targetFile = File(exportDir, fileName)

    local fos = FileOutputStream(targetFile)
    local javaBytes = luajava.newInstance("java.lang.String", fullMarkdown).getBytes("UTF-8")
    fos.write(javaBytes)
    fos.flush()
    fos.close()

    local authority = activity.getPackageName() .. ".fileprovider"
    local uri = FileProvider.getUriForFile(activity, authority, targetFile)

    local intent = Intent(Intent.ACTION_SEND)
    intent.setType("text/markdown")
    intent.putExtra(Intent.EXTRA_STREAM, uri)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.putExtra(Intent.EXTRA_TITLE, fileName)

    local chooser = Intent.createChooser(intent, S.ai_export_conv)
    chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    activity.startActivity(chooser)
    sharedByFile = true
  end)

  if sharedByFile then return end

  -- 极端回退（如单元测试或环境异常未配置 FileProvider）
  pcall(function()
    local fallbackText = fullMarkdown
    if #fallbackText > 100000 then
      fallbackText = fallbackText:sub(1, 100000) .. "\n\n...(内容过长已截断)"
    end
    local Intent = luajava.bindClass("android.content.Intent")
    local intent = Intent(Intent.ACTION_SEND)
    intent.setType("text/plain")
    intent.putExtra(Intent.EXTRA_TEXT, fallbackText)
    intent.putExtra(Intent.EXTRA_TITLE, fileName)
    activity.startActivity(Intent.createChooser(intent, S.ai_export_conv))
  end)
end

--- 会话内搜索：实时过滤消息内容，点击结果跳到对应气泡
local function showConvSearch()
  if #messages() == 0 then return end
  local searchViews = {}
  local searchDlg
  local content = loadlayout({
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "16dp",
    {
      EditText,
      id = "searchInput",
      layout_width = "match",
      layout_height = "wrap",
      minHeight = "46dp",
      hint = S.ai_search_hint,
      textSize = "14sp",
      singleLine = true,
    },
    {
      ScrollView,
      layout_width = "match",
      layout_height = "wrap",
      {
        LinearLayout,
        id = "searchResults",
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        layout_marginTop = "8dp",
      },
    },
  }, searchViews)

  local function jumpToMessage(msg)
    if views.msgRecycler and chatAdapter and currentVisualCards then
      followLatest = false
      for _, card in ipairs(currentVisualCards) do
        if card.toolMessages and card.toolMessages[msg] and not card.expanded then
          expandedTools[card.stableId] = true
          refreshMessageList()
          break
        end
      end
      for pos, card in ipairs(currentVisualCards) do
        if card.message == msg then
          views.msgRecycler.post(function()
            pcall(function()
              local lm = views.msgRecycler.getLayoutManager()
              if lm and lm.scrollToPositionWithOffset then
                lm.scrollToPositionWithOffset(pos - 1, dp(16))
              else
                views.msgRecycler.scrollToPosition(pos - 1)
              end
            end)
          end)
          return
        end
      end
    end
  end

  local function doSearch()
    local container = searchViews.searchResults
    if not container then return end
    container.removeAllViews()
    local query = searchViews.searchInput.text:match("^%s*(.-)%s*$")
    if query == "" then return end
    local lowerQuery = query:lower()
    local count = 0
    for _, msg in ipairs(messages()) do
      if count >= 30 then break end
      local text = tostring(msg.content or "")
      local lowerText = text:lower()
      local start = lowerText:find(lowerQuery, 1, true)
      if start then
        count = count + 1
        local left = math.max(1, start - 40)
        while left <= #text and text:byte(left) >= 128 and text:byte(left) < 192 do left = left + 1 end
        local snippet = previewText(text:sub(left), start - left + #query + 60)
        if left > 1 then snippet = "…" .. snippet end
        local role = msg.role == "user" and S.ai_you or (msg.role == "assistant" and "AI" or "[tool]")
        local target = msg
        local resultRow = loadlayout({
          MaterialCardView,
          radius = "10dp",
          CardElevation = 0,
          CardBackgroundColor = ColorSurfaceContainerHigh,
          layout_width = "match",
          layout_height = "wrap",
          clickable = true,
          focusable = true,
          {
            LinearLayout,
            orientation = "vertical",
            layout_width = "match",
            layout_height = "wrap",
            padding = "10dp",
            {
              MaterialTextView,
              text = role,
              textSize = "11sp",
              textStyle = "bold",
              textColor = ColorPrimary,
            },
            {
              MaterialTextView,
              text = snippet,
              textSize = "12sp",
              textColor = ColorText,
              maxLines = 2,
              ellipsize = "end",
              layout_marginTop = "2dp",
            },
          },
        })
        resultRow.onClick = function()
          if searchDlg then searchDlg.dismiss() end
          jumpToMessage(target)
        end
        local lp = LinearLayout.LayoutParams(-1, -2)
        lp.bottomMargin = dp(6)
        container.addView(resultRow, lp)
      end
    end
    if count == 0 then
      container.addView(loadlayout({
        MaterialTextView,
        text = S.ai_search_empty,
        textSize = "13sp",
        textColor = ColorText,
        paddingTop = "24dp",
        paddingBottom = "24dp",
        layout_width = "match",
        layout_height = "wrap",
      }))
    end
  end

  local pendingSearch = nil
  pcall(function()
    searchViews.searchInput.addTextChangedListener({
      beforeTextChanged = function() end,
      onTextChanged = function() end,
      afterTextChanged = function()
        -- 250ms 防抖，避免中文输入法连续击键时频繁重新构建 30 个 CardView
        if pendingSearch then searchViews.searchInput.removeCallbacks(pendingSearch) end
        pendingSearch = Runnable({
          run = function()
            doSearch()
          end
        })
        searchViews.searchInput.postDelayed(pendingSearch, 250)
      end,
    })
  end)

  searchDlg = MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_search_conv)
    .setView(content)
    .setNegativeButton(S.ai_close, nil)
    .show()
end

local function showCommandMenu()
  local items = {}
  local menuDialog

  local function addSection(label)
    items[#items + 1] = {
      MaterialTextView,
      text = label,
      textSize = "12sp",
      textStyle = "bold",
      textColor = ColorPrimary,
      paddingLeft = "16dp",
      paddingTop = "12dp",
      paddingRight = "16dp",
      paddingBottom = "4dp",
      layout_width = "match",
      layout_height = "wrap",
    }
  end

  local function addAction(label, enabled, action)
    local actionIndex = #items + 1
    items[actionIndex] = {
      MaterialTextView,
      id = "cmd_" .. actionIndex,
      text = label,
      textSize = "15sp",
      textColor = ColorOnSurface,
      gravity = "center_vertical",
      paddingLeft = "16dp",
      paddingRight = "16dp",
      minHeight = "48dp",
      enabled = enabled,
      alpha = enabled and 1 or 0.42,
      clickable = enabled,
      layout_width = "match",
      layout_height = "wrap",
      onClick = enabled and function()
        if menuDialog then menuDialog.dismiss() end
        action()
      end or nil,
    }
  end

  local hasTurn = false
  for _, message in ipairs(messages()) do
    if message.role == "user" and not message.compressed_summary then hasTurn = true break end
  end
  local idle = not AgentTurn.isActive() and not waitingForFile()
  addSection(S.ai_command_conversation)
  addAction(S.ai_new_conv_btn, not waitingForFile(), newConversation)
  addAction(S.ai_compress_context, idle and #messages() > 0, compressCurrentContext)
  addAction(S.ai_undo_turn, idle and hasTurn, undoLastTurn)
  addAction(S.ai_redo_turn, idle and Session.canRedo(), redoLastTurn)
  addAction(S.ai_search_conv, #messages() > 0, showConvSearch)
  addAction(S.ai_export_conv, #messages() > 0, exportConversation)
  if contextUsage then
    items[#items + 1] = { MaterialTextView, text = contextUsage, textSize = "12sp", textColor = ColorText,
      paddingStart = "16dp", paddingEnd = "16dp", paddingBottom = "8dp", layout_width = "match", layout_height = "wrap" }
  end
  addSection(S.ai_command_files)
  addAction(S.ai_undo_file, idle and AgentChat.hasFileUndo(), undoFileChange)
  addAction(S.ai_redo_file, idle and AgentChat.hasFileRedo(), redoFileChange)
  local legacyHistory=AgentChat.getLegacyFileHistory and AgentChat.getLegacyFileHistory()
  if legacyHistory then
    addAction("旧文件历史（只读）", true, function()
      local lines={legacyHistory.reason}
      for _,source in ipairs(legacyHistory.sources or {}) do
        lines[#lines+1]="\n"..tostring(source.source).."\n校验: "..(source.valid and "结构及文件内容 fingerprint 通过" or tostring(source.validationError or "存在无效记录"))
        for _,entry in ipairs(source.entries or {}) do
          lines[#lines+1]=tostring(entry.direction).." · "..tostring(entry.name).." · "..tostring(entry.path)
            .."\n"..(entry.valid and "只读，尚未导入" or "校验失败")..(entry.scopeMatches and "" or "；属于其他项目 scope")
        end
      end
      MaterialAlertDialogBuilder(activity).setTitle("旧文件历史（只读）")
        .setMessage(table.concat(lines,"\n")).setPositiveButton(S.ai_close,nil).show()
    end)
  end
  addSection(S.ai_command_workspace)
  addAction(S.ai_center_title, not waitingForFile(), function()
    local scope = ProjectContext.snapshot()
    getActivityUtil().open("agent_center", scope.projectRoot or scope.directory, Session.id() or "",
      AgentTurn.isActive(), scope.directory)
  end)
  addAction(S.ai_manage_model, idle, showModelManager)
  addAction(S.ai_settings, true, showSettings)
  addAction(S.ai_agent_help, true, showAgentHelp)

  local contentTree = {
    ScrollView,
    layout_width = "match",
    layout_height = "wrap",
    fillViewport = true,
    {
      LinearLayout,
      orientation = "vertical",
      layout_width = "match",
      layout_height = "wrap",
      paddingLeft = "8dp",
      paddingTop = "4dp",
      paddingRight = "8dp",
      paddingBottom = "4dp",
    },
  }
  local innerLayout = contentTree[2]
  for _, item in ipairs(items) do
    innerLayout[#innerLayout + 1] = item
  end

  local dialogViews = {}
  local view = loadlayout(contentTree, dialogViews)
  menuDialog = MaterialAlertDialogBuilder(activity)
    .setTitle(S.ai_commands)
    .setView(view)
    .setNegativeButton(S.ai_close, nil)
    .show()
end

-- ─── 确认对话框 ──

local function fileConfirmation(toolName, args, scope)
  local function target(path)
    local resolved, location, kind = AgentChat.describeFileTarget(path, scope)
    if not resolved then return nil end
    return S["ai_file_location_" .. location]:format(displayField(resolved)), kind
  end
  local path, kind = target(args.path)
  local title = toolDisplayName(toolName)
  local preview, consequence
  if not path then return title, S.ai_file_target_invalid end
  if toolName == "create_file" then
    if kind == "file" then title = S.ai_overwrite_file end
    consequence = S.ai_file_write_effect
    preview = previewText(args.content, 500)
  elseif toolName == "create_folder" then
    consequence = S.ai_file_mkdir_effect
  elseif toolName == "delete_file" then
    consequence = S.ai_file_delete_effect
  elseif toolName == "delete_folder" then
    consequence = S.ai_file_delete_dir_effect
  elseif toolName == "apply_patch" then
    consequence = S.ai_file_patch_effect
    preview = previewText(args.patch, 2200)
  elseif toolName == "replace_in_file" then
    consequence = S.ai_file_replace_effect
    preview = S.ai_file_replace_preview:format(previewText(args.old, 300), previewText(args.new, 300))
  elseif toolName == "append_file" then
    consequence = S.ai_file_append_effect
    preview = previewText(args.content, 500)
  elseif toolName == "rename_file" then
    local destination = target(args.new_path)
    if not destination then return title, S.ai_file_target_invalid end
    path = S.ai_confirm_rename:format(path, destination)
    consequence = S.ai_file_rename_effect
  end
  return title, path .. "\n\n" .. consequence .. "\n\n" .. S.ai_confirm_undo_hint, preview, true
end

local function showToolConfirm(toolName, args, onAllow, onDeny)
  local title, message, preview, validFile, scope
  local entry = ToolRegistry.get(toolName)
  if entry and entry.fileMutation then
    scope = ProjectContext.snapshot()
    title, message, preview, validFile = fileConfirmation(toolName, args, scope)
  elseif toolName == "run_lua" then
    title = S.ai_run_code
    message = S.ai_confirm_code
    preview = previewText(args.code or args.content, 2000)
    local hosts = args.network_hosts or args.networkHosts
    if type(hosts) == "string" then hosts = { hosts } end
    if type(hosts) == "table" and #hosts > 0 then
      local hostLines = {}
      for _, host in ipairs(hosts) do
        hostLines[#hostLines + 1] = displayField(host)
      end
      message = message .. S.ai_confirm_code_network:format(table.concat(hostLines, "\n"))
    end
  elseif toolName == "fetch_url" then
    title = S.ai_fetch_url
    local method = displayField(args.method or "GET"):upper()
    local url = displayField(args.url)
    message = S.ai_confirm_fetch_url:format(method, url)
  elseif toolName:match("^mcp::") or toolName:match("^mcp__") then
    title = S.ai_confirm_external_title
    local okArgs, encodedArgs = pcall(json.encode, args or {})
    local argsPreview = okArgs and tostring(encodedArgs) or tostring(args or "")
    if #argsPreview > 2000 then argsPreview = argsPreview:sub(1, 2000) .. "\n…" end
    message = S.ai_confirm_external_message:format(toolDisplayName(toolName), argsPreview)
      .. "\n\n" .. S.ai_confirm_external_hint
  elseif toolName == "read_file" or toolName == "read_files"
      or toolName == "list_dir" or toolName == "search_in_files" then
    title = S.ai_confirm_external_read_title
    local target = args.path or (type(args.paths) == "table" and table.concat(args.paths, "\n")) or args.paths or "?"
    message = S.ai_confirm_external_read_message:format(tostring(target))
  else
    title = S.ai_confirm_tool_title
    message = S.ai_confirm_tool_message:format(toolDisplayName(toolName))
  end

  local decided = false
  local function denyOnce()
    if decided then return end
    decided = true
    activeToolConfirm = nil
    if onDeny then onDeny() end
  end

  local body = {
    LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    { MaterialTextView, text = message, textSize = "14sp", textColor = ColorOnSurface,
      lineSpacingMultiplier = 1.25, textIsSelectable = true,
      layout_width = "match", layout_height = "wrap" },
  }
  if preview and preview ~= "" then
    body[#body + 1] = { MaterialTextView, text = S.ai_preview, textSize = "13sp", textStyle = "bold",
      textColor = ColorOnSurface, layout_width = "match", layout_height = "wrap", layout_marginTop = "16dp" }
    body[#body + 1] = { MaterialTextView, text = preview, textSize = "13sp", textColor = ColorOnSurface,
      typeface = Typeface.MONOSPACE, textIsSelectable = true, layout_width = "match", layout_height = "wrap",
      layout_marginTop = "4dp" }
  end
  local dialogView = loadlayout({
    ScrollView,
    layout_width = "match",
    layout_height = "wrap",
    fillViewport = true,
    paddingLeft = "24dp",
    paddingRight = "24dp",
    paddingTop = "8dp",
    paddingBottom = "8dp",
    body,
  })

  local builder = MaterialAlertDialogBuilder(activity)
    .setTitle(title)
    .setView(dialogView)
    .setNegativeButton(S.ai_deny, denyOnce)
  if not scope or validFile then
    builder.setPositiveButton(scope and title or S.ai_allow, function()
      if decided then return end
      -- A file that appeared while the dialog was open needs an explicit
      -- overwrite confirmation rather than the original create action.
      local targetChanged = scope and not ProjectContext.isCurrent(scope, "exact")
      if scope and not targetChanged and toolName == "create_file" and title ~= S.ai_overwrite_file then
        local _, _, kind = AgentChat.describeFileTarget(args.path, scope)
        targetChanged = kind == "file"
      end
      if targetChanged then
        print(S.ai_file_target_changed)
        denyOnce()
        return
      end
      decided = true
      activeToolConfirm = nil
      if onAllow then onAllow() end
    end)
  end
  local confirm = builder.show()
  activeToolConfirm = confirm
  confirm.setOnCancelListener(function() denyOnce() end)
end

-- ─── 会话持久化 ──

saveHistory = function(updates)
  local projectPath = AgentChat.getCurrentProjectPath()
  local id, workset = Session.id(), messages()
  local merged = {}
  if type(updates) == "table" then
    for key, value in pairs(updates) do merged[key] = value end
  end
  -- A failed whole-turn undo can be retried only against that same empty workset.
  local pending = unsavedHistory
  if #workset == 0 and pending and pending.emptyUndo and pending.messages == workset
      and pending.id == id and pending.projectPath == projectPath then
    merged.__allow_empty = true
  end
  if not Session.canPersist(projectPath, merged) then return false end
  -- 镜像同步会话级状态：任务计划与累计用量随每次落盘持久化，
  -- 与工具回合的状态提交合并为同一次写入
  if merged.todos == nil then
    merged.todos = TodoManager.get() or {}
    merged.usage = Session.usageRecord()
  end
  local ok, saved = pcall(AgentChat.saveConversation, id, workset, merged)
  if ok and saved then
    if unsavedHistory and unsavedHistory.messages == workset then unsavedHistory = nil end
    Session.syncHadMessages()
    return saved
  end
  unsavedHistory = { id = id, projectPath = projectPath, messages = workset,
    emptyUndo = #workset == 0 and merged.__allow_empty == true }
  return false
end

local function conversationMessageCount(conv)
  if not conv then return 0 end
  if type(conv.messages) == "table" then return #conv.messages end
  return tonumber(conv.messageCount) or 0
end

--- 打开面板时自动建出来的空会话：没有消息，名字也还是占位。
local function isPlaceholderConversation(conv)
  if conversationMessageCount(conv) > 0 then return false end
  local name = tostring(conv and conv.name or "")
  return name == "" or name == "新对话" or name == S.ai_new_conv or name == S.ai_unnamed_conv
end

--- 打开面板时回到最近一条真正有内容的会话；没有就留空，不写记录。
local function resumeConversation()
  local guard = 0
  while guard < 20 do
    guard = guard + 1
    local conv = AgentChat.getCurrentConv()
    if not conv then return nil end
    if not isPlaceholderConversation(conv) then return conv end
    if not AgentChat.deleteConversation(conv.id) then return nil end
  end
  return nil
end

--- 草稿在第一条消息发出时才创建。失败则保留输入框里的文字。
local function ensureConversation()
  local projectPath = AgentChat.getCurrentProjectPath()
  if Session.loaded() and Session.id() and Session.id() ~= ""
      and Session.projectPath() == projectPath then
    return true
  end
  local created = AgentChat.createConversation()
  if not created then return false end
  Session.beginCreated(created, projectPath)
  if views.aiTitle then views.aiTitle.setText(S.ai_new_conv); updateProjectLabel() end
  return true
end

loadHistory = function(resetTurnHistory)
  local projectPath = AgentChat.getCurrentProjectPath()
  local dirty = unsavedHistory and unsavedHistory.messages == messages()
    and unsavedHistory.id == Session.id() and unsavedHistory.projectPath == projectPath
  -- The persisted copy can be stale or even look like an empty placeholder after a failed save.
  local conv = dirty and AgentChat.getCurrentConv()
  if not conv or conv.id ~= Session.id() then conv = resumeConversation() end
  local sameConversation = conv and Session.loaded()
    and Session.id() == conv.id and Session.projectPath() == projectPath
  -- 同一会话重开面板时，回调仍持有工作集里的消息对象。
  local keepWorkset = sameConversation and (dirty or resetTurnHistory == false)
  if dirty and sameConversation and not AgentTurn.isActive() then saveHistory({ running = false }) end
  if not keepWorkset then
    if AgentTurn.isActive() or (Session.loaded() and not sameConversation) then
      -- 当前选择可能已改变；先收尾旧会话，不改存储中的选择。
      AgentTurn.invalidate()
    end
    unsavedHistory = nil
    editingMessage = nil
    expandedTools, contextUsage, composerNotice = {}, nil, nil
    skipContext, followLatest = false, true
    Session.resetTurns()
    if AgentChat.clearActiveSkill then AgentChat.clearActiveSkill() end
  end
  if not conv then
    Session.beginDraft(projectPath)
    TodoManager.set(nil)
  elseif not keepWorkset then
    Session.activate(conv, projectPath)
    -- 会话的任务计划随会话切换整体注入（空/缺失即清空）
    TodoManager.set(conv.todos)
    -- 会话激活技能恢复：按记录的技能名重查正文（无记录/找不到即保持清空）
    if type(conv.skills) == "table" and next(conv.skills) ~= nil then
      pcall(function() AgentChat.restoreSkillFromConv(conv) end)
    end
    local repaired = Session.closeInterruptedTools(S.ai_tool_result_unconfirmed)
    -- 上次会话的任务可能被应用退出打断：注入提示并清除标记。
    if conv.running then
      messages()[#messages() + 1] = { role = "assistant", content = S.ai_task_interrupted, local_notice = true }
    end
    if repaired or conv.running then
      pcall(saveHistory, { running = false })
    end
    Session.syncHadMessages()
  end
  if views.aiTitle then views.aiTitle.setText(conv and convName(conv) or S.ai_new_conv) end
  updateProjectLabel()
  updateContextAction()
  updatePlanStrip()
  renderCards()
  return #messages()
end

renderCards = function()
  -- 重建气泡：统一由 RecyclerView 虚拟化 Adapter 数据驱动更新
  local welcomeData = nil
  if Session.loaded() and #messages() == 0 then
    welcomeData = { title = S.ai_welcome_title, body = S.ai_welcome_body }
  end
  local cards = MessageItemFlattener.flatten(messages(), {
    activeStream = AgentTurn.activeStream(),
    subtask = SubagentRunner.isRunning() and SubagentRunner.progressInfo() or nil,
    welcome = welcomeData,
    expandedTools = expandedTools,
    actionsEnabled = not AgentTurn.isActive() and not waitingForFile(),
    isToolError = isToolError,
  })
  currentVisualCards = cards
  if views.messageFrame then
    local visibility = #cards > 0 and VISIBLE or GONE
    views.messageFrame.setVisibility(visibility)
    views.composerDivider.setVisibility(visibility)
  end
  if chatAdapter then
    chatAdapter.submitMessages(cards)
  end
  scrollDown()
  updateComposer()

  -- 子代理仍在运行时恢复实时卡片；已完成的清除（结果气泡已由卡片流统一呈现）
  BubbleRenderer.syncSubtask(SubagentRunner.isRunning() and SubagentRunner.progressInfo() or nil)
end

-- ─── 发送消息 ──

local function dispatchUserTurn(text)
  local context = not skipContext and AgentChat.buildContext() or nil
  local request = context and context ~= "" and (context .. "\n\n用户问题: " .. text) or text
  skipContext, followLatest, composerNotice = false, true, nil
  updateContextAction(context)
  AgentTurn.bumpGeneration()
  AgentTurn.send(false, request)
  refreshMessageList()
end

sendMessage = function()
  if AgentTurn.isActive() or waitingForFile() then return end

  local input = views.msgInput
  if not input then return end

  local text = tostring(input.text):match("^%s*(.-)%s*$")
  if text == "" then return end
  if not AgentChat.hasApiKey() then showModelPicker(); return end
  if not ensureConversation() then
    composerNotice = S.ai_chat_history_save_failed
    updateComposer()
    return
  end

  local original, candidate = messages(), {}
  local originalCheckpoint, originalDirty = Session.checkpoint(), unsavedHistory
  for _, msg in ipairs(original) do
    if msg == editingMessage then break end
    candidate[#candidate + 1] = msg
  end
  candidate[#candidate + 1] = { role = "user", content = text }
  Session.setMessages(candidate)
  local skill = AgentChat.selectSkill(text)
  local updates
  if skill then
    local conv = AgentChat.getCurrentConv()
    local skills = conv and conv.skills or {}
    skills[skill.name] = true
    updates = { skills = skills }
  end
  if not saveHistory(updates) then
    Session.setMessages(original)
    Session.setCheckpoint(originalCheckpoint)
    unsavedHistory = originalDirty
    AgentChat.restoreSkillFromConv(AgentChat.getCurrentConv())
    composerNotice = S.ai_chat_history_save_failed
    updateComposer()
    return
  end
  unsavedHistory = nil
  editingMessage = nil
  Session.clearRedo()
  input.setText("")
  dispatchUserTurn(text)
end

--- Only the latest completed reply can replace its own turn. File history is independent.
regenerateLastTurn = function(reply)
  if AgentTurn.isActive() or waitingForFile() then return false end
  local replyIndex, userIndex = MessageItemFlattener.regeneratableIndex(messages())
  if not replyIndex or messages()[replyIndex] ~= reply then return false end
  if not AgentChat.hasApiKey() then showModelPicker(); return false end

  local function regenerate()
    if AgentTurn.isActive() or waitingForFile() then return false end
    local original = messages()
    local latest, user = MessageItemFlattener.regeneratableIndex(original)
    if not latest or original[latest] ~= reply or not AgentChat.hasApiKey() then return false end
    local checkpoint, dirty = Session.checkpoint(), unsavedHistory
    local text = tostring(original[user].content or "")
    local shortened = {}
    for index = 1, user do shortened[index] = original[index] end
    Session.setMessages(shortened)
    if not saveHistory() then
      Session.setMessages(original)
      Session.setCheckpoint(checkpoint)
      unsavedHistory = dirty
      composerNotice = S.ai_chat_history_save_failed
      updateComposer()
      return false
    end
    unsavedHistory = nil
    Session.clearRedo()
    dispatchUserTurn(text)
    return true
  end

  for index = userIndex + 1, replyIndex - 1 do
    if messages()[index].role == "tool" then
      MaterialAlertDialogBuilder(activity)
        .setTitle(S.ai_regenerate)
        .setMessage(S.ai_regenerate_tools_hint)
        .setPositiveButton(S.ai_regenerate, regenerate)
        .setNegativeButton(S.ai_cancel, nil).show()
      return true
    end
  end
  return regenerate()
end

--- 编辑重发：把该用户消息回填输入框并进入编辑态（发送时原地替换并截断后续）
editUserMessage = function(stateMessage)
  if AgentTurn.isActive() or waitingForFile() or not views.msgInput then return end
  local index = MessageItemFlattener.latestUserIndex(messages())
  if not index or messages()[index] ~= stateMessage then return end
  editingMessage = stateMessage
  composerNotice = nil
  views.msgInput.setText(tostring(stateMessage.content or ""))
  updateComposer()
  pcall(function() views.msgInput.requestFocus() end)
end

-- ─── 供应商与模型设置 UI（已抽到 mods/agent/SettingsUi）──
-- 全部供应商/模型/AI 设置对话框原样迁出，模型标签刷新经 configure 注入；
-- 保留 ChatUI 侧的转发声明，调用点零改动。
local SettingsUi = require("mods.agent.SettingsUi")
showModelPicker = SettingsUi.showModelPicker
showModelManager = SettingsUi.showModelManager
showSettings = SettingsUi.showSettings
-- ─── 会话管理（UI 已抽到 mods/agent/ConvUi）──
-- 状态序列（切换/新建/删除后重载/重命名刷新）留在 ChatUI，经 configure 注入。

-- 统一的会话切换序列（面板内列表、首屏 chips 与对外 openConversation 共用）
local function switchToConversation(conv)
  if Session.loaded() and Session.id() == conv.id and Session.projectPath() == AgentChat.getCurrentProjectPath() then
    return true
  end
  if waitingForFile() then print(S.ai_file_result_pending); return false end
  if Session.loaded() and not saveHistory() then
    composerNotice = S.ai_chat_history_save_failed
    updateComposer()
    return false
  end
  if not AgentChat.setCurrentConv(conv.id) then
    composerNotice = S.ai_conv_open_failed
    updateComposer()
    return false
  end
  AgentTurn.invalidate()
  Session.beginSwitch(conv.id, AgentChat.getCurrentProjectPath())
  loadHistory(true)
  if views.msgInput then views.msgInput.setText("") end
  return true
end

-- 新会话先只留在内存里。第一条消息发出时才创建记录，避免列表里堆未命名空会话。
newConversation = function()
  if waitingForFile() then print(S.ai_file_result_pending); return false end
  if Session.loaded() and not saveHistory() then
    composerNotice = S.ai_chat_history_save_failed
    updateComposer()
    return false
  end
  AgentTurn.invalidate()
  editingMessage, contextUsage, composerNotice, expandedTools = nil, nil, nil, {}
  skipContext, followLatest = false, true
  Session.beginDraft(AgentChat.getCurrentProjectPath())
  TodoManager.set(nil)
  if views.aiTitle then views.aiTitle.setText(S.ai_new_conv) end
  if updateProjectLabel then updateProjectLabel() end
  updatePlanStrip()
  if views.msgInput then views.msgInput.setText("") end
  updateContextAction()
  renderCards()
  return true
end

local ConvUi = require("mods.agent.ConvUi")
showConvList = ConvUi.showConvList

-- ─── 展开 BottomSheet ──

local function expandSheet(dlg, content)
  if not dlg then return end
  pcall(function()
    local window = dlg.getWindow()
    if window then
      local wlp = window.getAttributes()
      wlp.height = -1  -- MATCH_PARENT 撑满到底部
      wlp.gravity = 80
      window.setAttributes(wlp)
    end

    local sheet
    local mid = activity.getResources().getIdentifier("design_bottom_sheet", "id", activity.getPackageName())
    if mid == 0 then
      mid = activity.getResources().getIdentifier("design_bottom_sheet", "id", "com.google.android.material")
    end
    if mid ~= 0 then sheet = dlg.findViewById(mid) end
    if not sheet and content then
      pcall(function() sheet = content.getParent() end)
    end
    if not sheet then return end

    local behavior = BottomSheetBehavior.from(sheet)
    if behavior then
      pcall(function() behavior.setSkipCollapsed(true) end)
      pcall(function() behavior.setDraggable(false) end)
      behavior.setState(BottomSheetBehavior.STATE_EXPANDED)
    end
  end)
end

local function hideEditorKeyboard()
  if not activity or not activity.getCurrentFocus then return end
  local focused = activity.getCurrentFocus()
  if not focused then return end
  pcall(function()
    local imm = activity.getSystemService("input_method")
    if imm then imm.hideSoftInputFromWindow(focused.getWindowToken(), 0) end
  end)
end

-- ─── 显示聊天面板 ──

function _M.show(startDraft)
  if startDraft and waitingForFile() then print(S.ai_file_result_pending); return false end
  if dialog then
    local previous = dialog
    -- Android queues the dismiss listener; release the old views before rebinding.
    if releasePanel then releasePanel() end
    previous.dismiss()
  end

  views = {}
  followLatest, scrollQueued, alignTail = true, false, false
  editingMessage = nil
  local content = loadlayout(res.layout.ai_chat_panel, views)
  -- The input type can reset the line limit when it changes the multiline mode.
  if views.msgInput then views.msgInput.setMaxLines(4) end
  -- The editor may still own the IME while its symbol bar is visible. Hide it
  -- before measuring the full-height sheet so the first expansion uses the
  -- activity height rather than the keyboard-reduced editor area.
  hideEditorKeyboard()

  -- 后台预取 MCP 工具缓存（避免主线程同步网络请求）
  pcall(function()
    if MCPClient and MCPClient.refreshToolsAsync then
      MCPClient.refreshToolsAsync(nil, AgentChat.getCurrentProjectPath())
    end
  end)

  -- 初始化 RecyclerView 适配器（真机环境加载，单测环境自动降级）
  local detachScroll
  pcall(function()
    if views.msgRecycler then
      local RecyclerView = luajava.bindClass("androidx.recyclerview.widget.RecyclerView")
      local LinearLayoutManager = luajava.bindClass("androidx.recyclerview.widget.LinearLayoutManager")
      local AgentChatAdapter = luajava.bindClass("com.nekolaska.agent.adapter.AgentChatAdapter")

      local layoutManager = LinearLayoutManager(activity)
      views.msgRecycler.setLayoutManager(layoutManager)

      -- 禁用默认条目闪烁动画，确保打字流与更新平滑稳定
      pcall(function()
        local animator = views.msgRecycler.getItemAnimator()
        if animator then animator.setSupportsChangeAnimations(false) end
      end)

      local delegate
      delegate = {
        getItemViewType = function(item, position)
          return item.viewType or 0
        end,
        onCreateViewHolder = function(parent, viewType)
          local LuaCustRecyclerHolder = luajava.bindClass("github.znzsofficial.adapter.LuaCustRecyclerHolder")
          local dummy = loadlayout({
            LinearLayout,
            layout_width = "match",
            layout_height = "wrap",
            orientation = "vertical",
          })
          local lp = RecyclerView.LayoutParams(-1, -2)
          dummy.setLayoutParams(lp)
          return LuaCustRecyclerHolder(dummy)
        end,
        onBindViewHolder = function(holder, item, position)
          if streamView.holder == holder then streamView = {} end
          local itemView = holder.itemView
          itemView.removeAllViews()
          local vt = item.viewType or 0
          local cardView
          if vt == 0 then
            cardView = BubbleRenderer.createMessageView("user", item.content, item.message, { isLastUser = item.isLastUser })
          elseif vt == 1 then
            cardView = BubbleRenderer.createMessageView("assistant", item.content, item.message,
              { isLastAssistant = item.isLastAssistant, canContinue = item.isLastUser })
          elseif vt == 2 then
            cardView = BubbleRenderer.createToolView(item.toolName, item.args or {}, item.result, item.toolOk,
              item.fileResult, item.text, item.message)
          elseif vt == 4 then
            -- 流式动态卡片
            local streamViews = {}
            cardView = loadlayout({
              LinearLayout,
              layout_width = "match",
              layout_height = "wrap",
              orientation = "vertical",
              paddingBottom = "14dp",
              {
                MaterialTextView,
                id = "aiStreamText",
                text = item.text or "",
                textSize = "14sp",
                textColor = ColorOnSurface,
                lineSpacingMultiplier = 1.4,
              },
            }, streamViews)
            streamView = { holder = holder, bubble = cardView, textView = streamViews.aiStreamText, id = item.streamId }
          elseif vt == 5 then
            -- 完整保留错误重试卡片（包含一键重试、打开设置、压缩上下文与编辑请求）
            local err = tostring(item.error or "")
            local lowerError = err:lower()
            local action = S.ai_retry
            local opensSettings = item.errorKind == "context_budget_exceeded"
              or lowerError:find("http 401", 1, true) or lowerError:find("http 403", 1, true)
              or lowerError:find("api key", 1, true) or lowerError:find("unauthorized", 1, true)
            local compresses = item.errorKind == "context_overflow"
              or (item.errorKind == nil and (lowerError:find("context", 1, true)
                or lowerError:find("token", 1, true) or lowerError:find("too large", 1, true)))
            if opensSettings then action = S.ai_manage_model
            elseif compresses then action = S.ai_compress_retry end

            local errViews = {}
            cardView = loadlayout({
              MaterialCardView,
              radius = "14dp",
              CardElevation = 0,
              strokeWidth = "0dp",
              CardBackgroundColor = ColorErrorContainer,
              layout_width = "match",
              layout_height = "wrap",
              {
                LinearLayout,
                orientation = "vertical",
                padding = "12dp",
                {
                  MaterialTextView,
                  text = err,
                  textSize = "13sp",
                  textColor = ColorOnErrorContainer,
                  lineSpacingMultiplier = 1.3,
                  textIsSelectable = true,
                },
                {
                  LinearLayout,
                  orientation = "vertical",
                  visibility = item.isLastUser and VISIBLE or GONE,
                  layout_width = "match", layout_height = "wrap",
                  layout_marginTop = "8dp",
                  {
                    MaterialButton,
                    id = "recoverButton",
                    text = action,
                    layout_width = "wrap",
                    textSize = "12sp",
                    BackgroundTintList = ColorStateList.valueOf(ColorError),
                    textColor = ColorOnError,
                  },
                  {
                    MaterialButton,
                    id = "editButton",
                    text = S.ai_edit_request,
                    layout_width = "wrap",
                    textSize = "12sp",
                    BackgroundTintList = ColorStateList.valueOf(0),
                    textColor = ColorOnErrorContainer,
                  },
                },
              },
            }, errViews)

            errViews.recoverButton.onClick = function()
              if AgentTurn.isActive() or waitingForFile() then return end
              local message = messages()[item.messageIndex]
              if message ~= item.message or item.messageIndex ~= MessageItemFlattener.latestUserIndex(messages())
                  or not message.request_error then
                print(S.ai_request_expired)
                return
              end
              if opensSettings then
                showModelManager()
                return
              end
              if not AgentChat.hasApiKey() then showModelPicker(); return end
              followLatest, composerNotice = true, nil
              local retryPayload = AgentTurn.retryPayloadFor(message)
              if compresses then
                AgentTurn.compressAndRetry(retryPayload)
              else
                AgentTurn.retry(retryPayload)
              end
            end

            errViews.editButton.onClick = function()
              editUserMessage(item.message)
              if views.msgInput and editingMessage == item.message then
                pcall(function()
                  local imm = activity.getSystemService("input_method")
                  if imm then imm.showSoftInput(views.msgInput, 0) end
                end)
              end
            end
          elseif vt == 6 then
            -- 空会话首屏欢迎卡片
            cardView = loadlayout({
              MaterialCardView,
              radius = "16dp",
              CardElevation = 0,
              strokeWidth = "0dp",
               CardBackgroundColor = ColorUtil.surface.container,
              layout_width = "match",
              layout_height = "wrap",
              {
                LinearLayout,
                orientation = "vertical",
                padding = "16dp",
                {
                  MaterialTextView,
                  text = tostring(item.title or S.ai_welcome_title),
                  textSize = "16sp",
                  textStyle = "bold",
                  textColor = ColorOnSurface,
                },
                {
                  MaterialTextView,
                  text = tostring(item.body or S.ai_welcome_body),
                  textSize = "13sp",
                  textColor = ColorText,
                  lineSpacingMultiplier = 1.3,
                  layout_marginTop = "8dp",
                },
              },
            })
          elseif vt == 7 then
            -- 子代理实时任务进度卡片
            cardView = BubbleRenderer.createSubtaskView(item.subtask)
          elseif vt == 8 then
            cardView = loadlayout({
              MaterialButton, text = item.title, contentDescription = item.title .. ". " .. item.text,
              styleAttr = "?attr/borderlessButtonStyle", allCaps = false, gravity = "start|center_vertical",
              layout_width = "match", layout_height = "wrap", minHeight = "48dp", textSize = "13sp",
              textColor = (item.failed > 0 or item.unconfirmed > 0) and ColorError or ColorText,
              icon = res.drawable(item.expanded and "s_up" or "s_down"),
              iconTint = ColorStateList.valueOf(ColorText), iconSize = dp(18),
              onClick = function()
                followLatest = false
                expandedTools[item.stableId] = not expandedTools[item.stableId] or nil
                refreshMessageList()
              end,
            })
          end
          if cardView then
            itemView.addView(cardView)
          end
        end,
        onBindViewHolderWithPayload = function(holder, item, position, payloads)
          if item.viewType == 4 and streamView.holder == holder and streamView.id == item.streamId
              and streamView.textView then
            streamView.textView.setText(item.text or "")
          else
            delegate.onBindViewHolder(holder, item, position)
          end
        end,
        onViewRecycled = function(holder)
          if streamView.holder == holder then streamView = {} end
        end,
      }
      chatAdapter = AgentChatAdapter(activity, delegate)
      views.msgRecycler.setAdapter(chatAdapter)

      detachScroll = bindMessageScroll(views.msgRecycler, layoutManager)
    end
  end)

  dialog = BottomSheetDialog(activity)
  dialog.setContentView(content)
  local panel = dialog
  local savedNav = nil

  -- 去掉底部间距
  pcall(function()
    local window = dialog.getWindow()
    if window then
      window.getAttributes().gravity = 80  -- Gravity.BOTTOM
      window.setBackgroundDrawableResource(android.R.color.transparent)
      pcall(function()
        local nav = ColorSurfaceContainerLow
        window.setNavigationBarColor(nav)
        -- 底栏露在 Activity 窗口上，对话打开时跟输入区同一色。
        local host = activity.getWindow()
        savedNav = host.getNavigationBarColor()
        host.setNavigationBarColor(nav)
      end)
      pcall(function() window.setNavigationBarContrastEnforced(false) end)
      pcall(function() activity.getWindow().setNavigationBarContrastEnforced(false) end)
      window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    end
  end)

  -- 关闭面板只保存会话，不取消后台请求；停止按钮和上下文切换负责取消。
  releasePanel = function()
    if dialog ~= panel then return end
    if detachScroll then pcall(detachScroll) end
    saveHistory()
    streamView = {}
    chatAdapter = nil
    views = {}
    dialog, releasePanel = nil, nil
    if savedNav ~= nil then
      pcall(function()
        activity.getWindow().setNavigationBarColor(savedNav)
      end)
    end
  end
  panel.setOnDismissListener(releasePanel)

  if views.btnSend then
    views.btnSend.onClick = function() sendMessage() end
  end

  if views.btnCommands then
    views.btnCommands.onClick = function() showCommandMenu() end
  end

  -- 停止按钮
  if views.btnStop then
    views.btnStop.onClick = function()
      if not AgentTurn.isActive() then return end
      views.btnStop.setEnabled(false)
      -- Keep this generation alive until the cancel callback stores partial text.
      AgentTurn.requestStop()
    end
  end

  -- 模型标签点击切换
  if views.modelChip then
    views.modelChip.onClick = function() showModelPicker() end
  end

  -- 任务计划置顶条点击：弹出完整清单
  if views.planStrip then
    views.planStrip.onClick = function()
      local todos = TodoManager.get() or {}
      if #todos == 0 then return end
      local items = {}
      for index, item in ipairs(todos) do
        local mark = "○"
        if item.status == "completed" then
          mark = "✓"
        elseif item.status == "in_progress" then
          mark = "◐"
        end
        items[index] = mark .. "  " .. tostring(item.content or "")
      end
      MaterialAlertDialogBuilder(activity)
        .setTitle(S.ai_todo or S.ai_tool_todo or "任务计划")
        .setItems(items, nil)
        .setPositiveButton(S.ai_close, nil)
        .show()
    end
  end

  -- 上下文指示点击：预览本次将附带的内容，并可在“附带/跳过”间切换
  if views.contextAction then
    views.contextAction.onClick = function()
      local context = AgentChat.buildContext()
      if context == "" then updateContextAction(context); return end
      local wasSkipped, workset = skipContext, messages()
      MaterialAlertDialogBuilder(activity)
        .setTitle(wasSkipped and S.ai_ctx_skipped or S.ai_ctx_preview_title)
        .setMessage(context)
        .setPositiveButton(wasSkipped and S.ai_ctx_resume or S.ai_ctx_skip, function()
          if dialog ~= panel or not panel.isShowing() or messages() ~= workset then return end
          skipContext = not wasSkipped
          updateContextAction()
        end)
        .setNegativeButton(S.ai_close, nil)
        .show()
    end
  end

  if views.btnJumpLatest then
    views.btnJumpLatest.onClick = function()
      scrollDown(true)
      views.btnJumpLatest.setVisibility(GONE)
    end
  end

  -- 标题栏关闭/收起按钮
  if views.btnClose then
    views.btnClose.onClick = function() panel.dismiss() end
  end

  -- 标题点击切换会话
  views.sessionHeader.onClick = function() showConvList() end
  if updateProjectLabel then updateProjectLabel() end

  -- 更新模型标签
  updateModelLabel()

  if views.msgInput then
    views.msgInput.addTextChangedListener({
      beforeTextChanged = function() end,
      onTextChanged = function() end,
      afterTextChanged = function() updateComposer() end,
    })
    pcall(function()
      views.msgInput.setOnEditorActionListener({
        onEditorAction = function(v, actionId, event)
          -- 仅在明确的 IME 动作（如“发送/完成”）时触发发送；
          -- 不再拦截 actionId == 0 (IME_NULL)，保留多行输入框按 Enter 键换行的原生语义
          if actionId == 4 or actionId == 6 then
            sendMessage()
            return true
          end
          return false
        end
      })
    end)
  end

  -- 恢复上次会话。显式新建只进入草稿，第一条消息才落盘。
  if startDraft then
    if not newConversation() then loadHistory(false) end
  else
    local keepWorkset = AgentTurn.isActive() or AgentTurn.hasPendingFileResult()
    loadHistory(not keepWorkset)
  end
  panel.setOnShowListener(function()
    if dialog == panel and panel.isShowing() then expandSheet(panel, content) end
  end)
  panel.show()
  expandSheet(panel, content)
  updateComposer()
  AgentTurn.rerenderStream()

  return panel
end

function _M.onBeforeProjectChange()
  saveHistory()
  AgentTurn.invalidate()
  Session.suspend()
end

function _M.refreshProjectContext()
  AgentTurn.invalidate()
  Session.reset()
  if not dialog or not dialog.isShowing() then return end
  loadHistory(true)
  if views.msgInput then views.msgInput.setText("") end
end

function _M.saveCurrentConversation()
  return saveHistory()
end

-- 对外入口：按 id 打开当前工程的某个会话（供外部入口/会话中心使用）。
-- 面板已开时原地切换；未开时先持久化选择再由 show() 加载目标会话。
-- 与面板内切换一致：进行中的回合会被取消（见文档“切换会话会取消当前任务”）。
function _M.openConversation(id)
  if type(id) ~= "string" or id == "" then return false end
  local target
  for _, item in ipairs(AgentChat.listConversations()) do
    if item.id == id then target = item.conversation break end
  end
  if not target then return false end
  local projectPath = AgentChat.getCurrentProjectPath()
  if Session.loaded() and Session.id() == id and Session.projectPath() == projectPath then
    if not isPanelVisible() then _M.show() end
    return true
  end
  if waitingForFile() then print(S.ai_file_result_pending); return false end
  if isPanelVisible() then
    return switchToConversation(target)
  else
    if Session.loaded() and not saveHistory() then return false end
    if not AgentChat.setCurrentConv(target.id) then return false end
    AgentTurn.invalidate()
    Session.beginSwitch(target.id, projectPath)
    _M.show()
  end
  return true
end

-- ─── 插入代码到编辑器 ──

function _M.insertCode(code)
  if not mLuaEditor or mLuaEditor.getVisibility() ~= 0 then
    print(S.ai_need_open_file)
    return
  end

  pcall(function()
    mLuaEditor.paste(tostring(code or ""))
  end)

  print(S.ai_inserted)
end

-- ─── 回合状态机装配 ──
-- 编排逻辑全部位于 AgentTurn；此处注入视图钩子。
-- All action functions are defined before wiring; missing callbacks fail here.
BubbleRenderer.configure({
  scrollDown = scrollDown,
  isPanelVisible = isPanelVisible,
  getContainer = function() return (views.msgRecycler and views.msgRecycler.getParent()) or views.msgRecycler end,
  getMessages = function() return Session.messages() end,
  saveHistory = saveHistory,
  isToolError = isToolError,
  toolDisplayName = toolDisplayName,
  insertCode = _M.insertCode,
  onRegenerate = regenerateLastTurn,
  onEditRequest = editUserMessage,
})
SettingsUi.configure({ updateModelLabel = updateModelLabel })
ConvUi.configure({
  onSwitch = switchToConversation,
  onNew = newConversation,
  onAfterDelete = function(convId)
    -- 只有删除的是当前活跃会话时，才重置当前会话内存状态与视图
    if convId == Session.id() then
      loadHistory(true)
    end
  end,
  onRenamed = function(convId)
    local c = AgentChat.getCurrentConv()
    if views.aiTitle and c and c.id == convId then
      views.aiTitle.setText(convName(c))
      updateProjectLabel()
    end
  end,
})

-- 子代理的 UI 侧钩子：工具确认复用全局确认对话框，
-- 状态条实时显示子任务进度，模型请求计入会话用量统计
SubagentRunner.configure({
  showToolConfirm = function(name, args, onAllow, onDeny)
    showToolConfirm(name, args, onAllow, onDeny)
  end,
  cancelToolConfirm = function()
    if activeToolConfirm then activeToolConfirm.cancel() end
  end,
  setStatus = function(text)
    AgentTurn.setLoadingStatus(text)
  end,
  reportUsage = function(used) Session.addUsage(used) end,
  reportMeasuredUsage = Session.addReportedUsage,
  onProgress = function(info)
    BubbleRenderer.syncSubtask(info)
    if not isRefreshing then
      refreshMessageList()
    end
  end,
})

AgentTurn.configure({
  showViews = function() composerNotice = nil; updateComposer() end,
  hideViews = function() updateComposer(); refreshMessageList() end,
  setLoadingStatusView = function() updateComposer() end,
  isPanelVisible = isPanelVisible,
  scrollDown = scrollDown,
  updateContextUsage = updateContextUsage,
  saveHistory = saveHistory,
  refreshMessageList = function() return refreshMessageList() end,
  showToolConfirm = function(name, args, onAllow, onDeny) showToolConfirm(name, args, onAllow, onDeny) end,
  cancelToolConfirm = function()
    if activeToolConfirm then activeToolConfirm.cancel() end
  end,
  isToolError = function(name, result) return isToolError(name, result) end,
  toolDisplayName = function(name) return toolDisplayName(name) end,
  reportUsage = function(used) Session.addUsage(used) end,
  onTurnSettled = function() maybeGenerateTitle() end,
  setConversationRunning = function(running)
    if Session.loaded() then saveHistory({ running = running == true }) end
  end,
  onRequestError = function(err)
    local latest = MessageItemFlattener.latestUserIndex(messages())
    if not latest or not messages()[latest].request_error then
      composerNotice = tostring(err or S.ai_context_preparation_failed)
    end
    if not isRefreshing then
      refreshMessageList()
    end
  end,
  onStreamChanged = function(streamState)
      if not streamState then
        streamView = {}
        if isPanelVisible() and not isRefreshing then
          refreshMessageList()
        end
        return
      end
      if not isPanelVisible() then return end

      -- Update the adapter's source of truth, not a possibly recycled TextView.
      if chatAdapter and chatAdapter.updateStreamingText(streamState.id, streamState.text or "") then
        scrollDown()
      else
        refreshMessageList()
      end
  end,
})

return _M
