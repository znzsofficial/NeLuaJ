local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local ScrollView = bindClass "android.widget.ScrollView"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"
local Button = bindClass "com.google.android.material.button.MaterialButton"
local InputLayout = bindClass "com.google.android.material.textfield.TextInputLayout"
local Input = bindClass "com.google.android.material.textfield.TextInputEditText"
local Progress = bindClass "com.google.android.material.progressindicator.LinearProgressIndicator"
local S = res.string

return {
  ScrollView, layout_width = "match", layout_height = "match", fillViewport = true,
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    padding = "20dp", focusable = true, focusableInTouchMode = true,
    { TextView, id = "sourceTitle", text = S.source_title, textSize = "22sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap" },
    { TextView, text = S.source_intro, textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "6dp" },
    { InputLayout, id = "endpointBox", hint = S.endpoint_hint,
      layout_width = "match", layout_height = "wrap", layout_marginTop = "16dp",
      { Input, id = "endpoint", layout_width = "match", layout_height = "wrap",
        minHeight = "56dp", textSize = "16sp", inputType = "textUri", singleLine = true, saveEnabled = false },
    },
    { Button, id = "load", text = S.load_action, minHeight = "48dp", textSize = "14sp",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
    { LinearLayout, orientation = "horizontal", layout_width = "match", layout_height = "wrap",
      { Button, id = "example", text = S.example_action, styleAttr = "?attr/borderlessButtonStyle",
        layout_width = "0dp", layout_weight = 1, layout_height = "wrap", minHeight = "48dp", textSize = "14sp" },
      { Button, id = "retry", text = S.retry_action, styleAttr = "?attr/borderlessButtonStyle",
        layout_width = "0dp", layout_weight = 1, layout_height = "wrap", minHeight = "48dp", textSize = "14sp",
        layout_marginStart = "8dp", visibility = "gone" },
    },
    { TextView, id = "feedTitle", text = S.example_feed, textSize = "20sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "20dp" },
    { TextView, id = "status", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp", accessibilityLiveRegion = 1 },
    { Progress, id = "progress", indeterminate = true, visibility = "gone",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
    { LinearLayout, id = "rows", orientation = "vertical", layout_width = "match",
      layout_height = "wrap", layout_marginTop = "12dp" },
  },
}
