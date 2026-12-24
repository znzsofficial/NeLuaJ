-- Locale contracts are tested without loading an Android page or executing user projects.
local assets = ASSETS or "legacy/app/src/main/assets/"
local function read(path)
  local handle = assert(io.open(assets .. path, "rb"))
  local text = handle:read("*a")
  handle:close()
  return text
end
local function locale(name)
  local env, seen = {}, {}
  assert(load(read("res/string/init.lua"), "@string/init.lua", "t", env))()
  local text = read("res/string/" .. name .. ".lua")
  for key in ("\n" .. text):gmatch("\n([%a_][%w_]*)%s*=") do
    assert(not seen[key], name .. " duplicate translation: " .. key)
    seen[key] = true
  end
  local chunk = assert(load(text, "@" .. name .. ".lua", "t", env))
  chunk()
  return env
end
local zh, en, ja = locale("zh"), locale("en"), locale("ja")
local creationLocales = {
  zh = zh, en = en, ja = ja, ["zh-rTW"] = locale("zh-rTW"), ["zh-rHK"] = locale("zh-rHK"),
}
for language, strings in pairs(creationLocales) do
  for _, key in ipairs({ "analysis_import_loading", "analysis_import_empty", "analysis_import_failed",
    "analysis_import_select", "api_select_query_text", "copy_success", "logs_cleared", "please_install_qq" }) do
    assert(type(strings[key]) == "string" and strings[key] ~= "", language .. " missing state text: " .. key)
  end
