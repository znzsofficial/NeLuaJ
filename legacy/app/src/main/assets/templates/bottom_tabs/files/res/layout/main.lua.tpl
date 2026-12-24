local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local FrameLayout = bindClass "android.widget.FrameLayout"
local BottomNavigationView = bindClass "com.google.android.material.bottomnavigation.BottomNavigationView"
local NavigationRailView = bindClass "com.google.android.material.navigationrail.NavigationRailView"

local home = require "res.layout.home"
local saved = require "res.layout.saved"
local settings = require "res.layout.settings"

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
  { LinearLayout, orientation = "horizontal", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    { NavigationRailView, id = "rail", layout_width = "wrap", layout_height = "match", visibility = "gone" },
    { FrameLayout, layout_width = "0dp", layout_weight = 1, layout_height = "match", home, saved, settings },
  },
  -- Normal LuaActivity content already fits the window's system bars on this template.
  { BottomNavigationView, id = "bottomNav", layout_width = "match", layout_height = "wrap" },
}
