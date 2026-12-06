local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local TextView = bindClass "android.widget.TextView"
local ScrollView = bindClass "android.widget.ScrollView"

return {
  ScrollView,
  layout_width = "match", layout_height = "match", fillViewport = true,
  {
    LinearLayout,
    orientation = "vertical", layout_width = "match", layout_height = "wrap",
    padding = "20dp",
    { TextView, text = res.string.blank_message, textSize = "16sp", textColor = "?android:attr/textColorSecondary",
      layout_width = "match", layout_height = "wrap" },
  },
}
