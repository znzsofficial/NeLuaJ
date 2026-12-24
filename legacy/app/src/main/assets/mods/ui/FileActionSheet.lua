local UI = require "mods.ui.Components"

local bind = luajava.bindClass
local LinearLayout = bind "android.widget.LinearLayout"
local NestedScrollView = bind "androidx.core.widget.NestedScrollView"
local MaterialTextView = bind "com.google.android.material.textview.MaterialTextView"
local MaterialButton = bind "com.google.android.material.button.MaterialButton"
local MaterialDivider = bind "com.google.android.material.divider.MaterialDivider"

return function(isDirectory)
  local strings, icons = res.string, res.drawable
  local colors = this.themeUtil
  local onSurface = colors.getColorOnSurface()
  local iconGap = math.floor(this.dpToPx(12) + 0.5)

  local function action(id, label, icon, color)
    color = color or onSurface
    return UI.button {
      variant = "text", id = id, text = label,
      props = {
        layout_width = "match", singleLine = false,
        gravity = "start|center_vertical", textAlignment = "gravity",
        paddingStart = "12dp", paddingEnd = "12dp",
        textColor = color, icon = icon, iconTint = color,
        iconGravity = MaterialButton.ICON_GRAVITY_START, iconPadding = iconGap,
      },
    }
  end

  local content = {
    LinearLayout,
    layout_width = "match", layout_height = "wrap", orientation = "vertical",
    paddingStart = "8dp", paddingEnd = "8dp", paddingTop = "16dp", paddingBottom = "12dp",
    {
      MaterialTextView, id = "nameText",
      layout_width = "match", layout_height = "wrap",
      layout_marginStart = "12dp", layout_marginEnd = "12dp",
      styleAttr = "?attr/textAppearanceTitleMedium", textColor = onSurface,
      maxLines = 2, ellipsize = "end",
    },
    {
      MaterialTextView, id = "pathText",
      layout_width = "match", layout_height = "wrap",
      layout_marginStart = "12dp", layout_marginEnd = "12dp", layout_marginBottom = "8dp",
      styleAttr = "?attr/textAppearanceBodyMedium", textColor = colors.getColorOnSurfaceVariant(),
      maxLines = 2, ellipsize = "end", textIsSelectable = true,
    },
  }

  local copy = action("button_copy", strings.copy, icons.ic_copy)
  local cut = action("button_cut", strings.file_cut, icons.ic_cut)
  local rename = action("button_rename", strings.rename, icons.rename)
  local newFile = action("button_cfile",
    isDirectory and strings.editor_new_child_file or strings.editor_new_sibling_file, icons.new_file)
  local newFolder = action("button_cdir",
    isDirectory and strings.editor_new_child_folder or strings.editor_new_sibling_folder, icons.new_folder)

  local actions
  if isDirectory then
    local paste = action("button_paste_here", strings.editor_paste_here, icons.ic_paste)
    paste.visibility = "gone"
    copy.layout_marginTop = "8dp"
    actions = { paste, newFile, newFolder, copy, cut, rename }
  else
    rename.layout_marginTop = "8dp"
    actions = { copy, cut, rename, newFile, newFolder }
  end
  for _, row in ipairs(actions) do
    content[#content + 1] = row
  end

  content[#content + 1] = {
    MaterialDivider,
    layout_width = "match", layout_height = "wrap",
    layout_marginStart = "12dp", layout_marginEnd = "12dp",
    layout_marginTop = "8dp", layout_marginBottom = "4dp",
    dividerColor = colors.getColorOutlineVariant(),
  }
  content[#content + 1] = action("button_delete", strings.delete, icons.delete, colors.getColorError())

  return { NestedScrollView, layout_width = "match", layout_height = "wrap", content }
end
