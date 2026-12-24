import "android.widget.LinearLayout"
import "android.widget.FrameLayout"
import "android.widget.ListView"
import "androidx.appcompat.widget.AppCompatTextView"
import "com.google.android.material.progressindicator.CircularProgressIndicator"
local UI = require "mods.ui.Components"
local S = res.string

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = "?attr/colorSurface",
  {
    LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "16dp",
    { AppCompatTextView, id = "source", textSize = "16sp", textColor = "?attr/colorOnSurface",
      layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "middle" },
    { AppCompatTextView, text = S.analysis_import_candidates, textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp" },
  },
  {
    FrameLayout, layout_width = "match", layout_height = "0dp", layout_weight = 1,
    { LinearLayout, id = "loading", orientation = "vertical", gravity = "center",
      layout_width = "match", layout_height = "match", padding = "20dp",
      { CircularProgressIndicator, id = "progress", indeterminate = true, trackCornerRadius = "2dp" },
      { AppCompatTextView, id = "status", textSize = "16sp", text = S.analysis_import_loading,
        gravity = "center", accessibilityLiveRegion = 1, layout_marginTop = "8dp" },
      UI.button { id = "retry", text = S.retry, variant = "text", props = { visibility = "gone" } },
    },
    { ListView, id = "results", layout_width = "match", layout_height = "match",
      choiceMode = ListView.CHOICE_MODE_MULTIPLE, visibility = "gone" },
  },
  UI.button { id = "copySelected", props = { layout_width = "match", layout_marginStart = "16dp",
    layout_marginEnd = "16dp", layout_marginBottom = "8dp", visibility = "gone" } },
}
