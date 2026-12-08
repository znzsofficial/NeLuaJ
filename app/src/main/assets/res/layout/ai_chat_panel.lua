local UI = require("mods.ui.Components")
local ColorStateList = bindClass "android.content.res.ColorStateList"
local MaterialTextView = bindClass "com.google.android.material.textview.MaterialTextView"
local MaterialCardView = bindClass "com.google.android.material.card.MaterialCardView"
local MaterialDivider = bindClass "com.google.android.material.divider.MaterialDivider"
local LinearLayout = bindClass "android.widget.LinearLayout"
local RecyclerView = bindClass "androidx.recyclerview.widget.RecyclerView"
local EditText = bindClass "android.widget.EditText"
local FrameLayout = bindClass "android.widget.FrameLayout"
local ProgressBar = bindClass "android.widget.ProgressBar"
local ImageView = bindClass "androidx.appcompat.widget.AppCompatImageView"

local colors, S = this.themeUtil, res.string
local primary, ink, muted = colors.primary.main, colors.surface.on, colors.surface.onVariant
local GONE = 8

local function iconButton(id, icon, description, variant, props)
  props = props or {}
  props.minWidth, props.minHeight = "48dp", "48dp"
  return UI.iconButton { id = id, icon = res.drawable(icon), description = description, variant = variant, props = props }
end

local function chevron(size)
  return { ImageView, src = res.drawable("s_down", muted), layout_width = size, layout_height = size,
    layout_marginStart = "8dp", importantForAccessibility = 2 }
end

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = colors.surface.main,
  {
    LinearLayout, orientation = "horizontal", gravity = "center_vertical",
    layout_width = "match", layout_height = "wrap", padding = "8dp",
    iconButton("btnClose", "s_down", S.ai_close),
    {
      LinearLayout, id = "sessionHeader", orientation = "horizontal", gravity = "center_vertical",
      layout_width = "0dp", layout_weight = 1, layout_height = "wrap", minHeight = "48dp",
      layout_marginStart = "8dp", layout_marginEnd = "8dp", clickable = true, focusable = true,
      {
        LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
        layout_height = "wrap", importantForAccessibility = 4,
        { MaterialTextView, id = "aiTitle", text = S.ai_chat, textSize = "17sp", textStyle = "bold",
          textColor = ink, layout_width = "match", layout_height = "wrap", maxLines = 1, ellipsize = "end" },
        { MaterialTextView, id = "aiProject", text = S.ai_project_unknown, textSize = "12sp", textColor = muted,
          layout_width = "match", layout_height = "wrap", maxLines = 1, ellipsize = "end" },
      },
      chevron("18dp"),
    },
    iconButton("btnCommands", "ic_command", S.ai_cd_commands),
  },
  { MaterialDivider, dividerColor = colors.outline.variant },
  {
    MaterialCardView, id = "planStrip", visibility = GONE, radius = "12dp", cardElevation = 0, strokeWidth = 0,
    cardBackgroundColor = colors.surface.container, clickable = true, focusable = true,
    layout_width = "match", layout_height = "wrap", layout_marginStart = "12dp", layout_marginEnd = "12dp",
    layout_marginTop = "6dp",
    {
      LinearLayout, orientation = "horizontal", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", minHeight = "48dp", paddingStart = "12dp", paddingEnd = "12dp",
      { MaterialTextView, id = "planLabel", textSize = "13sp", textStyle = "bold", textColor = ink },
      { MaterialTextView, id = "planProgress", textSize = "12sp", textColor = muted,
        layout_marginStart = "8dp", layout_width = "0dp", layout_weight = 1 },
      chevron("16dp"),
    },
  },
  {
    FrameLayout, layout_width = "match", layout_height = "0dp", layout_weight = 1,
    { RecyclerView, id = "msgRecycler", layout_width = "match", layout_height = "match",
      padding = "12dp", paddingBottom = "4dp", clipToPadding = false },
    iconButton("btnJumpLatest", "s_down", S.ai_jump_latest, "tonal", {
      layout_gravity = "bottom|end", layout_marginEnd = "16dp", layout_marginBottom = "12dp", visibility = GONE,
    }),
  },
  { MaterialDivider, dividerColor = colors.outline.variant },
  {
    LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "12dp", paddingEnd = "12dp", paddingTop = "4dp", paddingBottom = "8dp",
    {
      LinearLayout, id = "loadingBar", orientation = "horizontal", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", visibility = GONE, paddingTop = "4dp",
      { ProgressBar, id = "statusProgress", layout_width = "16dp", layout_height = "16dp",
        indeterminate = true, indeterminateTintList = ColorStateList.valueOf(primary),
        layout_marginEnd = "8dp", importantForAccessibility = 2 },
      { MaterialTextView, id = "loadingText", textSize = "13sp", textColor = muted,
        accessibilityLiveRegion = 1, layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
    },
    {
      LinearLayout, orientation = "horizontal", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap",
      UI.button { id = "modelChip", text = S.ai_add_model, variant = "tonal", props = {
        textSize = "12sp", maxLines = 1, ellipsize = "end", layout_width = "0dp", layout_weight = 1,
      } },
      UI.button { id = "ctxChip", variant = "tonal", props = {
        visibility = GONE, textSize = "12sp", maxLines = 1, ellipsize = "end",
        layout_width = "0dp", layout_weight = 1, layout_marginStart = "8dp",
      } },
    },
    {
      LinearLayout, orientation = "horizontal", gravity = "bottom",
      layout_width = "match", layout_height = "wrap",
      {
        MaterialCardView, radius = "16dp", cardElevation = 0, strokeWidth = 0,
        cardBackgroundColor = colors.surface.containerHigh, layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
        { EditText, id = "msgInput", layout_width = "match", layout_height = "wrap", minHeight = "48dp",
          hint = S.ai_input_hint, textSize = "14sp", textColor = ink, hintTextColor = muted, background = 0,
          padding = "12dp", paddingStart = "16dp", paddingEnd = "16dp", inputType = "textCapWords|textMultiLine" },
      },
      iconButton("btnSend", "ic_send", S.ai_cd_send, "filled", { layout_marginStart = "8dp" }),
      iconButton("btnStop", "ic_stop", S.ai_cd_stop, "tonal", {
        layout_marginStart = "8dp", visibility = GONE,
        backgroundTintList = ColorStateList.valueOf(colors.error.container),
        iconTint = ColorStateList.valueOf(colors.error.onContainer),
      }),
    },
  },
}
