local Linear = luajava.bindClass "android.widget.LinearLayout"
local List = luajava.bindClass "android.widget.ListView"
local Text = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local UI = require "mods.ui.Components"
local Lookup = require "mods.ui.LookupStyle"
local S = res.string

return { Linear, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = "?attr/colorSurface", focusableInTouchMode = true,
  { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp",
    Lookup.search("edit"),
    Lookup.filter("scope"),
    { Text, id = "dexName", layout_width = "match", layout_height = "wrap", visibility = "gone",
      textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant" },
    { Text, id = "status", layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp",
      paddingBottom = "4dp", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      accessibilityLiveRegion = 1 },
    UI.button { id = "retry", text = S.retry, variant = "text", props = { visibility = "gone" } },
  },
  { List, id = "clist", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    dividerHeight = 0, fastScrollEnabled = true, paddingBottom = "8dp", clipToPadding = false },
}
