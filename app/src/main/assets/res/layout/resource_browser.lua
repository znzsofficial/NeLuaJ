local Linear = luajava.bindClass "android.widget.LinearLayout"
local List = luajava.bindClass "android.widget.ListView"
local Text = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local UI = require "mods.ui.Components"
local S = res.string

return { Linear, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = "?attr/colorSurface",
  { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp",
    UI.textField { id = "searchEdit", hint = S.search_hint },
    { Linear, layout_width = "match", layout_height = "wrap", gravity = "center_vertical",
      UI.button { id = "source", text = S.resource_source, variant = "tonal",
        props = { layout_width = "0dp", layout_weight = 1, layout_marginEnd = "8dp", maxLines = 2 } },
      UI.button { id = "kind", text = S.resource_type, variant = "tonal",
        props = { layout_width = "0dp", layout_weight = 1, maxLines = 2 } },
    },
    { Text, id = "status", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", paddingBottom = "4dp", accessibilityLiveRegion = 1 },
    UI.button { id = "retry", text = S.retry, variant = "text", props = { visibility = "gone" } },
  },
  { List, id = "resourceList", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    fastScrollEnabled = true, dividerHeight = 0, paddingBottom = "8dp", clipToPadding = false },
}
