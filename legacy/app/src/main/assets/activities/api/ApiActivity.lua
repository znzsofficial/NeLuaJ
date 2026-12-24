require "mods.bootstrap"
import "android.content.ClipData"
import "android.content.Context"
import "android.graphics.drawable.ColorDrawable"
import "android.view.View"
import "android.widget.ArrayAdapter"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "com.google.android.material.snackbar.Snackbar"
this.dynamicColor()

local Lookup = require "mods.ui.LookupStyle"
local S, colors = res.string, this.themeUtil
local argument, initialQuery = ...
local dexPath = type(argument) == "string" and argument:match("^dex:(.+)$") or nil
local includeNested = argument == true
local scopeChoices = { S.api_scope_top, S.api_scope_nested }
local openClassId = 1
local views = {}
local content = loadlayout(res.layout.api_main, views)
local classes, displayed, generation, job = nil, {}, 0, nil

activity.setTitle(dexPath and S.api_dex_index or S.api_title)
activity.setContentView(content)
activity.getSupportActionBar()
  .setElevation(0)
  .setBackgroundDrawable(ColorDrawable(colors.getColorBackground()))
  .setDisplayHomeAsUpEnabled(true)
require("mods.utils.SystemBars").apply(activity.getWindow(), colors.getColorBackground())

local function showStatus(message, retry)
  views.status.setText(message)
  views.retry.setVisibility(retry and 0 or 8)
end

local function render(rows, query)
  displayed = rows
  local adapter = ArrayAdapter(activity, R.layout.item_check)
  for _, name in ipairs(rows) do adapter.add(name) end
  views.clist.setAdapter(adapter)
  showStatus(#rows > 0 and S.api_class_count:format(#rows)
    or (query ~= "" and S.search_no_result or S.api_no_classes))
end

local function nextRequest()
  generation = generation + 1
  if job then job.cancel() job = nil end
  return generation
end

local function search()
  local catalog = classes
  if not catalog then return end
  local request = nextRequest()
  local query = tostring(views.edit.text or ""):lower():gsub("%$", ".")
  if query == "" then render(catalog, query) return end
  showStatus(S.api_searching)
  displayed = {}
  views.clist.setAdapter(ArrayAdapter(activity, R.layout.item_check))
  job = xTask(function()
    local rows = {}
    for _, name in ipairs(catalog) do
      if name:lower():gsub("%$", "."):find(query, 1, true) then rows[#rows + 1] = name end
    end
    return rows
  end, function(rows)
    if generation ~= request or activity.isFinishing() or activity.isDestroyed() then return end
    job = nil
    if rows then render(rows, query) else showStatus(S.api_index_failed, true) end
  end, "default")
end

local function loadCatalog()
  local request = nextRequest()
  local nested = includeNested
  classes, displayed = nil, {}
  views.clist.setAdapter(ArrayAdapter(activity, R.layout.item_check))
  if not dexPath then views.scope.setText(scopeChoices[nested and 2 or 1]) end
  showStatus(S.api_loading)
  job = xTask(function()
    local source
    if dexPath then
      source = ClassesNames.reader.readDexTopClassesChecked(dexPath)
    else
      local reader = ClassesNames.reader
      source = nested and reader.getAllNames() or reader.getAllTopNames()
    end
    local names = {}
    for i = 0, #source - 1 do names[#names + 1] = tostring(source[i]) end
    return names
  end, function(names)
    if generation ~= request or activity.isFinishing() or activity.isDestroyed() then return end
    job = nil
    if not names then showStatus(S.api_index_failed, true) return end
    classes = names
    search()
  end, "io")
end

local function copyClass(name)
  local clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
  clipboard.setPrimaryClip(ClipData.newPlainText(S.api_title, name))
  Snackbar.make(content, S.copy_success, Snackbar.LENGTH_SHORT).show()
end

local function openClass(name)
  name = tostring(name or ""):match("^%s*(.-)%s*$")
  if name ~= "" then activity.newActivity(activity.getLuaPath("activities/api/sub/main"), { name, true }) end
end

if dexPath then
  views.scope.setVisibility(View.GONE)
  views.dexName.setText(dexPath:match("[^/]+$") or dexPath)
  views.dexName.setVisibility(View.VISIBLE)
else
  views.scope.onClick = function()
    Lookup.choose(S.lookup_scope, scopeChoices, includeNested and 2 or 1, function(index)
      includeNested = index == 2
      loadCatalog()
    end)
  end
end
views.retry.onClick = loadCatalog
Lookup.bindSearch(views.edit, views.clearQuery, search)
views.clist.onItemLongClick = function(_, _, position)
  local name = displayed[position + 1]
  if name then copyClass(name) end
  return true
end
views.clist.onItemClick = function(_, _, position)
  local name = displayed[position + 1]
  if not name then return true end
  if dexPath then
    -- A DEX index cannot describe the installed runtime class with the same name.
    MaterialAlertDialogBuilder(activity).setTitle(S.api_dex_index).setMessage(name)
      .setPositiveButton(S.copy, function() copyClass(name) end)
      .setNegativeButton(android.R.string.cancel, nil).show()
  else
    openClass(name)
  end
  return true
end

function onCreateOptionsMenu(menu)
  if not dexPath then menu.add(0, openClassId, 0, S.api_open_class).setShowAsAction(0) end
end

function onOptionsItemSelected(item)
  local id = item.getItemId()
  if id == android.R.id.home then activity.finish() return true end
  if id ~= openClassId then return false end
  local fields = {}
  MaterialAlertDialogBuilder(activity).setTitle(S.input_class)
    .setView(loadlayout(res.layout.dialog_fileinput, fields))
    .setPositiveButton(android.R.string.ok, function() openClass(fields.file_name.text) end)
    .setNegativeButton(android.R.string.cancel, nil).show()
  return true
end

function onResult(_, text)
  if type(text) ~= "string" then return end
  views.edit.setText(text)
  views.edit.setSelection(views.edit.getText().length())
end

function onDestroy() nextRequest() end
if type(initialQuery) == "string" then onResult(nil, initialQuery) end
loadCatalog()
