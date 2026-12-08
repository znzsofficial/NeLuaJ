---@diagnostic disable: undefined-global
--- 主界面装配：Actions + 平板 / 功能栏 / 符号栏 / 错误检查
local _M = {}

import "java.io.File"
import "androidx.appcompat.app.ActionBarDrawerToggle"
import "androidx.core.view.GravityCompat"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "com.google.android.material.button.MaterialButton"

import "mods.utils.EditorUtil"

local Actions = require "activities.main.Actions"
local TabletMode = require "activities.main.TabletMode"
local FunctionBar = require "activities.main.FunctionBar"
local SymbolBar = require "activities.main.SymbolBar"
local SearchCode = require "mods.functions.SearchCode"

local VISIBLE = 0
local INVISIBLE = 4
local GONE = 8

local errorTicker, runItem, runButton, shortcuts

_M.Actions = Actions
_M.VISIBLE = VISIBLE
_M.INVISIBLE = INVISIBLE
_M.GONE = GONE

_M.syncEditorEmptyState = function()
  TabletMode.syncEditorEmptyState()
  return _M
end

_M.applyTabletMode = function()
  TabletMode.apply()
  return _M
end

_M.isTabletMode = function()
  return TabletMode.isTabletMode()
end

_M.isLargeScreen = function()
  return TabletMode.isLargeScreen()
end

_M.refreshRunButtons = function()
  local shortcut = shortcuts and shortcuts.run
  if not runButton and not shortcut then return end
  local caption, description, enabled = Actions.runButtonText()
  if runButton then
    runButton.setText(caption)
    runButton.setContentDescription(description)
    runButton.setTooltipText(description)
    runButton.setEnabled(enabled)
    runItem.setTitle(description)
  end
  if shortcut then
    shortcut.setText((caption:gsub("\n", " · ")))
    shortcut.setContentDescription(description)
    shortcut.setTooltipText(description)
    shortcut.setEnabled(enabled)
  end
end

_M.bindToolbarRun = function(item)
  runItem = item
  runButton = loadlayout {
    MaterialButton,
    styleAttr = "?attr/borderlessButtonStyle",
    layout_width = "wrap",
    layout_height = "wrap",
    minWidth = "56dp",
    maxWidth = "132dp",
    minHeight = "48dp",
    maxLines = 2,
    ellipsize = "end",
    paddingStart = "8dp",
    paddingEnd = "8dp",
    insetTop = 0,
    insetBottom = 0,
    allCaps = false,
    textSize = "13sp",
    onClick = function(view) Actions.pressRun(view) end,
    onLongClick = function() Actions.pickRunKeyMode(); return true end,
  }
  item.setActionView(runButton)
  _M.refreshRunButtons()
end

_M.syncEditorChrome = function()
  local path = EditorUtil.currentFile()
  if editorLayoutAction then
    local layout = Actions.isLayoutFile(path)
    editorLayoutAction.setVisibility(layout and VISIBLE or GONE)
    if shortcuts and shortcuts.layout_helper then
      shortcuts.layout_helper.setVisibility(layout and GONE or VISIBLE)
    end
  end
  _M.refreshRunButtons()
  if MainActivity and MainActivity.RecyclerView and MainActivity.RecyclerView.refreshActiveFile then
    MainActivity.RecyclerView.refreshActiveFile(path)
  end
  if mSearch.getVisibility() == VISIBLE then
    if path == "" then Actions.hideSearchBar() else SearchCode.refresh() end
  end
end

_M.initView = function()
  mSearch.setVisibility(GONE)
  SearchCode.install()
  editorLayoutAction.onClick = Actions.openLayoutHelper
  local drawerToggle = ActionBarDrawerToggle(activity, drawer, R.string.drawer_open, R.string.drawer_close)
  drawer.setDrawerListener(drawerToggle)
  drawerToggle.syncState()
  TabletMode.setDrawerToggle(drawerToggle)
  mLuaEditor.setVisibility(INVISIBLE)
  pcall(function()
    if open_drawer_btn then
      open_drawer_btn.onClick = function()
        if TabletMode.isTabletMode() then return end
        drawer.openDrawer(GravityCompat.START)
      end
    end
  end)
  drawer.post(function()
    _M.applyTabletMode()
  end)
  return _M
end

_M.initView2 = function()
  mLuaEditor.post(function()
    EditorUtil.init()
    thread(function()
      luajava.bindClass "com.myopicmobile.textwarrior.common.PackageUtil".load(this)
    end)
  end)
  mRecycler.post(function()
    MainActivity.RecyclerView
      .init()
      .bindChrome()
      .update()
  end)
  swipeRefresh.onRefresh = function()
    MainActivity.RecyclerView.update()
  end
  return _M
end

_M.initFunctionTab = function()
  shortcuts = FunctionBar.render(mFunctionTab, Actions)
  _M.syncEditorChrome()
  return _M
end

_M.initBar = function()
  SymbolBar.init(ps_bar)
  return _M
end

_M.initCheck = function()
  local textView = error_Text
  local layout = textView.getParent()

  textView.onClick = function()
    MaterialAlertDialogBuilder(activity)
      .setTitle(res.string.check_error)
      .setMessage(textView.text)
      .show()
  end

  if errorTicker then
    pcall(function() errorTicker.stop() end)
    errorTicker = nil
  end

  errorTicker = luajava.newInstance "com.androlua.Ticker"
  errorTicker.Period = 250
  errorTicker.onTick = function()
    if EditorUtil.currentFile() == "" then
      layout.visibility = GONE
      return
    end
    if mSearch.getVisibility() == VISIBLE then
      local text = EditorUtil.bufferText()
      EditorUtil.refreshBufferState(text)
      SearchCode.refresh(text)
    elseif mLuaEditor.isEdited() then
      EditorUtil.refreshBufferState()
    end
    local error = mLuaEditor.getError()
    if error then
      layout.visibility = VISIBLE
      textView.text = error
    else
      layout.visibility = GONE
    end
  end
  errorTicker.start()
  return _M
end

_M.stopCheck = function()
  if errorTicker then
    pcall(function() errorTicker.stop() end)
    errorTicker = nil
  end
  return _M
end

_M.restoreLastFile = function()
  mLuaEditor.post(function()
    local lastPath = this.getSharedData("lastFile")
    local lastSelect = this.getSharedData("lastSelect")
    if not lastPath or not File(lastPath).exists() then
      return
    end
    -- 工程上下文已被显式切换（首页打开工程的启动参数，或 onResume 消费的
    -- open_agent_* pending）时不回退上次文件，否则会把刚切换的列表覆盖掉
    if tostring(Bean.Path.this_dir or "") ~= tostring(Bean.Path.app_root_pro_dir or "") then
      return
    end

    if not EditorUtil.load(lastPath) then return end
    EditorUtil.setSelection(lastSelect or 0)

    local proDir = Bean.Path.app_root_pro_dir
    if not lastPath:find(proDir, 1, true) then
      return
    end

    local afterPro = lastPath:sub(#proDir + 2)
    local projectName = afterPro:match("^([^/]+)")
    if not projectName then
      return
    end

    local projectDir = proDir .. "/" .. projectName
    if File(projectDir).isDirectory() then
      PathManager.updateDir(projectDir)
      MainActivity.RecyclerView.update()
    end
  end)
  return _M
end

return _M
