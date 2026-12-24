---@diagnostic disable: undefined-global
--- 主界面装配：Actions + 平板 / 功能栏 / 符号栏 / 错误检查
local _M = {}

import "java.io.File"
import "androidx.appcompat.app.ActionBarDrawerToggle"
import "androidx.core.view.GravityCompat"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"

import "mods.utils.EditorUtil"

local Actions = require "activities.main.Actions"
local TabletMode = require "activities.main.TabletMode"
local FunctionBar = require "activities.main.FunctionBar"
local SymbolBar = require "activities.main.SymbolBar"
local SearchCode = require "mods.functions.SearchCode"
local UI = require "mods.ui.Components"

local VISIBLE = 0
local INVISIBLE = 4
local GONE = 8

local errorTicker, runItem, runButton, shortcuts, members, completionPane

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

_M.bindToolbarRun = function(item, icon)
  runItem = item
  runButton = loadlayout(UI.iconButton {
    icon = icon,
    props = {
      layout_width = "48dp",
      layout_height = "48dp",
      onClick = function(view) Actions.pressRun(view) end,
      onLongClick = function() Actions.pickRunKeyMode(); return true end,
    },
  })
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

  _M.stopCheck()
  local native = luajava.bindClass('com.nekolaska.editor.LuaMembers')
  local bridge = luajava.bindClass('com.nekolaska.editor.LuaJavaCompletion')
  local symbols = luajava.bindClass('com.nekolaska.editor.LegacyNavigation')
  local completion = require('mods.editor.EditorCompletion')
  members = completion.members {
    session = require('mods.editor.EditorSession'),
    root = require('mods.project.ProjectContext').projectKeyOf,
    text = EditorUtil.bufferText,
    peek = function()
      if mSearch.getVisibility() == VISIBLE or not mLuaEditor.hasWindowFocus()
          or not mLuaEditor.hasFocus() or mLuaEditor.isSelectText() then return end
      local sora = mLuaEditor.caretOffset
      local tap = sora and mLuaEditor.symbolTap() or 0
      local composing = sora and mLuaEditor.hasComposingText()
      if composing and tap == 0 then return end
      local at, size, tail = EditorUtil.adapter().prefix(96, 512 * 1024)
      if not tail then return end
      local member = tail:match('[%w_][%.:][%w_]*$') or tail:match('[%w_]%?%.[%w_]*$')
          or (sora and size <= 128 * 1024 and completion.resourceHint(tail))
      local inspect = tap > 0 and size <= 128 * 1024
      if composing and not inspect then return end
      local words = sora and mLuaEditor.wordsForInput()
      -- Keep the UI check bounded. Only the worker resolves classes and
      -- verifies that an unmatched parenthesis actually belongs to a Java call.
      local java = sora and size <= 128 * 1024 and (member or completion.fieldHint(tail) or tail:match('%)[%.:][%w_]*$')
          or tail:gsub('%b()', ' '):match('[%w_]%s*%([^()]*$'))
      local classes
      if sora and not composing and size <= 128 * 1024 and completion.classHint(tail) then
        local index = words or mLuaEditor.wordList()
        if index.isReady() then classes = index end
      end
      if not inspect and not member and not java and not classes and not (words and tail:match('[%a_][%w_]+$')) then return end
      return at, size .. ':' .. tap .. (words and ':words:' or classes and ':classes:' or ':') .. tail,
          words, not member, java, classes, inspect, composing
    end,
    run = function(work, done) xTask(work, done, 'io') end,
    query = function(root, path, text, caret) return native.complete(root, path, text, caret) end,
    inspect = function(text, caret) return symbols.describe(text, caret) end,
    javaQuery = function(text, caret) return bridge.complete(text, caret) end,
    valid = function(root, path, item) return native.valid(root, path, item) end,
    show = SymbolBar.showMembers,
    rename = Actions.renameLocal,
    replace = EditorUtil.replaceBufferRange,
  }

  -- Bind the active pane after a workbench switch. The controller coalesces
  -- identical snapshots from the input callback and the fallback ticker.
  local function bindCompletionPane()
    local pane = mLuaEditor.caretOffset and mLuaEditor or nil
    if completionPane == pane then return end
    if completionPane then completionPane.setCompletionRequest(nil) end
    completionPane = pane
    if pane then
      pane.setCompletionRequest(function()
        if mLuaEditor == pane and members then members.tick() end
      end)
    end
  end
  bindCompletionPane()
  errorTicker = luajava.newInstance "com.androlua.Ticker"
  errorTicker.Period = 250
  errorTicker.onTick = function()
    bindCompletionPane()
    if EditorUtil.currentFile() == "" then
      if members then members.tick() end
      layout.visibility = GONE
      return
    end
    local searching = mSearch.getVisibility() == VISIBLE
    local changed = EditorUtil.adapter().flushChanges(not searching)
    if members then members.tick(changed) end
    if searching then
      SearchCode.refresh(changed or EditorUtil.bufferText())
    end
    -- Sora publishes diagnostics to its own tooltip. Keep the shared tick
    -- for completion and search, without polling the Sora syntax result.
    if mLuaEditor.caretOffset then return end
    local error = mLuaEditor.getError and mLuaEditor.getError()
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
  if completionPane then completionPane.setCompletionRequest(nil); completionPane = nil end
  if members then members.dispose(); members = nil end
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
