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
    Lookup.search("searchEdit"),
    { Linear, id = "filters", orientation = "horizontal", layout_width = "match", layout_height = "wrap",
      gravity = "center_vertical",
      Lookup.filter("source", S.resource_source),
      Lookup.filter("kind", S.resource_type),
    },
    { Text, id = "status", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp", paddingBottom = "4dp",
      accessibilityLiveRegion = 1 },
    UI.button { id = "retry", text = S.retry, variant = "text", props = { visibility = "gone" } },
  },
  { List, id = "resourceList", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    fastScrollEnabled = true, dividerHeight = 0, paddingBottom = "8dp", clipToPadding = false },
}
