local bindClass = luajava.bindClass
local ScrollView = bindClass "android.widget.ScrollView"
local LinearLayout = bindClass "android.widget.LinearLayout"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"
local Switch = bindClass "com.google.android.material.materialswitch.MaterialSwitch"

return {
  ScrollView, id = "settingsPage", layout_width = "match", layout_height = "match", visibility = "gone", fillViewport = true,
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "20dp",
    { TextView, text = res.string.settings_heading, textSize = "24sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap" },
    { Switch, id = "showNotes", text = res.string.show_notes, textSize = "16sp",
      layout_width = "match", layout_height = "wrap", minHeight = "56dp", layout_marginTop = "16dp" },
    { TextView, text = res.string.settings_description, textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap" },
  },
}
