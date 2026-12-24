local bindClass = luajava.bindClass
local ScrollView = bindClass "android.widget.ScrollView"
local LinearLayout = bindClass "android.widget.LinearLayout"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"

return {
  ScrollView, id = "savedPage", layout_width = "match", layout_height = "match", visibility = "gone", fillViewport = true,
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "20dp",
    { TextView, text = res.string.saved_heading, textSize = "24sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap" },
    { TextView, id = "savedEmpty", text = res.string.saved_empty, textSize = "14sp",
      textColor = "?attr/colorOnSurfaceVariant", layout_width = "match", layout_height = "wrap",
      layout_marginTop = "8dp", accessibilityLiveRegion = 1 },
    { LinearLayout, id = "savedRows", orientation = "vertical", layout_width = "match", layout_height = "wrap",
      layout_marginTop = "12dp" },
  },
}
