--- 平板真分栏：head reparent 到 workspace / drawer
local GravityCompat = luajava.bindClass "androidx.core.view.GravityCompat"
local DrawerLayout = luajava.bindClass "androidx.drawerlayout.widget.DrawerLayout"
local LinearLayoutCls = luajava.bindClass "android.widget.LinearLayout"
local Minimap = require "mods.editor.EditorMinimap"

local VISIBLE = 0
local INVISIBLE = 4
local GONE = 8
local MATCH_PARENT = -1
local FrameLayoutParams = luajava.bindClass "android.widget.FrameLayout$LayoutParams"

local TABLET_DRAWER_MIN_DP = 264
local PHONE_DRAWER_DP = 280
local TABLET_DRAWER_MAX_DP = 360
local TABLET_MINIMAP_DP = 72
local PHONE_MINIMAP_DP = 52
local TABLET_CODE_DP = 480
local PHONE_CODE_DP = 320

local lastTabletEnabled = nil
local drawerToggle
local observedDrawer, layoutListener
local pendingApply = false
local lastAppliedWidth = nil
local stackedSearch

local function isSharedTruthy(value)
  return value == true or value == "true" or value == 1
end

local function isTabletModePreferred()
  return isSharedTruthy(this.getSharedData("tablet_mode", false))
end

