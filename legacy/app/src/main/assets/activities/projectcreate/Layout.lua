local UI = require "mods.ui.Components"
local LinearLayout = luajava.bindClass "android.widget.LinearLayout"
local FrameLayout = luajava.bindClass "android.widget.FrameLayout"
local ScrollView = luajava.bindClass "android.widget.ScrollView"
local TextView = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local Card = luajava.bindClass "com.google.android.material.card.MaterialCardView"
local Progress = luajava.bindClass "com.google.android.material.progressindicator.LinearProgressIndicator"
local Preview = require "activities.projectcreate.Preview"
local M = {}
function M.build(templates, selectTemplate)
  local colors, S = this.themeUtil, res.string
  local ink, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local list = { LinearLayout, orientation = "vertical", layout_width = "match",
    layout_height = "wrap", padding = "20dp",
    { TextView, text = S.project_choose_template, textSize = "22sp",
      textColor = ink, layout_marginBottom = "12dp" },
  }
  for _, template in ipairs(templates) do
    local item = template
    local title, description = S[item.titleKey], S[item.descriptionKey]
    local preview = Preview.build(item.id)
    preview.id, preview.layout_width = "template_sample_" .. item.id, "132dp"
    preview.layout_marginStart = "12dp"
    local copy = { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
      layout_height = "wrap",
      { TextView, text = title, textSize = "16sp", textStyle = "bold", importantForAccessibility = 2,
        layout_width = "match", layout_height = "wrap", textColor = ink },
    }
    copy[#copy + 1] = { TextView, text = description, textSize = "14sp", textColor = muted,
      layout_width = "match", layout_height = "wrap", layout_marginTop = "4dp", importantForAccessibility = 2 }
    list[#list + 1] = { Card, id = "project_template_" .. item.id,
      layout_width = "match", layout_height = "wrap",
      layout_marginBottom = "8dp", radius = "16dp", cardElevation = 0,
      cardBackgroundColor = colors.getColorSurfaceContainer(), strokeWidth = 0,
      clickable = true, focusable = true,
      contentDescription = title .. "\n" .. description,
      onClick = function() selectTemplate(item) end,
      { LinearLayout, orientation = "horizontal", gravity = "center_vertical",
        layout_width = "match", layout_height = "wrap",
        padding = "16dp",
        copy, preview,
      },
    }
  end
  local function summary(label, id, selectable, secondary)
    return { LinearLayout, id = id .. "_group", orientation = "vertical", layout_width = "match", layout_height = "wrap",
      layout_marginTop = "12dp",
      { TextView, text = label, textSize = "14sp", textColor = muted,
        layout_width = "match", layout_height = "wrap" },
      { TextView, id = id, textSize = secondary and "14sp" or "16sp", textColor = secondary and muted or ink,
        textIsSelectable = selectable == true, layout_marginTop = "4dp",
        layout_width = "match", layout_height = "wrap" },
    }
  end
  local review = { ScrollView, id = "review", layout_width = "match", layout_height = "match",
    visibility = "gone", fillViewport = true,
    { LinearLayout, id = "review_body", orientation = "vertical", layout_width = "match",
      layout_height = "wrap", padding = "20dp", focusable = true, focusableInTouchMode = true,
      { Card, layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp",
        radius = "16dp", cardElevation = 0, strokeWidth = 0, cardBackgroundColor = colors.getColorSurfaceContainer(),
        { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "16dp",
          { TextView, id = "review_name", textSize = "22sp", textColor = ink, textStyle = "bold",
            layout_width = "match", layout_height = "wrap" },
          summary(S.package_name, "review_package", true),
          summary(S.project_review_template, "review_template"),
          summary(S.project_path_label, "review_path", true),
          summary(S.project_theme_family, "review_theme", false, true),
          summary(S.project_permissions, "review_permissions", false, true),
        },
      },
      UI.button { id = "review_files_toggle", text = S.project_preview_files, variant = "text",
        props = { checkable = true } },
      { TextView, id = "review_files", visibility = "gone", textIsSelectable = true,
        layout_width = "match", layout_height = "wrap", padding = "12dp",
        textSize = "14sp", textColor = ink },
    },
  }
  return { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "match",
    background = colors.getColorBackground(),
    { FrameLayout, layout_width = "match", layout_height = "0dp", layout_weight = 1,
      { ScrollView, id = "templates", layout_width = "match", layout_height = "match", list },
      res.layout.new_project,
      review,
    },
    { LinearLayout, id = "footer", orientation = "vertical", visibility = "gone",
      layout_width = "match", layout_height = "wrap", paddingStart = "20dp", paddingEnd = "20dp",
      paddingTop = "8dp", paddingBottom = "12dp",
      background = colors.getColorSurface(),
      { Progress, id = "progress", indeterminate = true, visibility = "gone",
        layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp" },
      { TextView, id = "status", visibility = "gone", textSize = "14sp",
        accessibilityLiveRegion = 1, textColor = muted, layout_marginBottom = "8dp" },
      { TextView, id = "project_error", visibility = "gone", textSize = "14sp",
        layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp",
        accessibilityLiveRegion = 1, textColor = colors.getColorError() },
      UI.button { id = "primary_review", text = S.project_review,
        props = { layout_width = "match", visibility = "gone" } },
      UI.button { id = "primary_create", text = S.create_project,
        props = { layout_width = "match", visibility = "gone" } },
    },
  }
end
return M
