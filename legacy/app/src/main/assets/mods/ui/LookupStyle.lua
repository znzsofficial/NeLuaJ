--- Native controls for the API and resource lookup pages.
local UI = require "mods.ui.Components"
local Card = luajava.bindClass "com.google.android.material.card.MaterialCardView"
local Button = luajava.bindClass "com.google.android.material.button.MaterialButton"
local Dialog = luajava.bindClass "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local Edit = luajava.bindClass "androidx.appcompat.widget.AppCompatEditText"
local Image = luajava.bindClass "androidx.appcompat.widget.AppCompatImageView"
local Linear = luajava.bindClass "android.widget.LinearLayout"

local M = {}

function M.search(id)
  local colors, S = this.themeUtil, res.string
  local muted = colors.getColorOnSurfaceVariant()
  return { Card, layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp",
    radius = "16dp", cardElevation = 0, strokeWidth = 0, CardBackgroundColor = colors.getColorSurfaceContainer(),
    { Linear, orientation = "horizontal", gravity = "center_vertical", layout_width = "match", layout_height = "wrap",
      paddingStart = "16dp", paddingEnd = "4dp",
      { Image, src = res.drawable("search", muted), layout_width = "20dp", layout_height = "20dp",
        importantForAccessibility = 2 },
      { Edit, id = id, hint = S.search_hint, textSize = "14sp", textColor = colors.getColorOnSurface(),
        hintTextColor = muted, backgroundColor = 0, singleLine = true, inputType = "textNoSuggestions",
        imeOptions = "actionDone|flagNoFullscreen", minHeight = "56dp", paddingStart = "12dp", paddingEnd = "8dp",
        layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
      UI.iconButton { id = "clearQuery", icon = res.drawable("close"), description = S.clear,
        props = { iconTint = muted, minWidth = "48dp", minHeight = "48dp", visibility = "gone" } },
    },
  }
end

function M.bindSearch(edit, clear, changed)
  clear.onClick = function()
    if clear.hasFocus() then edit.requestFocus() end
    edit.setText("")
  end
  edit.addTextChangedListener { afterTextChanged = function(text)
    clear.setVisibility(text.length() == 0 and 8 or 0)
    changed()
  end }
end

function M.filter(id, text, props)
  local layout = UI.button { id = id, text = text, variant = "outlined",
    props = { radius = "16dp", insetTop = 0, insetBottom = 0, singleLine = false,
      gravity = "start|center_vertical", textAlignment = "gravity",
      paddingStart = "16dp", paddingEnd = "12dp", paddingTop = "8dp", paddingBottom = "8dp",
      icon = res.drawable("s_down"), iconGravity = Button.ICON_GRAVITY_END },
  }
  for key, value in pairs(props or {}) do layout[key] = value end
  return layout
end

function M.choose(title, labels, selected, changed)
  Dialog(activity).setTitle(title)
    .setSingleChoiceItems(labels, selected - 1, function(dialog, which)
      dialog.dismiss()
      if which + 1 ~= selected then changed(which + 1) end
    end).setNegativeButton(android.R.string.cancel, nil).show()
end

return M
