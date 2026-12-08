local UI = require("mods.ui.Components")
local MaterialTextView = bindClass "com.google.android.material.textview.MaterialTextView"
local EditText = bindClass "androidx.appcompat.widget.AppCompatEditText"
local ImageView = bindClass "androidx.appcompat.widget.AppCompatImageView"
local MaterialCardView = bindClass "com.google.android.material.card.MaterialCardView"
local LinearLayout = bindClass "android.widget.LinearLayout"
local ScrollView = bindClass "android.widget.ScrollView"

local colors, S = this.themeUtil, res.string
local ink, muted = colors.surface.on, colors.surface.onVariant

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
  focusableInTouchMode = true, backgroundColor = colors.surface.main,
  {
    LinearLayout, orientation = "vertical", paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp",
    layout_width = "match", layout_height = "wrap",
    { MaterialTextView, id = "centerProject", textSize = "14sp", textColor = ink,
      layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end" },
    {
      LinearLayout, orientation = "horizontal", layout_width = "match", layout_height = "wrap",
      UI.button { id = "chipCurrent", variant = "tonal", props = {
        layout_width = "0dp", layout_weight = 1, layout_marginEnd = "8dp",
      } },
      UI.button { id = "chipAll", variant = "tonal", props = { layout_width = "0dp", layout_weight = 1 } },
    },
    {
      MaterialCardView, radius = "12dp", cardElevation = 0, strokeWidth = 0,
      cardBackgroundColor = colors.surface.container, layout_width = "match", layout_height = "wrap",
      layout_marginTop = "8dp", layout_marginBottom = "8dp",
      {
        LinearLayout, orientation = "horizontal", gravity = "center_vertical", paddingStart = "14dp", paddingEnd = "12dp",
        layout_width = "match", layout_height = "wrap",
        { ImageView, src = res.drawable("search", muted), importantForAccessibility = 2,
          layout_width = "20dp", layout_height = "20dp" },
        { EditText, id = "centerSearch", hint = S.ai_center_search_hint, textSize = "14sp", textColor = ink,
          hintTextColor = muted, minHeight = "48dp", singleLine = true, inputType = "text", backgroundColor = 0,
          paddingStart = "12dp", layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
      },
    },
    { MaterialTextView, id = "centerStatus", textSize = "14sp", textColor = muted, accessibilityLiveRegion = 1,
      visibility = 8, paddingTop = "8dp", paddingBottom = "4dp", layout_width = "match", layout_height = "wrap" },
    UI.button { id = "centerRetry", text = S.home_retry, variant = "tonal", props = { visibility = 8 } },
  },
  {
    ScrollView, layout_width = "match", layout_height = "0dp", layout_weight = 1, fillViewport = true,
    { LinearLayout, id = "centerList", orientation = "vertical", layout_width = "match", layout_height = "wrap",
      paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "4dp", paddingBottom = "8dp" },
  },
  UI.button { id = "btnNewConv", text = S.ai_new_conv_btn, props = { icon = res.drawable("add"),
    layout_gravity = "end", layout_marginStart = "16dp", layout_marginEnd = "16dp", layout_marginBottom = "8dp" } },
}
