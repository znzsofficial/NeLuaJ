local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local ScrollView = bindClass "android.widget.ScrollView"
local Typeface = bindClass "android.graphics.Typeface"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"
local Button = bindClass "com.google.android.material.button.MaterialButton"
return {
  ScrollView, layout_width = "match", layout_height = "match", fillViewport = true,
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "20dp",
    { TextView, text = res.string.transfer_title, textSize = "24sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap" },
    { TextView, text = res.string.transfer_description, textSize = "16sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
    { Button, id = "open", text = res.string.open_action, minHeight = "48dp",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "20dp" },
    { Button, id = "export", text = res.string.export_action, minHeight = "48dp", enabled = false,
      styleAttr = "?attr/materialButtonOutlinedStyle",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
    { Button, id = "sample", text = res.string.sample_action, minHeight = "48dp",
      styleAttr = "?attr/borderlessButtonStyle",
      layout_width = "wrap", layout_height = "wrap", layout_marginTop = "8dp" },
    { TextView, id = "status", text = res.string.no_document, accessibilityLiveRegion = 1,
      textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "12dp" },
    { LinearLayout, id = "previewPanel", orientation = "vertical", visibility = "gone",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "24dp",
      { TextView, text = res.string.preview_title, textSize = "20sp", textColor = "?attr/colorOnSurface",
        layout_width = "match", layout_height = "wrap" },
      { TextView, id = "summary", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
        layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp" },
      { TextView, id = "preview", typeface = Typeface.MONOSPACE, textSize = "14sp",
        maxLines = 12, ellipsize = "end", padding = "12dp",
        textColor = "?attr/colorOnSurface", BackgroundColor = "?attr/colorSurfaceContainerLow",
        layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
    },
  },
}
