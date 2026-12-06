require "mods.bootstrap"
local initialDoc = ...
local ColorDrawable = luajava.bindClass("android.graphics.drawable.ColorDrawable")
local colors = this.themeUtil
this.dynamicColor()

local catalog = require "mods.help.DocCatalog"
local item, page = catalog.resolve(initialDoc)
local title = item and item.title or res.string.help
local barColor, surface = colors.getColorBackground(), colors.getColorSurface()
local window = activity.getWindow()
local docRoot = "file:///android_asset/res/doc/"
local release

local function showArticle()
  local Intent = luajava.bindClass("android.content.Intent")
  local Uri = luajava.bindClass("android.net.Uri")
  local KeyEvent = luajava.bindClass("android.view.KeyEvent")
  local Client = luajava.bindClass("com.androlua.LuaWebView$LuaWebViewClient")
  local views = {}
  activity.setContentView(loadlayout(res.layout.help_layout, views))
  local webView, loading = views.webView, views.webLoading

  local settings = webView.getSettings()
  settings.setJavaScriptEnabled(true) -- doc.js adds the table of contents, anchors and copy controls.
  settings.setJavaScriptCanOpenWindowsAutomatically(false)
  settings.setAllowContentAccess(false)
  settings.setAllowFileAccess(false) -- Bundled android_asset URLs remain readable.
  settings.setAllowFileAccessFromFileURLs(false)
  settings.setAllowUniversalAccessFromFileURLs(false)
  settings.setBlockNetworkLoads(true)
  settings.setBuiltInZoomControls(true)
  settings.setDisplayZoomControls(false)
  settings.setSupportZoom(true)
  settings.setLoadWithOverviewMode(true)
  settings.setUseWideViewPort(true)
  webView.removeJavascriptInterface("lua")
  webView.removeJavascriptInterface("java_obj")

  webView.setWebViewClient(Client {
    shouldOverrideUrlLoading = function(_, url)
      url = tostring(url or "")
      if url:sub(1, #docRoot) == docRoot and catalog.isArticleFile(url:sub(#docRoot + 1):match("^[^#]+")) then
        return false -- Keep relative article links, fragments and language links in the reader.
      end
      if url:match("^https?://") then
        pcall(function() activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) end)
      end
      return true
    end,
    onPageStarted = function() loading.setVisibility(0) end,
    onPageFinished = function() loading.setVisibility(8) end,
    onReceivedError = function() loading.setVisibility(8) end,
    shouldOverrideKeyEvent = function() return false end,
  })

  -- LuaWebView handles legacy Back key events itself when it has history.
  -- Match system Back and Up even after following an article link.
  webView.setOnKeyListener(function(_, key, event)
    if key ~= KeyEvent.KEYCODE_BACK then return false end
    if event.getAction() == KeyEvent.ACTION_UP and not event.isCanceled() then activity.finish() end
    return true
  end)

  loading.setVisibility(0)
  webView.loadUrl(docRoot .. page)
  return function()
    webView.setOnKeyListener(nil)
    webView.stopLoading()
    local parent = webView.getParent()
    if parent then parent.removeView(webView) end -- LuaActivity destroys the detached WebView.
  end
end

if item then
  release = showArticle()
else
  window.setSoftInputMode(0x10) -- ADJUST_RESIZE, as on Home.
  local root
  root, release = require("mods.help.DocList").build()
  activity.setContentView(root)
end

activity.setTitle(title)
activity.getSupportActionBar() {
  Elevation = 0,
  BackgroundDrawable = ColorDrawable(barColor),
  DisplayShowTitleEnabled = true,
  DisplayHomeAsUpEnabled = true,
}
require("mods.utils.SystemBars").apply(window, barColor, surface)

function onOptionsItemSelected(menuItem)
  if menuItem.getItemId() == android.R.id.home then activity.finish() end
end

function onDestroy()
  if release then
    release()
    release = nil
  end
end
