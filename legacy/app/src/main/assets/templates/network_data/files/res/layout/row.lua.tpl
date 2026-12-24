local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local Divider = bindClass "android.view.View"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", paddingBottom = "12dp",
  { Divider, layout_width = "match", layout_height = "1dp", backgroundColor = "?attr/colorOutlineVariant" },
  { TextView, id = "title", textSize = "16sp", textStyle = "bold", textColor = "?attr/colorOnSurface",
    layout_width = "match", layout_height = "wrap", layout_marginTop = "12dp" },
  { TextView, id = "summary", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
    layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp" },
}
