local FrameLayout = luajava.bindClass("android.widget.FrameLayout")
local LuaWebView = luajava.bindClass("com.androlua.LuaWebView")
local TextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")

local colors = this.themeUtil
local surface = colors.getColorSurface()
local S = res.string
return { FrameLayout, layout_width = "match", layout_height = "match", backgroundColor = surface,
  { LuaWebView, id = "webView", layout_width = "match", layout_height = "match", backgroundColor = surface },
  { TextView, id = "webLoading", layout_width = "match", layout_height = "match", gravity = "center",
    text = S.home_loading or (tostring(res.language):match("^zh") and "正在读取…" or "Loading…"),
    textSize = "14sp", textColor = colors.getColorOnSurfaceVariant(), backgroundColor = surface,
    accessibilityLiveRegion = 1, clickable = true, visibility = 8 },
}
