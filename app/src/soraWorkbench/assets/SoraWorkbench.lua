-- The IDE and standalone workbench share this module. Both views edit the same
-- EditorUtil document, with one disk baseline, one tab and one navigation history.
local Session = require "mods.editor.EditorSession"
local EditorUtil = require "mods.utils.EditorUtil"
local M = {}
local preference = "workbench_sora"

local function create(sora)
  local className = sora and "com.nekolaska.ideprobe.SoraPane" or "com.androlua.EnhancedLuaEditor"
  return luajava.bindClass(className)(activity)
end

-- Do all fallible construction while the old view and its listener are intact.
-- Never try to recover an unsuccessful switch by reading over the live buffer.
local function mount(sora, snapshot)
  local old, nextView = mLuaEditor
  local parent = old.getParent()
  local ok, err = pcall(function()
    nextView = create(sora)
    if sora then nextView.watchDrawer(drawer) end
    nextView.setVisibility(old.getVisibility())
    parent.addView(nextView, parent.indexOfChild(old), old.getLayoutParams())
    if snapshot then
      local nextEditor = EditorUtil.adapter(nextView)
      nextEditor.loadText(snapshot.text)
      if nextEditor.text() ~= snapshot.text then error("Editor text changed during transfer") end
      if sora and snapshot.caret == snapshot.selectionStart then
        nextEditor.setSelection(snapshot.selectionEnd, snapshot.selectionStart)
      else
        nextEditor.setSelection(snapshot.selectionStart, snapshot.selectionEnd)
      end
      if not EditorUtil.adapter().isCurrent(snapshot) then error("Document changed during transfer") end
    end
    mLuaEditor = nextView
    if snapshot then EditorUtil.initControl() end
    nextView.setId(old.getId())
    parent.removeView(old)
  end)
  if not ok then
    mLuaEditor = old
    if nextView then
      pcall(function() parent.removeView(nextView) end)
      if sora then pcall(function() nextView.disposePane() end) end
    end
    if snapshot then pcall(EditorUtil.applyEditorPrefs) end
    return false, err
  end
  if sora and error_Text then error_Text.getParent().setVisibility(8) end
  -- Keep the text under the finger while class hints appear and disappear.
  -- LuaEditor keeps its original placement above the editor.
  if select_hint_scroll and member_scroll then
    local column = select_hint_scroll.getParent()
    local at, members = column.indexOfChild(select_hint_scroll), column.indexOfChild(member_scroll)
    local target = sora and members - 1 or 0
    if at >= 0 and target >= 0 and at ~= target then
      column.removeView(select_hint_scroll)
      column.addView(select_hint_scroll, target)
    end
  end
  if snapshot then
    -- Invalidate outstanding work even when path, text and caret are identical.
    Session.rebind(snapshot.text)
    EditorUtil.adapter()
    if sora then require("mods.utils.MagnifierManager").destroy() end
    EditorUtil.refreshSelection()
  end
  return true
end

function M.start()
  if this.getSharedData(preference, true) == false then return end
  local ok, err = mount(true)
  if not ok then print(tostring(err)) end
end

function M.changeEditor(sora)
  if Session.current() then
    local ok, saved = pcall(EditorUtil.save)
    if not ok or (saved ~= true and saved ~= "same") then return false, res.string.save_fail end
  end
  local snapshot = EditorUtil.adapter().snapshot()
  local ok, err = mount(sora, snapshot)
  if not ok then return false, tostring(err) end
  this.setSharedData(preference, sora)
  return true
end

function M.addMenu(menu, addItem, actions)
  local sora = not mLuaEditor.caretOffset
  local title = res.string._switch .. " · " .. (sora and "Sora 0.24.7" or "LuaEditor")
  addItem(menu, title, function()
    local source = mLuaEditor
    luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")(activity)
      .setTitle(title)
      .setMessage(res.string.editor_switch_notice)
      .setNegativeButton(android.R.string.cancel, nil)
      .setPositiveButton(android.R.string.ok, function()
        if source ~= mLuaEditor then return end
        local ok, reason = M.changeEditor(sora)
        if ok then
          activity.invalidateOptionsMenu()
          actions.snack(sora and "Sora 0.24.7" or "LuaEditor")
        else
          actions.snack(reason)
        end
      end)
      .show()
    return true
  end)
end

return M
