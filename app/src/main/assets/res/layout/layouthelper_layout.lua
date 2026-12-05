local bind = luajava.bindClass
local Linear = bind "android.widget.LinearLayout"
local Frame = bind "android.widget.FrameLayout"
local Scroll = bind "android.widget.ScrollView"
local Recycler = bind "androidx.recyclerview.widget.RecyclerView"
local Text = bind "com.google.android.material.textview.MaterialTextView"
local InputLayout = bind "com.google.android.material.textfield.TextInputLayout"
local UI = require "mods.ui.Components"
local S, colors = res.string, this.themeUtil

local function action(id, text, variant, separated)
  return UI.button { id = id, text = text, variant = variant, props = {
    layout_width = "0dp", layout_weight = 1, layout_marginStart = separated and "8dp" or nil,
    paddingStart = "8dp", paddingEnd = "8dp", singleLine = false,
  } }
end

local function controls(id, ...)
  return { Linear, id = id, orientation = "horizontal", gravity = "center_vertical",
    layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "4dp", paddingBottom = "4dp", ... }
end

local function historyAction(id, description, spaced)
  return UI.iconButton { id = id, icon = res.drawable(id), description = description, props = {
    minWidth = "48dp", minHeight = "48dp", layout_marginStart = spaced and "8dp" or nil,
  } }
end

return { Linear, orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = colors.getColorSurface(), focusableInTouchMode = true,
  controls("modeBar",
    action("preview", S.layout_helper_preview, "tonal"),
    action("edit", S.layout_helper_edit, "tonal", true),
    action("legacy", S.layout_helper_legacy, "text", true)),
  { Text, id = "notice", textSize = "14sp", textColor = colors.getColorOnSurfaceVariant(),
    layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "16dp",
    paddingTop = "4dp", paddingBottom = "8dp", accessibilityLiveRegion = 1, visibility = 8 },
  { Linear, id = "workspace", orientation = "vertical", layout_width = "match", layout_height = "0dp", layout_weight = 1,
    { Frame, id = "canvas", layout_width = "match", layout_height = "0dp", layout_weight = 1,
      { Text, id = "emptyCanvas", text = S.layout_helper_no_preview, textSize = "14sp",
        textColor = colors.getColorOnSurfaceVariant(), layout_width = "match", layout_height = "wrap",
        layout_gravity = "center", gravity = "center", padding = "16dp" },
      { Scroll, id = "dynamicPreview", layout_width = "match", layout_height = "match", fillViewport = true, visibility = 8,
        { Linear, orientation = "vertical", gravity = "center", padding = "16dp",
          layout_width = "match", layout_height = "wrap",
          { Text, text = S.layout_helper_dynamic_warning, textSize = "16sp", textColor = colors.getColorOnSurface(),
            layout_width = "wrap", layout_height = "wrap", maxWidth = "384dp", gravity = "center", accessibilityLiveRegion = 1 },
          UI.button { id = "runDynamic", text = S.layout_helper_run_dynamic, variant = "tonal", props = {
            layout_marginTop = "12dp", singleLine = false,
          } },
          { Text, id = "dynamicDetail", textSize = "14sp", textColor = colors.getColorOnSurfaceVariant(),
            layout_width = "wrap", layout_height = "wrap", maxWidth = "384dp", gravity = "center",
            layout_marginTop = "8dp", visibility = 8 },
        },
      },
    },
    { Linear, id = "inspector", orientation = "vertical", visibility = 8,
      backgroundColor = colors.getColorSurfaceContainerLow(),
      layout_width = "match", layout_height = "0dp", layout_weight = 1,
      controls("paneBar",
        action("propertiesTab", S.layout_helper_properties, "tonal"),
        action("treeTab", S.layout_helper_tree, "tonal", true)),
      { Frame, layout_width = "match", layout_height = "0dp", layout_weight = 1,
        { Scroll, id = "propertyScroll", layout_width = "match", layout_height = "match",
          { Linear, id = "properties", orientation = "vertical", paddingStart = "16dp", paddingEnd = "16dp",
            paddingTop = "8dp", paddingBottom = "16dp", layout_width = "match", layout_height = "wrap" },
        },
        { Linear, id = "treePane", orientation = "vertical", visibility = 8,
          layout_width = "match", layout_height = "match",
          UI.textField { id = "treeSearch", hint = S.layout_helper_tree_search, props = {
            layout_marginStart = "16dp", layout_marginEnd = "16dp", layout_marginTop = "8dp",
            startIconDrawable = res.drawable("search"), endIconMode = InputLayout.END_ICON_CLEAR_TEXT,
          } },
          { Recycler, id = "tree", layout_width = "match", layout_height = "0dp", layout_weight = 1,
            paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp", paddingBottom = "8dp", clipToPadding = false },
        },
      },
    },
  },
  controls("actions",
    historyAction("undo", S.undo),
    historyAction("redo", S.redo, true),
    action("review", S.layout_helper_review, "text", true),
    action("save", S.layout_helper_save_source, "primary", true)),
}
