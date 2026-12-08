local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local View = bindClass "android.view.View"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"
local Button = bindClass "com.google.android.material.button.MaterialButton"

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
  { View, layout_width = "match", layout_height = "1dp", backgroundColor = "?attr/colorOutlineVariant" },
  { LinearLayout, orientation = "horizontal", gravity = "center_vertical", layout_width = "match",
    layout_height = "wrap", paddingTop = "8dp", paddingBottom = "8dp",
    { LinearLayout, orientation = "vertical", layout_width = 0, layout_weight = 1, layout_height = "wrap",
      { TextView, id = "recordTitle", textSize = "16sp", textStyle = "bold", textColor = "?attr/colorOnSurface",
        layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end" },
      { TextView, id = "recordCategory", textSize = "14sp", textColor = "?attr/colorPrimary",
        layout_width = "match", layout_height = "wrap", maxLines = 1, ellipsize = "end" },
      { TextView, id = "recordNotes", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
        layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end" },
    },
    { Button, id = "edit", text = res.string.edit_action, styleAttr = "?attr/borderlessButtonStyle",
      layout_width = "wrap", layout_height = "wrap", layout_marginStart = "8dp",
      minWidth = "48dp", minHeight = "48dp" },
  },
}
