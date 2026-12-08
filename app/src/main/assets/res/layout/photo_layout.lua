local Linear = luajava.bindClass "android.widget.LinearLayout"
local Photo = luajava.bindClass "com.github.chrisbanes.photoview.PhotoView"
local Text = luajava.bindClass "com.google.android.material.textview.MaterialTextView"
local UI = require "mods.ui.Components"
local S = res.string

return { Linear, id = "bg", orientation = "vertical", layout_width = "match", layout_height = "match",
  backgroundColor = 0xff000000,
  { Linear, layout_width = "match", layout_height = "wrap", gravity = "center_vertical",
    backgroundColor = "?attr/colorSurface", paddingStart = "8dp", paddingEnd = "8dp",
    UI.iconButton { id = "closePhoto", icon = res.drawable("close"), description = S.photo_close,
      props = { minWidth = "48dp", minHeight = "48dp" } },
    { Text, id = "fileName", layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
      maxLines = 2, ellipsize = "middle", textSize = "15sp", textColor = "?attr/colorOnSurface",
      paddingStart = "8dp", paddingEnd = "8dp" },
    UI.iconButton { id = "switchBg", icon = res.drawable("sync"), description = S.photo_switch_background,
      props = { minWidth = "48dp", minHeight = "48dp" } },
  },
  { Photo, id = "mPhotoView", layout_width = "match", layout_height = "0dp", layout_weight = 1, Zoomable = true },
}
