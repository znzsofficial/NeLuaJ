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

local function articleFile(url)
  url = tostring(url or "")
  if url:sub(1, #docRoot) ~= docRoot then return end
  local file = url:sub(#docRoot + 1):match("^[^#]+")
  if catalog.isArticleFile(file) then return file end
end

local function showArticle()
  local Intent = luajava.bindClass("android.content.Intent")
  local Uri = luajava.bindClass("android.net.Uri")
  local KeyEvent = luajava.bindClass("android.view.KeyEvent")
  local Client = luajava.bindClass("com.androlua.LuaWebView$LuaWebViewClient")
  local views = {}
  activity.setContentView(loadlayout(res.layout.help_layout, views))
  local webView, loading, failure = views.webView, views.webLoading, views.webFailure
  local requested, failed, released = docRoot .. page, false, false

  local function display(state)
    if released then return end
    loading.setVisibility(state == "loading" and 0 or 8)
    failure.setVisibility(state == "error" and 0 or 8)
    webView.setVisibility(state == "ready" and 0 or 4)
  end

  local function loadArticle()
    failed = false
    display("loading")
    if not pcall(function() webView.loadUrl(requested) end) then
      failed = true
      display("error")
    end
  end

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
      if articleFile(url) then
        return false -- Keep relative article links, fragments and language links in the reader.
      end
      if url:match("^https?://") then
        pcall(function() activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) end)
      end
      return true
    end,
    onPageStarted = function(_, url)
      if not articleFile(url) then return end
      requested, failed = tostring(url), false
      display("loading")
    end,
    onPageFinished = function(_, url)
      if not failed and articleFile(url) == articleFile(requested) then display("ready") end
    end,
    onReceivedError = function(_, _, _, url)
      if articleFile(url) ~= articleFile(requested) then return end
      failed = true
      display("error")
    end,
    shouldOverrideKeyEvent = function() return false end,
  })

  -- LuaWebView handles legacy Back key events itself when it has history.
  -- Match system Back and Up even after following an article link.
  webView.setOnKeyListener(function(_, key, event)
    if key ~= KeyEvent.KEYCODE_BACK then return false end
    if event.getAction() == KeyEvent.ACTION_UP and not event.isCanceled() then activity.finish() end
    return true
  end)

  views.retryArticle.onClick = loadArticle
  views.leaveArticle.onClick = function() activity.finish() end
  loadArticle()
  return function()
    released = true
    views.retryArticle.setOnClickListener(nil)
    views.leaveArticle.setOnClickListener(nil)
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
  if menuItem.getItemId() ~= android.R.id.home then return false end
  activity.finish()
  return true
end

function onDestroy()
  if release then
    release()
    release = nil
  end
end
