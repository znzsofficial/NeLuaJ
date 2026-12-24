-- Native, presentation-only samples of the bundled screens.
local View = luajava.bindClass "android.view.View"
local Shape = luajava.bindClass "android.graphics.drawable.GradientDrawable"
local LinearLayout = luajava.bindClass "android.widget.LinearLayout"
local TextView = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local CheckBox = luajava.bindClass "androidx.appcompat.widget.AppCompatCheckBox"
local RadioButton = luajava.bindClass "com.google.android.material.radiobutton.MaterialRadioButton"
local Switch = luajava.bindClass "androidx.appcompat.widget.SwitchCompat"
local M = {}

function M.build(id)
  local colors, S = this.themeUtil, res.string
  local ink = colors.getColorOnSurface()
  local muted = colors.getColorOnSurfaceVariant()
  local primary = colors.getColorPrimary()
  local outline = colors.getColorOutlineVariant()
  local function rounded(color, border)
    local shape = Shape()
    shape.setCornerRadius(this.dpToPx(6))
    shape.setColor(color)
    if border then shape.setStroke(math.max(1, math.floor(this.dpToPx(1) + 0.5)), outline) end
    return shape
  end
  local function text(value, color)
    return { TextView, text = value, textSize = "12sp", textColor = color or ink,
      layout_width = "match", layout_height = "wrap", maxLines = 1, ellipsize = "end" }
  end
  local function field(value)
    local label = text(value, muted)
    label.background = rounded(0, true)
    label.paddingStart, label.paddingEnd = "6dp", "6dp"
    label.minHeight, label.gravity = "22dp", "center_vertical"
    return label
  end
  local function action(value, filled)
    local label = text(value, filled and colors.getColorOnPrimaryContainer() or primary)
    label.gravity, label.minHeight = "center", "22dp"
    if filled then label.background = rounded(colors.getColorPrimaryContainer()) end
    return label
  end
  local function toggle(class, value, checked)
    local control = text(value)
    control[1], control.checked = class, checked
    control.clickable, control.focusable = false, false
    control.minHeight, control.minWidth = 0, 0
    return control
  end
  local function appBar()
    return { View, layout_width = "24dp", layout_height = "3dp",
      background = rounded(outline), layout_marginBottom = "6dp" }
  end
  local panel = { LinearLayout, orientation = "vertical", layout_width = "match",
    layout_height = "wrap", minHeight = "60dp", gravity = "center_vertical",
    importantForAccessibility = 4, descendantFocusability = 0x60000, clickable = false, focusable = false,
  }
  if id == "empty" then
    panel[#panel + 1] = { View, layout_width = "match", layout_height = "40dp", background = rounded(0, true) }
  elseif id == "blank" then
    panel[#panel + 1] = appBar()
    panel[#panel + 1] = text(S.project_preview_blank, muted)
  elseif id == "nelua" then
    panel[#panel + 1] = text("NeLua", primary)
    panel[#panel + 1] = text("0", muted)
    panel[#panel + 1] = action("+1", true)
  elseif id == "form" then
    panel[#panel + 1] = field(S.project_preview_name)
    panel[#panel + 1] = action(S.project_preview_greet, true)
    panel[#panel].layout_marginTop = "4dp"
    panel[#panel + 1] = text(S.project_preview_greeting, primary)
  elseif id == "list" then
    local input, add = field(S.project_preview_task), action(S.project_preview_add, true)
    input.layout_width, input.layout_weight = "0dp", 2
    add.layout_width, add.layout_weight = "0dp", 1
    add.layout_marginStart = "4dp"
    panel[#panel + 1] = { LinearLayout, orientation = "horizontal", layout_width = "match",
      layout_height = "wrap", input, add }
    panel[#panel + 1] = toggle(CheckBox, S.project_preview_task_first, false)
    panel[#panel + 1] = toggle(CheckBox, S.project_preview_task_done, true)
  elseif id == "navigation" then
    panel.orientation = "horizontal"
    panel[#panel + 1] = { LinearLayout, orientation = "vertical", layout_width = "0dp",
      layout_height = "wrap", layout_weight = 1, layout_marginEnd = "6dp",
      appBar(), field(S.project_preview_message), action(S.project_preview_detail, true),
    }
    panel[#panel + 1] = { LinearLayout, orientation = "vertical", layout_width = "0dp",
      layout_height = "wrap", layout_weight = 1,
      appBar(), text(S.project_preview_message), action(S.project_preview_back),
    }
  elseif id == "settings" then
    panel[#panel + 1] = toggle(Switch, S.project_preview_friendly, true)
    panel[#panel + 1] = toggle(RadioButton, S.project_preview_size, true)
    panel[#panel + 1] = action(S.project_preview_save, true)
  elseif id == "webview" then
    local file, count = text("index.html", muted), text("0")
    count.textSize, count.gravity = "22sp", "center"
    panel[#panel + 1] = file
    panel[#panel + 1] = count
    panel[#panel + 1] = action(S.project_preview_add, true)
  elseif id == "network_data" then
    panel[#panel + 1] = field(S.project_preview_endpoint)
    panel[#panel + 1] = action(S.project_preview_fetch, true)
    panel[#panel].layout_marginTop = "4dp"
    panel[#panel + 1] = text(S.project_preview_sample, muted)
  elseif id == "file_transfer" then
    panel[#panel + 1] = action(S.project_preview_open_json, true)
    panel[#panel + 1] = text("sample.json", muted)
    panel[#panel + 1] = action(S.project_preview_export)
  elseif id == "bottom_tabs" then
    panel[#panel + 1] = appBar()
    panel[#panel + 1] = text(S.project_preview_saved, muted)
    local tabs = { LinearLayout, orientation = "horizontal", layout_width = "match",
      layout_height = "wrap", layout_marginTop = "4dp" }
    for index, label in ipairs({ S.project_preview_section_home, S.project_preview_saved }) do
      local tab = action(label, index == 1)
      tab.layout_width, tab.layout_weight = "0dp", 1
      tabs[#tabs + 1] = tab
    end
    panel[#panel + 1] = tabs
  elseif id == "offline_library" then
    panel[#panel + 1] = field(S.project_preview_record_search)
    panel[#panel + 1] = text(S.project_preview_record, ink)
    panel[#panel + 1] = action(S.project_preview_add, true)
  else
    error("Unknown template preview: " .. tostring(id))
  end
  return panel
end
return M
