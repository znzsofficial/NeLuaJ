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
local package = package
local S = res.string
local views = {}
local content = loadlayout(res.layout.fix_layout, views)
local list = views.results
activity.setTitle(S.analysis_import)
activity.setContentView(content)
local actionBar = activity.getSupportActionBar()
actionBar.setElevation(0)
actionBar.setDisplayHomeAsUpEnabled(true)

local function snack(message)
  Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
end

local function fixImport()
  ClassesNames.ensure()
  local allClasses = assert(ClassesNames.top_classes, "Class catalog is unavailable")
  local cache = {}
  local function check(filePath, result)
    if cache[filePath] then return end
    cache[filePath] = true
    local file = assert(io.open(filePath))
    local source, readError = file:read("a")
    file:close()
    assert(source, readError)

    for moduleName in source:gmatch('import "([%w%.]+)"') do
      local resolved = package.searchpath(moduleName, filePath)
      if resolved then check(resolved, result) end
    end
    local lexer = LuaLexer(source)
    local names, previous = {}, nil
    while true do
      local token = lexer.advance()
      if not token then break end
      if previous ~= LuaTokenTypes.DOT and token == LuaTokenTypes.NAME then
        names[lexer.yytext()] = true
      end
      previous = token
    end
    for name in pairs(names) do
      local suffix = "[%.$]" .. name .. "$"
      for _, className : allClasses do
        if not cache[className] and className:find(suffix) and not className:find("^org.luaj.android") then
          result[#result + 1] = className
          cache[className] = true
        end
      end
    end
  end
  local result = {}
  check(path, result)
  return result
end

local function showStatus(message)
  views.progress.setVisibility(View.GONE)
  views.status.setText(message)
end

xTask {
  task = fixImport,
  callback = function(classes)
    if activity.isFinishing() or activity.isDestroyed() then return end
    -- xTask logs worker exceptions and delivers nil, distinct from a successful empty result.
    if not classes then
      showStatus(S.analysis_import_failed)
      return
    end
    if #classes == 0 then
      showStatus(S.analysis_import_empty)
      return
    end
    local ok, err = pcall(function()
      list.setAdapter(ArrayListAdapter(activity, android.R.layout.simple_list_item_multiple_choice, classes))
    end)
    if not ok then
      print(tostring(err))
      showStatus(S.analysis_import_failed)
      return
    end
    clazzList = classes
    views.loading.setVisibility(View.GONE)
    list.setVisibility(View.VISIBLE)
    activity.invalidateOptionsMenu()
  end,
}

function onCreateOptionsMenu(menu)
  menu.add(S.logs).setShowAsAction(1)
  if clazzList then
    menu.add(S.invert).setShowAsAction(1)
    menu.add(S.copy).setShowAsAction(1)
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
  elseif clazzList and title == S.copy then
    local buffer = {}
    local checked = list.getCheckedItemPositions()
    for index, className in ipairs(clazzList) do
      if checked and checked.get(index - 1) then buffer[#buffer + 1] = string.format('import "%s"', className) end
    end
    if #buffer == 0 then
      snack(S.analysis_import_select)
      return
    end
    local clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
    clipboard.setPrimaryClip(ClipData.newPlainText("import", table.concat(buffer, "\n")))
    snack(S.copy_success)
  elseif clazzList and title == S.invert then
    for index = 0, #clazzList - 1 do
      list.setItemChecked(index, not list.isItemChecked(index))
    end
  end
end
