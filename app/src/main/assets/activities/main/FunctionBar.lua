--- 功能栏 chips：catalog + Actions 映射 + 渲染
import "android.widget.LinearLayout"
import "android.widget.TextView"

local FunctionBarConfig = require "mods.utils.FunctionBarConfig"
local BarTextSize = require "mods.utils.EditorBarTextSize"
local loadlayout = loadlayout
local rippleRes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground }).getResourceId(0, 0)

local _M = {}

local function addChip(parent, action, textSize)
  local chip = {
    TextView,
    textSize = textSize .. "sp",
    backgroundResource = rippleRes,
    text = action.title,
    paddingLeft = "8dp",
    paddingRight = "8dp",
    paddingTop = "6dp",
    paddingBottom = "6dp",
    clickable = true,
    focusable = true,
    onClick = action.onClick,
  }
  if action.onLongClick then
    chip.longClickable = true
    chip.onLongClick = function()
      action.onLongClick()
      return true
    end
  end
  parent.addView(loadlayout {
    LinearLayout,
    chip,
  })
end

local function buildClickMap(Actions)
  return {
    save = function() Actions.saveCurrentFile() end,
    backup = function() Actions.backupCurrentProject() end,
    format = function() Actions.formatCode() end,
    block_comment = function() Actions.toggleBlockComment() end,
    undo = function() Actions.undo() end,
    redo = function() Actions.redo() end,
    search = function() Actions.showSearchBar() end,
    check_error = function() Actions.checkError() end,
    compile = function() Actions.compileCurrentFile() end,
    analysis_import = function() Actions.openJavaAnalysis() end,
    layout_helper = function() Actions.openLayoutHelper() end,
    api = function() Actions.openApi() end,
    resource = function() Actions.openResource() end,
    media = function() Actions.openMedia() end,
    build = function() Actions.openBuild() end,
    create_project = function() Actions.createProject() end,
    project_settings = function() Actions.openProjectSettings() end,
    run = function() Actions.runCurrent() end,
    logs = Actions.openLogs,
    help = function() Actions.openHelp() end,
    ai_chat = function() Actions.openAiChat() end,
  }
end

local function buildLongClickMap()
  local RunKeyConfig = require "mods.utils.RunKeyConfig"
  return {
    -- 长按运行 → 与设置页相同的运行键配置
    run = function()
      RunKeyConfig.showPicker(this)
    end,
  }
end

function _M.buildActions(Actions)
  local click = buildClickMap(Actions)
  local longClick = buildLongClickMap()
  local ids = FunctionBarConfig.parseIds(this.getSharedData("function_bar", nil))
    or FunctionBarConfig.getDefaultIds()
  local actions = {}
  for _, id in ipairs(ids) do
    local item = FunctionBarConfig.getItem(id)
    local onClick = click[id]
    if item and onClick then
      actions[#actions + 1] = {
        id = id,
        title = FunctionBarConfig.resolveTitle(item),
        onClick = onClick,
        onLongClick = longClick[id],
      }
    end
  end
  if #actions == 0 then
    for _, id in ipairs(FunctionBarConfig.getDefaultIds()) do
      local item = FunctionBarConfig.getItem(id)
      local onClick = click[id]
      if item and onClick then
        actions[#actions + 1] = {
          id = id,
          title = FunctionBarConfig.resolveTitle(item),
          onClick = onClick,
          onLongClick = longClick[id],
        }
      end
    end
  end
  return actions
end

function _M.render(parent, Actions)
  parent.removeAllViews()
  local textSize = BarTextSize.read("function_tab_text_size")
  for _, action in ipairs(_M.buildActions(Actions)) do
    addChip(parent, action, textSize)
  end
end

return _M