end
local function formats(text)
  local result = {}
  for token in text:gsub("%%%%", ""):gmatch("%%[-+ #0]*%d*%.?%d*([cdiouxXeEfgGqs])") do
    result[#result + 1] = token
  end
  return table.concat(result, ",")
end
for key, value in pairs(zh) do
  assert(type(en[key]) == "string" and en[key] ~= "", "Missing English locale: " .. key)
  assert(formats(value) == formats(en[key]), "Format contract differs: " .. key)
  assert(type(ja[key]) == "string" and ja[key] ~= "", "Missing Japanese locale: " .. key)
  assert(formats(value) == formats(ja[key]), "Japanese format contract differs: " .. key)
end
for key in pairs(en) do assert(type(zh[key]) == "string", "Missing Chinese locale: " .. key) end
for key in pairs(ja) do assert(type(zh[key]) == "string", "Unexpected Japanese locale key: " .. key) end
for _, command in ipairs({ "http://127.0.0.1:8765/mcp", "adb pair", "adb connect",
    "adb forward tcp:8765 tcp:8765", "Authorization: Bearer", "NELUAJ_MCP_TOKEN" }) do
  assert(ja.mcp_adb:find(command, 1, true), "Missing MCP connection literal: " .. command)
end
print("PASS locale keys, printf arguments and Japanese MCP connection literals")

for _, path in ipairs({
  "activities/home/ProjectsPage.lua", "activities/home/ConversationsPage.lua",
  "activities/home/HelpPage.lua", "activities/help/HelpActivity.lua", "mods/help/DocList.lua",
  "activities/home/HomeActivity.lua", "activities/main/CreateProject.lua",
  "activities/main/MainActivity.lua", "activities/main/TabletMode.lua", "res/layout/new_project.lua",
  "activities/projectcreate/Layout.lua", "activities/projectcreate/Preview.lua",
  "activities/projectcreate/CreateProjectActivity.lua",
  "mods/mcp/ServerUi.lua", "mods/mcp/ProjectPickerUi.lua",
  "activities/main/Actions.lua", "activities/layouthelper/LayoutHelperActivity.lua",
  "activities/layouthelper/LayoutHelperActivity$screen.lua", "activities/layouthelper/LayoutEditSession.lua",
}) do
  local text = read(path)
  local isCreation = path == "res/layout/new_project.lua" or path:find("activities/projectcreate/", 1, true)
  local isConnection = path:find("mods/mcp/", 1, true)
  for _, pattern in ipairs({ "res%.string%.([%a_][%w_]*)", "S%.([%a_][%w_]*)" }) do
    for key in text:gmatch(pattern) do
      assert(type(zh[key]) == "string" and type(en[key]) == "string", path .. " missing locale: " .. key)
      if isCreation or isConnection then
        for language, strings in pairs(creationLocales) do
          assert(type(strings[key]) == "string" and strings[key] ~= "", path .. " missing " .. language .. ": " .. key)
          assert(formats(strings[key]) == formats(zh[key]), path .. " format differs in " .. language .. ": " .. key)
        end
      end
    end
  end
end
print("PASS creation and MCP UI keys resolve in all five languages")

for _, name in ipairs({ "zh-rTW", "zh-rHK" }) do
  local strings = creationLocales[name]
  for key, value in pairs(zh) do
    if key:match("^layout_helper_") then
      assert(type(strings[key]) == "string" and strings[key] ~= "", name .. " missing layout helper locale: " .. key)
      assert(formats(value) == formats(strings[key]), name .. " layout helper format differs: " .. key)
    end
  end
  for _, command in ipairs({ "http://127.0.0.1:8765/mcp", "adb pair", "adb connect",
      "adb forward tcp:8765 tcp:8765", "Authorization: Bearer", "NELUAJ_MCP_TOKEN" }) do
    assert(strings.mcp_adb:find(command, 1, true), name .. " missing MCP connection literal: " .. command)
  end
end
print("PASS the layout helper has no missing labels in other shipped locale scripts")

for _, key in ipairs({ "editor_tree_view", "editor_directory_view", "editor_file_panel", "editor_file_options",
    "editor_path_ancestors", "editor_current_directory", "editor_storage_root", "editor_file_create_action",
    "editor_reveal_file", "editor_reveal_unavailable", "editor_tree_expand", "editor_tree_collapse", "editor_tree_root",
    "editor_file_destination", "editor_paste_here", "editor_new_child_folder", "editor_new_child_file",
    "editor_new_sibling_folder", "editor_new_sibling_file", "file_cut", "file_paste", "file_copy_ok",
    "file_paste_ok", "file_cut_pending", "file_copy_incomplete", "file_clipboard_empty" }) do
  for language, strings in pairs(creationLocales) do
    assert(type(strings[key]) == "string" and strings[key] ~= "", language .. " missing browser label: " .. key)
    assert(formats(strings[key]) == formats(zh[key]), language .. " browser format differs: " .. key)
  end
end

package.path = assets .. "?.lua;" .. package.path
local templates = require("mods.project.templates.Registry").list()
local ids = setmetatable({}, { __index = function(_, key) return key end })
luajava = { bindClass = function(name)
  if name == "com.google.android.material.R" then return { style = ids } end
  if name == "android.graphics.drawable.GradientDrawable" then
    return function() return setmetatable({}, { __index = function() return function() end end }) end
  end
  return name
end }
this = { themeUtil = setmetatable({}, { __index = function() return function() return 1 end end }),
  dpToPx = function(value) return value end }
for name, strings in pairs(creationLocales) do
  for _, template in ipairs(templates) do
    for _, key in ipairs({ template.titleKey, template.descriptionKey }) do
      assert(type(strings[key]) == "string" and strings[key] ~= "", name .. " missing template label: " .. key)
    end
  end
  -- Use the real selected locale with no language fallback, as the Activity does.
  -- The configuration handlers have their own regression; here build and click every card.
  res = { string = setmetatable(strings, { __index = function(_, key) error(name .. " missing creation label: " .. key) end }),
    layout = { new_project = { "ScrollView", { "LinearLayout" } } } }
  package.loaded["activities.projectcreate.Layout"] = nil
  package.loaded["activities.projectcreate.Preview"] = nil
  local Layout = require "activities.projectcreate.Layout"
  local picked = {}
  local layout = Layout.build(templates, function(template) picked[#picked + 1] = template end)
  local function clickCards(node)
    if node.contentDescription and node.onClick then node.onClick() end
    for _, child in ipairs(node) do if type(child) == "table" then clickCards(child) end end
  end
  clickCards(layout)
  assert(#picked == #templates, name .. " must offer every template")
  for index, template in ipairs(templates) do assert(picked[index] == template, name .. " selected wrong template") end
end
print("PASS all template cards build and select using the real zh, zh-rTW, zh-rHK, ja and en resources")
print("ALL-PASS")
