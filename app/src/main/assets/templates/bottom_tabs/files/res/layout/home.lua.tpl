local bindClass = luajava.bindClass
local ScrollView = bindClass "android.widget.ScrollView"
local LinearLayout = bindClass "android.widget.LinearLayout"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"

return {
  ScrollView, id = "homePage", layout_width = "match", layout_height = "match", fillViewport = true,
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "20dp",
    { TextView, text = res.string.home_heading, textSize = "24sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap" },
    { TextView, text = res.string.home_description, textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "6dp" },
    { LinearLayout, id = "homeRows", orientation = "vertical", layout_width = "match", layout_height = "wrap",
      layout_marginTop = "16dp" },
  },
}
