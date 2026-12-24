local ViewCompat = luajava.bindClass "androidx.core.view.ViewCompat"
local Screen = require "app.screen"
local State = require "app.state"
local layout = require "res.layout.main"
local rowLayout = require "res.layout.row"
local views = Screen.show(layout)
local S = res.string
local VISIBLE, GONE = 0, 8

ViewCompat.setAccessibilityHeading(views.sourceTitle, true)
ViewCompat.setAccessibilityHeading(views.feedTitle, true)

local function statusText(state)
  if state.phase == "loading" then
    return state.remote and S.loading_endpoint or S.loading_example
  elseif state.phase == "failure" then
    if state.problem == "http_error" then return S.http_error:format(state.code) end
    return S[state.problem]
  elseif state.phase == "empty" then
    return S.feed_empty
  end
  local count = #state.rows
  return count == 1 and S.item_loaded or S.items_loaded:format(count)
end

local function render(state)
  local loading = state.phase == "loading"
  views.load.setEnabled(not loading)
  views.progress.setVisibility(loading and VISIBLE or GONE)
  views.retry.setVisibility(not loading and (state.remote or state.phase == "failure") and VISIBLE or GONE)
  views.feedTitle.setText(state.remote and S.endpoint_feed or S.example_feed)
  views.status.setText(statusText(state))

  views.rows.removeAllViews()
  for _, item in ipairs(state.rows or {}) do
    local row = {}
    local view = loadlayout(rowLayout, row)
    -- Loaded data is plain text, so it does not pass through layout attribute parsing.
    row.title.setText(item.title)
    row.summary.setText(item.summary or "")
    row.summary.setVisibility(item.summary and item.summary ~= "" and VISIBLE or GONE)
    views.rows.addView(view)
  end
end

local feed = State.new(activity.getLuaPath("app/example.json"), render)

local function hideKeyboard()
  local keyboard = activity.getSystemService("input_method")
  if keyboard then keyboard.hideSoftInputFromWindow(views.endpoint.getWindowToken(), 0) end
end

views.endpoint.addTextChangedListener {
  onTextChanged = function() views.endpointBox.setError(nil) end,
}
views.load.setOnClickListener(function()
  local url = tostring(views.endpoint.getText()):match("^%s*(.-)%s*$")
  if not feed.submit(url) then
    views.endpointBox.setError(S.invalid_url)
    views.endpoint.requestFocus()
    return
  end
  hideKeyboard()
end)
views.retry.setOnClickListener(function() feed.retry() end)
views.example.setOnClickListener(function()
  views.endpoint.setText("")
  views.endpointBox.setError(nil)
  hideKeyboard()
  feed.showExample()
end)

function onDestroy()
  feed.dispose()
end

-- Reopening the page always starts with bundled data and sends no request.
feed.showExample()
