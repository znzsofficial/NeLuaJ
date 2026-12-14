require "mods.bootstrap"
import "android.content.ClipData"
import "android.content.Context"
import "android.view.View"
import "com.androlua.LuaLexer"
import "com.androlua.LuaTokenTypes"
import "com.androlua.adapter.ArrayListAdapter"
import "com.google.android.material.snackbar.Snackbar"
this.dynamicColor()
require("mods.utils.SystemBars").apply(activity.getWindow(), this.themeUtil.getColorBackground())

local clazzList
local path = ...
local table = table
local string = string
local S = res.string
local views = {}
local content = loadlayout(res.layout.fix_layout, views)
local list = views.results
activity.setTitle(S.analysis_import)
activity.setContentView(content)
views.source.setText(S.analysis_import_saved_source:format(tostring(path):match("[^/]+$") or tostring(path)))
local actionBar = activity.getSupportActionBar()
actionBar.setElevation(0)
actionBar.setDisplayHomeAsUpEnabled(true)

local function snack(message)
  Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
end

local function fixImport()
  local file = assert(io.open(path))
  local source, readError = file:read("a")
  file:close()
  -- assert returns all its arguments, including a nil read error.
  assert(source, readError)
  local lexer = LuaLexer(source)
  local names, previous = {}, nil
  while true do
    local token = lexer.advance()
    if not token then break end
    if previous ~= LuaTokenTypes.DOT and token == LuaTokenTypes.NAME then
      names[tostring(lexer.yytext())] = true
    end
    previous = token
  end
  local result = {}
  local allClasses = ClassesNames.reader.getAllTopNames()
  for _, className : allClasses do
    local short = className:match("[^.$]+$")
    if names[short] and not className:find("^org%.luaj%.android%.") then
      result[#result + 1] = className
    end
  end
  table.sort(result, function(a, b)
    local first, second = a:match("[^.$]+$") or a, b:match("[^.$]+$") or b
    if first == second then return a < b end
    return first < second
  end)
  return result
end

local function updateSelection()
  local count = list.getCheckedItemCount()
  views.copySelected.setText(S.analysis_import_copy_count:format(count))
  views.copySelected.setEnabled(count > 0)
end

local function copySelection()
  local buffer = {}
  local checked = list.getCheckedItemPositions()
  for index, className in ipairs(clazzList or {}) do
    if checked and checked.get(index - 1) then buffer[#buffer + 1] = string.format('import "%s"', className) end
  end
  if #buffer == 0 then return end
  local clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
  clipboard.setPrimaryClip(ClipData.newPlainText("import", table.concat(buffer, "\n")))
  snack(S.copy_success)
end

local function showStatus(message, retry)
  views.progress.setVisibility(View.GONE)
  views.status.setText(message)
  views.retry.setVisibility(retry and View.VISIBLE or View.GONE)
end

local analyzing = false
local function analyze()
  if analyzing then return end
  analyzing = true
  views.progress.setVisibility(View.VISIBLE)
  views.status.setText(S.analysis_import_loading)
  views.retry.setVisibility(View.GONE)
  xTask {
    task = fixImport, dispatcher = "io",
    callback = function(classes)
      analyzing = false
      if activity.isFinishing() or activity.isDestroyed() then return end
      if not classes then showStatus(S.analysis_import_failed, true) return end
      if #classes == 0 then showStatus(S.analysis_import_empty) return end
      local ok, err = pcall(function()
        local labels = {}
        for index, name in ipairs(classes) do
          local owner, short = name:match("^(.*)[.$]([^.$]+)$")
          labels[index] = short and (short .. "\n" .. owner) or name
        end
        list.setAdapter(ArrayListAdapter(activity, android.R.layout.simple_list_item_multiple_choice, labels))
      end)
      if not ok then
        print(tostring(err))
        showStatus(S.analysis_import_failed, true)
        return
      end
      clazzList = classes
      views.loading.setVisibility(View.GONE)
      views.copySelected.setVisibility(View.VISIBLE)
      list.setVisibility(View.VISIBLE)
      updateSelection()
      activity.invalidateOptionsMenu()
    end,
  }
end

views.retry.onClick = analyze
views.copySelected.onClick = copySelection
list.onItemClick = updateSelection
analyze()

function onCreateOptionsMenu(menu)
  menu.add(S.logs).setShowAsAction(1)
  if clazzList then
    menu.add(S.invert).setShowAsAction(1)
  end
end

function onOptionsItemSelected(item)
  if item.getItemId() == android.R.id.home then
    activity.finish()
    return
  end
  local title = tostring(item.getTitle())
  if title == S.logs then
    require("mods.utils.ActivityUtil").showLog(activity, snack)
  elseif clazzList and title == S.invert then
    for index = 0, #clazzList - 1 do
      list.setItemChecked(index, not list.isItemChecked(index))
    end
    updateSelection()
  end
end
