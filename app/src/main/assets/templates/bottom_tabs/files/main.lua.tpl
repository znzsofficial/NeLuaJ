local Screen = require "app.screen"
local Navigation = require "app.navigation"
local State = require "app.state"
local layout = require "res.layout.main"

local bindClass = luajava.bindClass
local LinearLayout = bindClass "android.widget.LinearLayout"
local CheckBox = bindClass "com.google.android.material.checkbox.MaterialCheckBox"
local TextView = bindClass "com.google.android.material.textview.MaterialTextView"
local Divider = bindClass "com.google.android.material.divider.MaterialDivider"
local VISIBLE, GONE = 0, 8

local strings = res.string
local entries = {
  { key = "canal", title = res.string.canal_title, note = res.string.canal_note },
  { key = "market", title = res.string.market_title, note = res.string.market_note },
  { key = "garden", title = res.string.garden_title, note = res.string.garden_note },
  { key = "archive", title = res.string.archive_title, note = res.string.archive_note },
}
local state = State.load(entries)
local views = Screen.show(layout)
local homeRows = {}

local function itemRow(entry)
  local rowViews = {}
  local root = loadlayout({
    LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingTop = "6dp", paddingBottom = "12dp",
    { CheckBox, id = "saved", layout_width = "match", layout_height = "wrap", minHeight = "48dp",
      textSize = "16sp", checked = state.saved[entry.key] },
    { TextView, id = "note", layout_width = "match", layout_height = "wrap",
      paddingStart = "40dp", textSize = "14sp", textColor = "?attr/colorOnSurfaceVariant" },
  }, rowViews)
  rowViews.saved.setText(entry.title)
  rowViews.note.setText(entry.note)
  rowViews.note.setVisibility(state.showNotes and VISIBLE or GONE)
  return root, rowViews
end

local function appendRow(container, row)
  if container.getChildCount() > 0 then
    container.addView(loadlayout({ Divider, layout_width = "match", layout_height = "wrap" }, {}))
  end
  container.addView(row)
end

local function renderSaved()
  views.savedRows.removeAllViews()
  for _, entry in ipairs(entries) do
    if state.saved[entry.key] then
      local row, rowViews = itemRow(entry)
      appendRow(views.savedRows, row)
      rowViews.saved.setOnCheckedChangeListener(function(_, checked)
        -- The Home row owns the write; changing a bookmark here takes that same path.
        homeRows[entry.key].saved.setChecked(checked)
      end)
    end
  end
  views.savedEmpty.setVisibility(views.savedRows.getChildCount() == 0 and VISIBLE or GONE)
end

for _, entry in ipairs(entries) do
  local key = entry.key
  local row, rowViews = itemRow(entry)
  homeRows[key] = rowViews
  appendRow(views.homeRows, row)
  rowViews.saved.setOnCheckedChangeListener(function(_, checked)
    state.saved[key] = checked
    State.setSaved(key, checked)
    renderSaved()
  end)
end
renderSaved()

views.showNotes.setChecked(state.showNotes)
views.showNotes.setOnCheckedChangeListener(function(_, checked)
  state.showNotes = checked
  State.setShowNotes(checked)
  for _, row in pairs(homeRows) do row.note.setVisibility(checked and VISIBLE or GONE) end
  renderSaved()
end)

local navigation = Navigation.bind(views.bottomNav, views.rail, {
  { label = res.string.home_tab, icon = "section_home", view = views.homePage },
  { label = res.string.saved_tab, icon = "section_saved", view = views.savedPage },
  { label = res.string.settings_tab, icon = "section_settings", view = views.settingsPage },
}, state.page, State.setPage)

-- The Activity handles rotation without replacing this view tree. Only the navigation
-- component changes when the window crosses the breakpoint; pages keep their own views.
function onConfigurationChanged(configuration)
  navigation.updateWidth(configuration.screenWidthDp)
end
onConfigurationChanged(activity.getResources().getConfiguration())

activity.addOnBackPressedCallback(function()
  if navigation.currentPage() == Navigation.HOME then
    activity.finish()
  else
    navigation.selectPage(Navigation.HOME)
  end
end)
