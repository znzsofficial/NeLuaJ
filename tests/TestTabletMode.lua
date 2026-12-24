-- Exercise the real reparenting/state module against activity-window doubles.
local assets = ASSETS or "legacy/app/src/main/assets/"
local width, configWidth, metricsWidth, saved = 1000, 1000, 1000, true
local metricsAvailable = true
local fontScale = 1
local writes, menuChanges, pending = 0, 0, {}
local upVisible, minimapFits
local paneWidth, panePinned
MainActivity = { RecyclerView = { setWidePane = function(pinned, widthDp)
  panePinned, paneWidth = pinned, widthDp
end } }
local function view()
  local v = { lp = {}, visibility = 0 }
  v.getLayoutParams = function() return v.lp end
  v.setLayoutParams = function(lp) v.lp = lp end
  v.setVisibility = function(value) v.visibility = value end
  v.getParent = function() return v.parent end
  v.addView = function(child, _, lp) child.parent = v; child.lp = lp or {} end
  v.removeView = function(child) child.parent = nil end
  v.post = function(fn) pending[#pending + 1] = fn end
  v.requestLayout = function() end
  v.invalidate = function() end
  v.bringToFront = function() end
  v.setText = function(text) v.text = text end
  v.setOrientation = function(value) v.orientation = value end
  return v
end
drawer, file_drawer_host, head, workspace = view(), view(), view(), view()
file_drawer_host.parent = drawer
head.parent = file_drawer_host
drawer.getWidth = function() return width end
drawer.setDrawerLockMode = function(mode) drawer.lock = mode end
drawer.setScrimColor = function(color) drawer.scrim = color end
drawer.closeDrawer = function(panel, animate)
  assert(panel == file_drawer_host and panel.parent == drawer and animate == false,
    "resize closes the native drawer without starting a new animation")
end
drawer.removeView = function() error("DrawerLayout must keep its direct child while moving the file pane") end
drawer.addOnLayoutChangeListener = function(listener) drawer.listener = listener end
drawer.removeOnLayoutChangeListener = function() end
editor_empty_state, editor_empty_hint, open_drawer_btn = view(), view(), view()
side_divider, mCodeMinimap = view(), view()
search_query_row, search_query_entry, search_replace_row, mReplaceEdit = view(), view(), view(), view()
this = {
  getSharedData = function() return saved end,
  setSharedData = function() writes = writes + 1 end,
  dpToPx = function(n) return n end,
  getResources = function() return {
    getDisplayMetrics = function() return { widthPixels = 2000, density = 1 } end,
    getConfiguration = function() return { screenWidthDp = configWidth, fontScale = fontScale } end,
  } end,
}
activity = {
  getWindowManager = function() return { getCurrentWindowMetrics = function()
    assert(metricsAvailable, "pre-30 host has no current window metrics")
    return {
      getBounds = function() return { width = function() return metricsWidth end } end,
      getWindowInsets = function() return { getInsetsIgnoringVisibility = function() return {left=0,right=0} end } end,
    }
  end } end,
  invalidateOptionsMenu = function() menuChanges = menuChanges + 1 end,
  getSupportActionBar = function() return { setDisplayHomeAsUpEnabled = function(value) upVisible = value end } end,
  isFinishing = function() return false end,
  isDestroyed = function() return false end,
}
res = { string = { no_file_hint_side = "side", no_file_hint = "drawer" } }
luajava = {
  bindClass = function(name)
    if name == "android.widget.FrameLayout$LayoutParams" then
      return function(w, h) return {width=w,height=h} end
    end
    return {
      START = 3, LOCK_MODE_LOCKED_CLOSED = 1, LOCK_MODE_UNLOCKED = 0,
      HORIZONTAL = 0, VERTICAL = 1,
      systemBars = function() return 1 end, displayCutout = function() return 2 end,
      LayoutParams = function(w, h) return {width=w,height=h} end,
    }
  end,
  createProxy = function(_, listener) return listener end,
}
local function flush()
  local jobs = pending; pending = {}
  for _, fn in ipairs(jobs) do fn() end
end
package.loaded["mods.utils.EditorUtil"] = { currentFile = function() return "" end }
package.loaded["mods.editor.EditorMinimap"] = {
  syncVisibility = function() end,
  setSpaceAvailable = function(value) minimapFits = value end,
}
local mode = assert(loadfile(assets .. "activities/main/TabletMode.lua"))()
mode.apply()
assert(head.parent == workspace and mode.isTabletMode())
assert(panePinned and paneWidth == 310)
assert(mode.isTabletModePreferred() and open_drawer_btn.visibility == 8)
assert(editor_empty_hint.text == "side" and drawer.lock == 1 and not upVisible and minimapFits)
assert(search_query_row.orientation == 0 and search_query_entry.lp.weight == 1)
flush()
-- A shrinking task must not trust its stale measured or physical display size.
metricsWidth, configWidth = 420, 420
mode.apply()
assert(head.parent == file_drawer_host and file_drawer_host.parent == drawer and not mode.isTabletMode())
assert(saved and mode.isTabletModePreferred() and writes == 0)
assert(drawer.lock == 0 and drawer.scrim ~= 0 and upVisible and minimapFits)
assert(open_drawer_btn.visibility == 0 and editor_empty_hint.text == "drawer")
fontScale = 1.2
mode.apply(); assert(not minimapFits and saved, "larger text leaves the full narrow editor width available")
fontScale = 1
-- Layout listener restores the column after expansion, without an activity restart.
width, configWidth, metricsWidth = 900, 900, 900
drawer.listener.onLayoutChange()
drawer.listener.onLayoutChange()
assert(#pending == 1, "resize posts must coalesce")
flush()
assert(head.parent == workspace and mode.isTabletMode())
assert(open_drawer_btn.visibility == 8 and writes == 0)
flush()
drawer.listener.onLayoutChange()
assert(#pending == 0, "unchanged width caused a layout feedback loop")
-- The sidebar and minimap are tied to the code width left on screen.
width, configWidth, metricsWidth = 743, 743, 743
mode.apply(); assert(not mode.isTabletMode() and minimapFits)
width, configWidth, metricsWidth = 744, 744, 744
mode.apply(); assert(mode.isTabletMode() and head.lp.width == 264 and not minimapFits)
width, configWidth, metricsWidth = 815, 815, 815
mode.apply(); assert(mode.isTabletMode() and not minimapFits)
width, configWidth, metricsWidth = 816, 816, 816
mode.apply(); assert(mode.isTabletMode() and minimapFits and mCodeMinimap.lp.width == 72)
saved = false
mode.apply(); assert(head.parent == file_drawer_host and not mode.isTabletMode())
package.loaded["mods.utils.EditorUtil"].currentFile = function() return "/main.lua" end
mode.syncEditorEmptyState(); assert(editor_empty_state.visibility == 8)
flush()
width, configWidth, metricsWidth = 800, 800, 800
drawer.listener.onLayoutChange()
activity.isDestroyed = function() return true end
local before = menuChanges
flush(); assert(menuChanges == before)
-- Before measurement on pre-30, configuration is sufficient; physical display
-- width remains 2000px and must never force the expanded layout.
metricsAvailable, width, configWidth, saved = false, 0, 360, true
assert(not mode.isTabletMode())
configWidth = 900
assert(mode.isTabletMode())
width, configWidth = 240, 240
mode.apply()
assert(head.parent == file_drawer_host and file_drawer_host.lp.width == 184 and not minimapFits,
  "compact chrome must fit the available window without replacing the native drawer")
assert(not panePinned and paneWidth == 184, "the file browser gets the actual pane width even without a pinned-mode change")
assert(search_query_row.orientation == 1 and search_replace_row.orientation == 1)
assert(search_query_entry.lp.width == -1 and mReplaceEdit.lp.width == -1, "narrow search fields keep the full width")

do
  local file, wrap = "/main.lua", false
  package.loaded["mods.editor.EditorSession"] = { current = function() return file end }
  bindClass = function(name)
    if name == "android.graphics.Color" then return { argb = function(alpha) return alpha end } end
    if name == "android.view.View" then return { VISIBLE = 0, GONE = 8 } end
    return { MinimapConfig = function() return {} end, ScaleListener = function(listener) return listener end }
  end
  this.getSharedData = function(key, fallback)
    if key == "editor_word_wrap" then return wrap end
    return fallback
  end
  mLuaEditor, mCodeMinimap = view(), view()
  local margin, config = 0, nil
  mLuaEditor.lp.getMarginEnd = function() return margin end
  mLuaEditor.lp.setMarginEnd = function(value) margin = value end
  mCodeMinimap.lp.width = 52
  mCodeMinimap.configure = function(value) config = value end
  for _, method in ipairs({ "setScale", "setScaleListener",
      "scheduleCodeRefresh", "syncVisibleRangeFromEditor" }) do
    mCodeMinimap[method] = function() end
  end
  local oldEditor, viewport, binding, changes = mLuaEditor, {}, nil, 0
  mCodeMinimap.attachToEditor = function(editor)
    assert(editor == oldEditor)
    binding, changes = editor, changes + 1
  end
  mCodeMinimap.attachViewport = function(adapter)
    assert(adapter == viewport)
    binding, changes = adapter, changes + 1
  end
  mCodeMinimap.detachEditor = function() binding = nil end

  local minimap = assert(loadfile(assets .. "mods/editor/EditorMinimap.lua"))()
  minimap.setSpaceAvailable(true)
  assert(margin == 0 and config.backgroundColor == 0, "default viewport keeps the transparent overlay")
  wrap = true
  minimap.refresh()
  assert(margin == 52, "wrapped text must stay outside the interactive area")
  mCodeMinimap.lp.width = 72
  minimap.setSpaceAvailable(true)
  assert(margin == 72, "resizing updates the inset without detaching the minimap")
  assert(binding == oldEditor and changes == 1)
  mLuaEditor = view()
  mLuaEditor.lp = oldEditor.lp
  mLuaEditor.minimapViewport = function() return viewport end
  minimap.syncVisibility()
  minimap.refresh()
  assert(binding == viewport and changes == 2, "a different editor supplies its own viewport once")
  mLuaEditor = oldEditor
  minimap.syncVisibility()
  assert(binding == oldEditor and changes == 3, "switching back restores the native binding")
  file = nil
  minimap.syncVisibility()
  assert(not binding and margin == 0 and mCodeMinimap.visibility == 8, "closing the file removes the minimap and its inset")
end
print("ALL-PASS")
