--- AI 会话中心：跨工程聚合浏览全部会话，点击回传主界面打开（必要时自动切换工程）。
--- 注意：本页运行在独立 activity 环境，Bean.Path.this_dir 是默认值，
--- 当前工程必须由启动参数传入；本页对会话数据只读，选中/切换/新建一律回传主界面执行。
require "mods.bootstrap"
local ActivityUtil = require "mods.utils.ActivityUtil"
local ConversationStore = require("mods.agent.ConversationStore")
local ConvList = require("mods.agent.ConvList")
local ProjectContext = require("mods.project.ProjectContext")

local MaterialAlertDialogBuilder = bindClass "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local ColorDrawable = bindClass "android.graphics.drawable.ColorDrawable"

this.dynamicColor()
local res = res
local S = res.string

-- 参数来自编辑器；独立 Activity 的 Bean.Path.this_dir 是默认目录。
local launchPath, selectedId, launchRunning, directory = ...
local activeDirectory = ProjectContext.normalize(directory or launchPath)
local currentProject = ProjectContext.projectKeyOf(launchPath)
local currentScope = currentProject or activeDirectory
ConversationStore.configure({ normalizeProjectPath = ProjectContext.normalize,
  getProjectPath = function() return currentScope end })

local ui = {}
local content = loadlayout(res.layout.agent_center, ui)

-- 布局表的 local 色值不会泄漏到本环境，这里独立取色
local ColorUtil = this.themeUtil
local ColorPrimaryContainer = ColorUtil.primary.container
local ColorOnPrimaryContainer = ColorUtil.primary.onContainer
local ColorSurfaceContainerLow = ColorUtil.surface.containerLow
local ColorOnSurface = ColorUtil.surface.on
local ColorStateList = bindClass "android.content.res.ColorStateList"

local barColor = ColorUtil.surface.main
activity.setTitle(S.ai_center_title)
  .setContentView(content)
  .getSupportActionBar() {
    Elevation = 0,
    BackgroundDrawable = ColorDrawable(barColor),
    DisplayHomeAsUpEnabled = true
  }

require("mods.utils.SystemBars").apply(activity.getWindow(), barColor)

function onOptionsItemSelected(item)
  if item.getItemId() == android.R.id.home then
    activity.finish()
    return true
  end
end

local scope = currentProject and "current" or "all"
local records, loadJob, loadError, disposed, pendingSearch
local VISIBLE, GONE = 0, 8

local function styleChip(btn, selected)
  btn.setAllCaps(false)
  btn.setSelected(selected)
  if selected then
    btn.setBackgroundTintList(ColorStateList.valueOf(ColorPrimaryContainer))
    btn.setTextColor(ColorOnPrimaryContainer)
  else
    btn.setBackgroundTintList(ColorStateList.valueOf(ColorSurfaceContainerLow))
    btn.setTextColor(ColorOnSurface)
  end
end

--- 行为回调：跨工程确认后回传；同工程直接回传（打开动作一律在主界面环境执行）
local function onOpen(conv, projectName)
  if projectName then
    MaterialAlertDialogBuilder(activity).setTitle(S.ai_center_switch_project)
      .setMessage(S.ai_center_switch_hint:format(projectName))
      .setPositiveButton(S.open, function()
        ActivityUtil.finishWith("open_agent_conv_switch", projectName .. "\n" .. conv.id)
      end)
      .setNegativeButton(S.ai_cancel, nil)
      .show()
  else
    ActivityUtil.finishWith("open_agent_conv", conv.id)
  end
end

local function render()
  local query = tostring(ui.centerSearch.text):match("^%s*(.-)%s*$"):lower()
  local status = loadError or (not records and S.home_loading)
  ui.centerStatus.setText(status or "")
  ui.centerStatus.setVisibility(status and VISIBLE or GONE)
  ui.centerRetry.setVisibility(loadError and VISIBLE or GONE)
  if not records then return end

  local rows = {}
  for _, record in ipairs(records) do
    local path = ProjectContext.normalize(record.projectPath)
    local same = path == currentScope
    local matches = query == "" or tostring(record.name or ""):lower():find(query, 1, true)
      or path:lower():find(query, 1, true)
    if (scope == "all" or same) and matches then
      local selected = same and record.id == selectedId
      local badge = record.runPending and (selected and launchRunning == true and S.ai_conv_running or S.ai_center_unfinished)
        or (selected and S.ai_current or nil)
      rows[#rows + 1] = { conv = record, projectName = not same and record.projectPath or nil,
        currentProject = same, selected = selected, badgeText = badge }
    end
  end
  local emptyText = query ~= "" and S.ai_center_no_matches
    or (scope == "current" and S.ai_center_current_empty or S.ai_center_empty)
  ConvList.renderList(ui.centerList, rows, onOpen, nil, { emptyText = emptyText })
end

local function refresh()
  if loadJob then return end
  loadError = nil
  if not this.checkStoragePermission() then
    loadError = S.need_manage_permission
    render()
    return
  end
  render()
  local launched, job = pcall(xTask, function()
    local ok, result, err = pcall(ConversationStore.loadIndex, true)
    if ok and not err and type(result) == "table" then
      return { records = result, selectedId = selectedId or ConversationStore.getCurrentId(currentScope, result) }
    end
  end, function(result)
    if disposed or activity.isFinishing() or activity.isDestroyed() then return end
    loadJob = nil
    if type(result) == "table" then records, selectedId = result.records, result.selectedId
    else loadError = S.home_conversations_failed end
    render()
  end, "io")
  if launched then loadJob = job
  else loadError = S.home_conversations_failed; render() end
end

local function bindScopeChips()
  styleChip(ui.chipAll, scope == "all")
  styleChip(ui.chipCurrent, scope == "current")
  ui.chipAll.setText(S.ai_center_all)
  ui.chipCurrent.setText(S.ai_center_current)
end

ui.chipAll.onClick = function()
  if scope == "all" then return end
  scope = "all"
  bindScopeChips()
  render()
end
ui.chipCurrent.onClick = function()
  if scope == "current" then return end
  scope = "current"
  bindScopeChips()
  render()
end
ui.chipCurrent.setVisibility(currentProject and VISIBLE or GONE)
ui.centerProject.setVisibility(currentProject and VISIBLE or GONE)
if currentProject then ui.centerProject.setText(S.ai_project:format(ConvList.shortProject(currentProject))) end
ui.btnNewConv.onClick = function()
  ActivityUtil.finishWith("open_agent_new", activeDirectory)
end
ui.centerRetry.onClick = function()
  if not this.checkStoragePermission() then this.requestStoragePermission() else refresh() end
end
ui.centerSearch.addTextChangedListener({
  beforeTextChanged = function() end,
  onTextChanged = function() end,
  afterTextChanged = function()
    if pendingSearch then ui.centerSearch.removeCallbacks(pendingSearch) end
    pendingSearch = luajava.createProxy("java.lang.Runnable", { run = function()
      pendingSearch = nil
      if not disposed then render() end
    end })
    ui.centerSearch.postDelayed(pendingSearch, 160)
  end,
})

function onResume()
  refresh()
end

function onDestroy()
  disposed = true
  if loadJob then pcall(function() loadJob.cancel() end) end
  if pendingSearch then ui.centerSearch.removeCallbacks(pendingSearch) end
end

bindScopeChips()
content.requestFocus()
refresh()
