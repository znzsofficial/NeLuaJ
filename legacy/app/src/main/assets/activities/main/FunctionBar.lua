--- 功能栏 chips：catalog + Actions 映射 + 渲染
import "android.widget.LinearLayout"
import "android.widget.TextView"

local FunctionBarConfig = require "mods.utils.FunctionBarConfig"
local BarTextSize = require "mods.utils.EditorBarTextSize"
local loadlayout = loadlayout
local attributes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
local rippleRes = attributes.getResourceId(0, 0)
attributes.recycle()

local _M = {}

local function addChip(parent, action, textSize)
  local chip = {
    TextView,
    id = "shortcut",
    textSize = textSize .. "sp",
    backgroundResource = rippleRes,
    text = action.title,
    minHeight = "48dp",
    paddingStart = "12dp",
    paddingEnd = "12dp",
    gravity = "center",
    singleLine = true,
    maxWidth = "220dp",
    ellipsize = "end",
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
  local views = {}
  parent.addView(loadlayout({
    LinearLayout,
    chip,
  }, views))
  return views.shortcut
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
    run = function(view) Actions.pressRun(view) end,
    logs = Actions.openLogs,
    help = function() Actions.openHelp() end,
    ai_chat = function() Actions.openAiChat() end,
  }
end

function _M.buildActions(Actions)
  local click = buildClickMap(Actions)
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
        onLongClick = id == "run" and Actions.pickRunKeyMode or nil,
      }
    end
  end
  return actions
end

function _M.render(parent, Actions)
  parent.removeAllViews()
  local textSize = BarTextSize.read("function_tab_text_size")
  local shortcuts = {}
  for _, action in ipairs(_M.buildActions(Actions)) do
    shortcuts[action.id] = addChip(parent, action, textSize)
  end
  return shortcuts
end

return _M
