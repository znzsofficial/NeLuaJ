import "android.widget.LinearLayout"
import "android.widget.ScrollView"
import "android.widget.Spinner"
import "com.google.android.material.textview.MaterialTextView"
import "com.google.android.material.card.MaterialCardView"
import "com.google.android.material.chip.ChipGroup"
import "com.google.android.material.materialswitch.MaterialSwitch"
local UI = require "mods.ui.Components"
local colors, S = this.themeUtil, res.string

local function label(text)
  return { MaterialTextView, text = text, textSize = "14sp",
    layout_width = "match", layout_height = "wrap",
    textColor = colors.getColorOnSurfaceVariant(), layout_marginTop = "12dp", layout_marginBottom = "4dp" }
end

local function dropdown(id, title)
  return { MaterialCardView, layout_width = "match", layout_height = "wrap", radius = "12dp",
    strokeWidth = 0, cardElevation = 0, cardBackgroundColor = colors.getColorSurfaceContainer(),
    { Spinner, id = id, layout_width = "match", layout_height = "wrap",
      minHeight = "56dp", minWidth = "48dp", paddingStart = "12dp", paddingEnd = "8dp",
      contentDescription = title },
  }
end

local function option(title, id, value)
  return { LinearLayout, layout_width = "match", layout_height = "wrap",
    gravity = "center_vertical", paddingTop = "4dp", paddingBottom = "4dp",
    { MaterialTextView, id = id == "project_open_after" and "project_open_after_label" or nil,
      text = title, textSize = "16sp", textColor = colors.getColorOnSurface(),
      layout_width = "0dp", layout_height = "wrap", layout_weight = 1, importantForAccessibility = 2 },
    { MaterialSwitch, id = id, checked = value, contentDescription = title,
      minWidth = "48dp", minHeight = "48dp", layout_marginStart = "8dp" },
  }
end

local function chip(id, text)
  return UI.choiceChip { id = id, text = text, props = { textSize = "14sp" } }
end

local moduleGroup = { ChipGroup, layout_width = "match", layout_height = "wrap",
  chipSpacingHorizontal = "8dp", chipSpacingVertical = "8dp",
  chip("module_vconsole", "vConsole"), chip("module_time", "TimeMeter"),
  chip("module_array", "Array"), chip("module_strings", "Strings"),
  chip("module_anim", "ObjectAnimator"), chip("module_rxlua", "RxLua"),
}

return { ScrollView, id = "configuration", layout_width = "match", layout_height = "match",
  visibility = "gone", fillViewport = true,
  { LinearLayout, id = "configuration_body", orientation = "vertical",
    layout_width = "match", layout_height = "wrap", padding = "20dp",
    focusable = true, focusableInTouchMode = true,
    { MaterialTextView, id = "project_template_summary", textSize = "22sp",
      layout_width = "match", layout_height = "wrap", layout_marginBottom = "16dp",
      textColor = colors.getColorOnSurface() },
    { MaterialTextView, id = "project_error_details", textSize = "14sp", visibility = "gone",
      layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp",
      textIsSelectable = true, textColor = colors.getColorOnSurfaceVariant() },
    UI.textField { id = "project_appName", hint = S.project_app_name_hint,
      props = { textSize = "16sp", inputType = "textCapWords", imeOptions = "actionNext|flagNoFullscreen" } },
    UI.textField { id = "project_packageName", hint = S.project_package_hint,
      props = { textSize = "16sp", inputType = "textNoSuggestions", imeOptions = "actionDone|flagNoFullscreen",
        layout_marginTop = "8dp" } },
    { LinearLayout, id = "project_theme_options", orientation = "vertical",
      layout_width = "match", layout_height = "wrap",
      label(S.project_theme_family),
      dropdown("project_theme_family", S.project_theme_family),
    },
    { MaterialTextView, id = "project_theme_compatibility", visibility = "gone", textSize = "14sp",
      layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp",
      accessibilityLiveRegion = 1, textColor = colors.getColorError() },
    option(S.project_open_after, "project_open_after", true),
    UI.button { id = "project_advanced_toggle", text = S.project_advanced_show, variant = "text",
      props = { layout_marginTop = "8dp" } },
    { LinearLayout, id = "project_advanced", orientation = "vertical", visibility = "gone",
      layout_width = "match", layout_height = "wrap",
      label(S.project_titlebar),
      dropdown("project_titlebar", S.project_titlebar),
      option(S.project_internet, "project_internet", false),
      option(S.project_debug_mode, "project_debug_mode", true),
      label(S.modules), moduleGroup,
    },
  },
}