local function screenWidthDp()
  local density = this.getResources().getDisplayMetrics().density
  local widths = {}
  local function add(px)
    if tonumber(px) and px > 0 then widths[#widths + 1] = px / density end
  end
  -- DrawerLayout spans the available content, unlike the editor workspace whose
  -- size may change when the side column is attached. Never use physical display width.
  pcall(function() add(drawer.getWidth()) end)
  pcall(function()
    local metrics = activity.getWindowManager().getCurrentWindowMetrics()
    local bounds = metrics.getBounds()
    local Type = luajava.bindClass "android.view.WindowInsets$Type"
    local insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(Type.systemBars() + Type.displayCutout())
    add(bounds.width() - insets.left - insets.right)
  end)
  -- Pre-30 / pre-layout fallback is activity configuration, which follows split
  -- screen. Taking the minimum also avoids stale measured width during shrinking.
  pcall(function()
    local width = this.getResources().getConfiguration().screenWidthDp
    if width > 0 then widths[#widths + 1] = width end
  end)
  if #widths == 0 then return 360 end
  local smallest = widths[1]
  for i = 2, #widths do smallest = math.min(smallest, widths[i]) end
  return smallest
end

local function isLargeScreen()
  return screenWidthDp() >= 600
end

local function isTabletModeOn(width)
  return isTabletModePreferred() and (width or screenWidthDp()) >= TABLET_DRAWER_MIN_DP + TABLET_CODE_DP
end

local function tabletDrawerWidthDp(width)
  local preferred = math.max(TABLET_DRAWER_MIN_DP, math.floor(width * 0.31 + 0.5))
  return math.min(preferred, TABLET_DRAWER_MAX_DP, math.floor(width - TABLET_CODE_DP))
end

local function setViewWidth(view, px)
  if not view then return end
  local lp = view.getLayoutParams()
  lp.width = px
  view.setLayoutParams(lp)
end

local function fitSearchRows(width)
  if not search_query_row then return end
  local stack = width < 320
  if stackedSearch == stack then return end
  stackedSearch = stack
  for _, pair in ipairs({ { search_query_row, search_query_entry }, { search_replace_row, mReplaceEdit } }) do
    local row, field = pair[1], pair[2]
    local lp = field.getLayoutParams()
    lp.width = stack and MATCH_PARENT or 0
    lp.weight = stack and 0 or 1
    row.setOrientation(stack and LinearLayoutCls.VERTICAL or LinearLayoutCls.HORIZONTAL)
    field.setLayoutParams(lp)
  end
end

local function attachFilePane(pinned, width)
  if not head or not file_drawer_host or not workspace then return end
  local target = pinned and workspace or file_drawer_host
  local parent = head.getParent()

  -- DrawerLayout may still be settling open/closed during a resize. Its direct
  -- drawer child keeps DrawerLayout.LayoutParams for the whole animation.
  if parent ~= target then drawer.closeDrawer(file_drawer_host, false) end
  if parent ~= target then
    if parent then parent.removeView(head) end
    if pinned then
      workspace.addView(head, 0, LinearLayoutCls.LayoutParams(width, MATCH_PARENT, 0))
    else
      file_drawer_host.addView(head, 0, FrameLayoutParams(MATCH_PARENT, MATCH_PARENT))
    end
  end
  setViewWidth(target == workspace and head or file_drawer_host, width)
  if side_divider then side_divider.setVisibility(pinned and VISIBLE or GONE) end
  drawer.setDrawerLockMode(pinned and DrawerLayout.LOCK_MODE_LOCKED_CLOSED or DrawerLayout.LOCK_MODE_UNLOCKED,
    GravityCompat.START)
  drawer.setScrimColor(pinned and 0 or 0x99000000)
end

local _M = {}

function _M.setDrawerToggle(toggle)
  drawerToggle = toggle
end

function _M.isTabletMode()
  return isTabletModeOn()
end

function _M.isTabletModePreferred()
  return isTabletModePreferred()
end

function _M.isLargeScreen()
  return isLargeScreen()
end

function _M.syncEditorEmptyState()
  Minimap.syncVisibility()
  if not editor_empty_state then return end
  local EditorUtil = package.loaded["mods.utils.EditorUtil"]
  local shown = EditorUtil and EditorUtil.currentFile and EditorUtil.currentFile() or ""
  if shown == "" then
    editor_empty_state.setVisibility(VISIBLE)
    editor_empty_state.bringToFront()
    local tablet = isTabletModeOn()
    if editor_empty_hint then
      local hint = tablet and res.string.no_file_hint_side or res.string.no_file_hint
      if hint then editor_empty_hint.setText(hint) end
    end
    if open_drawer_btn then
      -- 平板文件列表已经常驻，不再放一个点了没反应的按钮
      open_drawer_btn.setVisibility(tablet and GONE or VISIBLE)
    end
  else
    editor_empty_state.setVisibility(GONE)
  end
end

function _M.apply()
  if not drawer or not head then return end
  -- One listener per live root, with a coalesced post after layout. Reapplying
  -- unchanged widths would otherwise make requestLayout feed back indefinitely.
  if observedDrawer ~= drawer then
    if observedDrawer and layoutListener then
      pcall(function() observedDrawer.removeOnLayoutChangeListener(layoutListener) end)
    end
    observedDrawer = drawer
    local root = drawer
    layoutListener = luajava.createProxy("android.view.View$OnLayoutChangeListener", {
      onLayoutChange = function()
        if drawer ~= root or pendingApply then return end
        if math.abs(screenWidthDp() - (lastAppliedWidth or 0)) < 0.5 then return end
        pendingApply = true
        root.post(function()
          pendingApply = false
          if drawer ~= root then return end
          local alive = true
          pcall(function() alive = not activity.isFinishing() and not activity.isDestroyed() end)
          if alive then _M.apply() end
        end)
      end,
    })
    root.addOnLayoutChangeListener(layoutListener)
  end
  local width = screenWidthDp()
  local enabled = isTabletModeOn(width)
  local changed = lastTabletEnabled ~= enabled
  local drawerDp = enabled and tabletDrawerWidthDp(width)
    or math.max(1, math.min(PHONE_DRAWER_DP, math.floor(width - 56)))
  local drawerW = math.floor(this.dpToPx(drawerDp) + 0.5)
  local minimapDp = enabled and TABLET_MINIMAP_DP or PHONE_MINIMAP_DP
  local editorDp = width - (enabled and drawerDp or 0)
  local fontScale = math.max(1, tonumber(this.getResources().getConfiguration().fontScale) or 1)
  local readableCodeDp = (enabled and TABLET_CODE_DP or PHONE_CODE_DP) * fontScale
  local minimapFits = editorDp - minimapDp - 1 >= readableCodeDp

  attachFilePane(enabled, drawerW)

  setViewWidth(mCodeMinimap, math.floor(this.dpToPx(minimapDp) + 0.5))
  Minimap.setSpaceAvailable(minimapFits)
  fitSearchRows(width)

  pcall(function()
    if drawerToggle then
      drawerToggle.setDrawerIndicatorEnabled(not enabled)
      drawerToggle.syncState()
    end
    activity.getSupportActionBar().setDisplayHomeAsUpEnabled(not enabled)
  end)

  pcall(function()
    if head then
      head.setVisibility(VISIBLE)
      head.requestLayout()
      head.invalidate()
    end
    if mRecycler then mRecycler.requestLayout() end
    if swipeRefresh then swipeRefresh.requestLayout() end
    if workspace then workspace.requestLayout() end
    drawer.requestLayout()
  end)

  lastTabletEnabled = enabled
  lastAppliedWidth = width
  local files = MainActivity and MainActivity.RecyclerView
  if files and files.setWidePane then files.setWidePane(enabled, drawerDp) end
  _M.syncEditorEmptyState()
  if changed then pcall(function() activity.invalidateOptionsMenu() end) end
end

return _M
