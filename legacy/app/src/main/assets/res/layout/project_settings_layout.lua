local LinearLayout = luajava.bindClass "android.widget.LinearLayout"
local ScrollView = luajava.bindClass "android.widget.ScrollView"
local ImageView = luajava.bindClass "android.widget.ImageView"
local TextView = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local Card = luajava.bindClass "com.google.android.material.card.MaterialCardView"
local MaterialSwitch = luajava.bindClass "com.google.android.material.materialswitch.MaterialSwitch"
local UI = require "mods.ui.Components"
local colors, S = this.themeUtil, res.string
local ink, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
local container = colors.getColorSurfaceContainer()

local function section(text, top)
  return { TextView, text = text, textSize = "16sp", textStyle = "bold", textColor = ink,
    layout_width = "match", layout_height = "wrap", layout_marginTop = top, layout_marginBottom = "4dp" }
end

local function group(title, ...)
  return { Card, layout_width = "match", layout_height = "wrap", layout_marginTop = "12dp",
    radius = "16dp", cardElevation = 0, strokeWidth = 0, cardBackgroundColor = container,
    { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
      padding = "12dp", section(title), ... },
  }
end

local function body(text, id)
  return { TextView, id = id, text = text, textSize = "14sp", textColor = muted,
    layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp" }
end

local function field(id, hint)
  return UI.textField { id = id, hint = hint, props = { textSize = "16sp", layout_marginTop = "8dp" } }
end

local function action(id, text, variant)
  return UI.button { id = id, text = text, variant = variant,
    props = { layout_width = "match", layout_marginTop = "8dp" } }
end

return {
  LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = colors.getColorBackground(),
  { ScrollView, layout_width = "match", layout_height = "0dp", layout_weight = 1, fillViewport = true,
    { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
      paddingStart = "20dp", paddingEnd = "20dp", paddingBottom = "24dp",
      focusable = true, focusableInTouchMode = true,

      group(S.project_basic_info,
        body(nil, "ps_path"),
        { TextView, id = "ps_init_status", textSize = "14sp", textColor = colors.getColorError(),
          layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp",
          accessibilityLiveRegion = 1, visibility = "gone" },
        action("ps_open_init", S.project_open_init, "text"),
        field("ps_app_name", S.project_settings_app_name),
        field("ps_package", S.project_package_hint)
      ),

      group(S.project_version_sdk,
        field("ps_ver_name", S.project_ver_name),
        field("ps_ver_code", S.project_ver_code),
        field("ps_min_sdk", S.project_min_sdk),
        field("ps_target_sdk", S.project_target_sdk)
      ),

      group(S.appearance,
        { TextView, text = S.project_theme, textSize = "14sp", textStyle = "bold", textColor = ink,
          layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
        { TextView, id = "ps_theme_label", textSize = "16sp", textColor = ink,
          layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp" },
        body(nil, "ps_theme_value"),
        action("ps_theme_pick", S.project_theme_pick, "tonal"),
        { LinearLayout, orientation = "horizontal", gravity = "center_vertical",
          layout_width = "match", layout_height = "wrap", layout_marginTop = "16dp",
          { ImageView, id = "ps_icon", layout_width = "56dp", layout_height = "56dp",
            scaleType = "fitCenter", importantForAccessibility = 2 },
          { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
            layout_height = "wrap", layout_marginStart = "12dp",
            { TextView, text = S.project_icon, textSize = "14sp", textStyle = "bold", textColor = ink,
              layout_width = "match", layout_height = "wrap" },
            body(S.project_icon_immediate),
          },
        },
        action("ps_pick_icon", S.project_pick_icon, "tonal"),
        action("ps_clear_icon", S.project_clear_icon, "text")
      ),

      group(S.project_permissions,
        body(S.project_permissions_hint),
        body(nil, "ps_perm_summary"),
        action("ps_perm_edit", S.project_permissions_edit, "tonal"),
        action("ps_perm_add", S.project_permissions_add, "text"),
        section(S.debug, "16dp"),
        { LinearLayout, orientation = "horizontal", gravity = "center_vertical",
          layout_width = "match", layout_height = "wrap",
          { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
            importantForAccessibility = 4,
            { TextView, text = S.project_debug_mode, textSize = "16sp", textColor = ink,
              layout_width = "match", layout_height = "wrap" },
            body(S.project_debug_mode_desc),
          },
          { MaterialSwitch, id = "ps_debug", minWidth = "48dp", minHeight = "48dp", layout_marginStart = "8dp",
            contentDescription = S.project_debug_mode },
        }
      ),
    },
  },
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    backgroundColor = colors.getColorSurface(), paddingStart = "20dp", paddingEnd = "20dp",
    paddingTop = "8dp", paddingBottom = "12dp",
    { TextView, id = "ps_save_status", textSize = "14sp", textColor = muted,
      layout_width = "match", layout_height = "wrap", accessibilityLiveRegion = 1 },
    UI.button { id = "ps_save", text = S.save_file, props = { layout_width = "match", enabled = false } },
  },
}
