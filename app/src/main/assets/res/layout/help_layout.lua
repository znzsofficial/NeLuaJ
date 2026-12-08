local FrameLayout = luajava.bindClass("android.widget.FrameLayout")
local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local ScrollView = luajava.bindClass("android.widget.ScrollView")
local LuaWebView = luajava.bindClass("com.androlua.LuaWebView")
local TextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local UI = require "mods.ui.Components"

local colors = this.themeUtil
local surface = colors.getColorSurface()
local S = res.string
return { FrameLayout, layout_width = "match", layout_height = "match", backgroundColor = surface,
  { LuaWebView, id = "webView", layout_width = "match", layout_height = "match", backgroundColor = surface },
  { TextView, id = "webLoading", layout_width = "match", layout_height = "match", gravity = "center",
    text = S.home_loading or (tostring(res.language):match("^zh") and "正在读取…" or "Loading…"),
    textSize = "14sp", textColor = colors.getColorOnSurfaceVariant(), backgroundColor = surface,
    accessibilityLiveRegion = 1, clickable = true, visibility = 8 },
  { ScrollView, id = "webFailure", layout_width = "match", layout_height = "match",
    fillViewport = true, backgroundColor = surface, visibility = 8,
    { LinearLayout, orientation = "vertical", gravity = "center_vertical", layout_width = "match", layout_height = "wrap",
      padding = "20dp",
      { TextView, text = S.help_article_failed, textSize = "16sp", textColor = colors.getColorOnSurface(),
        layout_width = "match", layout_height = "wrap", layout_marginBottom = "12dp", accessibilityLiveRegion = 1 },
      UI.button { id = "retryArticle", text = S.retry, variant = "tonal" },
      UI.button { id = "leaveArticle", text = S.help_back, variant = "text" },
    },
  },
}
