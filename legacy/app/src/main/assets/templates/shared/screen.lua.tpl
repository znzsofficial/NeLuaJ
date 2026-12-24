-- This helper ships with the generated application; it has no IDE dependencies.
local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local CompatToolbar = bindClass "androidx.appcompat.widget.Toolbar"
local MaterialToolbar = bindClass "com.google.android.material.appbar.MaterialToolbar"
local AppCompatAttr = bindClass "androidx.appcompat.R$attr"
local MaterialAttr = bindClass "com.google.android.material.R$attr"
local TypedValue = bindClass "android.util.TypedValue"

local M = {}
local shellToolbars = setmetatable({}, { __mode = "k" })
local toolbarInstalled = false

-- Read the theme LuaActivity already applied. Resolve it for each page, since
-- the theme may have changed since this module was loaded.
local function readTheme()
  local theme = activity.getTheme()
  local value = TypedValue()
  local function enabled(attribute)
    return theme.resolveAttribute(attribute, value, true)
      and value.type == TypedValue.TYPE_INT_BOOLEAN and value.data ~= 0
  end
  local m3 = enabled(MaterialAttr.isMaterial3Theme)
  local material = m3 or enabled(MaterialAttr.isMaterialTheme)
  return {
    text = material and "?attr/colorOnSurface" or "?android:attr/textColorPrimary",
    secondary = m3 and "?attr/colorOnSurfaceVariant" or "?android:attr/textColorSecondary",
  }, material, enabled(AppCompatAttr.windowActionBar)
end

function M.colors()
  local colors = readTheme()
  return colors
end

function M.wrap(content, showToolbar)
  local colors, material, hasSystemActionBar = readTheme()
  local hasToolbar = not hasSystemActionBar and showToolbar ~= false
  local layout = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "match",
    BackgroundColor = material and "?attr/colorSurface" or nil,
  }
  if hasToolbar then
    layout[#layout + 1] = {
      material and MaterialToolbar or CompatToolbar,
      layout_width = "match",
      layout_height = "?attr/actionBarSize",
      titleTextColor = colors.text,
    }
  end
  layout[#layout + 1] = content
  shellToolbars[layout] = hasToolbar
  return layout
end

function M.show(layout, title, showToolbar)
  if type(layout) == "string" then layout = require(layout) end
  if shellToolbars[layout] == nil then
    layout = M.wrap(layout, showToolbar)
  else
    -- Older templates already wrap their layout and can supply a resource title.
    title = title or res.string.app_title
  end
  title = title or activity.getTitle()
  local views = {}
  local root = loadlayout(layout, views)
  -- The shell's first child belongs to us; IDs in views belong to the page.
  local toolbar = shellToolbars[layout] and root.getChildAt(0) or nil
  -- Unregister our toolbar before its view is detached.
  if not toolbar and toolbarInstalled then
    activity.setSupportActionBar(nil)
    toolbarInstalled = false
  end
  activity.setContentView(root)
  if toolbar then
    activity.setSupportActionBar(toolbar)
    toolbarInstalled = true
  end
  local actionBar = activity.getSupportActionBar()
  if actionBar then actionBar.setTitle(title) end
  activity.setTitle(title)
  return views, toolbar
end

return M
