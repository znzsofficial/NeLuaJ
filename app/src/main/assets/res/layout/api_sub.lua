local Linear = luajava.bindClass "android.widget.LinearLayout"
local Horizontal = luajava.bindClass "android.widget.HorizontalScrollView"
local List = luajava.bindClass "android.widget.ListView"
local Spinner = luajava.bindClass "androidx.appcompat.widget.AppCompatSpinner"
local Text = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local UI = require "mods.ui.Components"
local S = res.string

local function category(id, label)
  return UI.choiceChip { id = id, text = label, props = { layout_marginEnd = "8dp" } }
end

local function spinner(id, description)
  return { Spinner, id = id, contentDescription = description, visibility = "gone",
    layout_width = "match", layout_height = "wrap", minHeight = "48dp" }
end

return { Linear, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = "?attr/colorSurface",
  { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp",
    { Text, id = "packageLabel", textSize = "13sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", paddingBottom = "4dp", textIsSelectable = true },
    UI.textField { id = "ed", hint = S.search_hint },
  },
  { Horizontal, layout_width = "match", layout_height = "wrap", horizontalScrollBarEnabled = false,
    { Linear, layout_width = "wrap", layout_height = "wrap", gravity = "center_vertical",
      paddingStart = "16dp", paddingEnd = "8dp",
      category("aa", S.api_inheritance), category("bb", S.api_constructors),
      category("cc", S.method), category("dd", S.api_events), category("ee", S.api_fields),
      category("ff", S.api_setters), category("gg", S.api_getters), category("hh", S.resource_browser),
    },
  },
  { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp",
    spinner("spc", S.api_method_filter), spinner("sph", S.resource_type),
    { Text, id = "status", layout_width = "match", layout_height = "wrap", textSize = "14sp",
      textColor = "?attr/colorOnSurfaceVariant", paddingBottom = "4dp", accessibilityLiveRegion = 1 },
  },
  { List, id = "li", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    fastScrollEnabled = true, dividerHeight = 0, paddingBottom = "8dp", clipToPadding = false },
}
