import "android.widget.LinearLayout"
import "android.widget.FrameLayout"
import "android.widget.ListView"
import "androidx.appcompat.widget.AppCompatTextView"
import "com.google.android.material.progressindicator.CircularProgressIndicator"

return {
  FrameLayout, layout_width = "match", layout_height = "match",
  {
    LinearLayout, id = "loading", orientation = "vertical", gravity = "center",
    layout_width = "match", layout_height = "match", padding = "20dp",
    {
      CircularProgressIndicator, id = "progress", indeterminate = true, trackCornerRadius = "2dp",
    },
    {
      AppCompatTextView, id = "status", textSize = "16sp", text = res.string.analysis_import_loading,
      gravity = "center", accessibilityLiveRegion = 1,
    },
  },
  {
    ListView, id = "results", layout_width = "match", layout_height = "match",
    choiceMode = ListView.CHOICE_MODE_MULTIPLE, visibility = "gone",
  },
}
