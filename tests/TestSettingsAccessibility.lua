-- Run the actual layout and wiring with Android host doubles, then operate rows.
local assets = ASSETS or "legacy/app/src/main/assets/"
local bindings, layouts, saved, views = {}, {}, {}, {}
local picker
local function widget()
  local v = {children={}}
  return setmetatable(v, {__index=function(_, key)
    if key == "isChecked" then return function() return v.checked == true end end
    if key == "setOnClickListener" then return function(fn) v.onClick=fn end end
    if key == "removeAllViews" then return function() v.children={} end end
    if key == "addView" then return function(child) v.children[#v.children+1]=child end end
    if key == "removeView" then return function(child)
      for index, entry in ipairs(v.children) do
        if entry == child then table.remove(v.children, index); return end
      end
    end end
    if key == "post" then return function(fn) fn() end end
    if key == "requestFocus" then return function() v.focused=true end end
    if key == "performAccessibilityAction" then return function(action) v.accessibilityAction=action end end
    if key == "getResourceId" then return function() return 1 end end
    if key == "setOnDismissListener" then return function(fn) v.onDismiss=fn; return v end end
    if key == "setSingleChoiceItems" then return function(labels, selected, choose)
      picker = { labels=labels, selected=selected, choose=choose, dialog=v }; return v
    end end
    if key == "setNeutralButton" then return function(_, callback) v.reset = callback; return v end end
    return function() return v end
  end})
end
local classes = {}
luajava = {bindClass=function(name)
  if name == "com.nekolaska.widget.SettingsAccessibility" then
    return {bindSwitch=function(row,toggle) bindings[#bindings+1]={row,toggle} end}
  end
  if name == "android.graphics.Color" then
    return {argb=function() return 1 end,alpha=function()return 255 end,red=function()return 0 end,
      green=function()return 0 end,blue=function()return 0 end}
  end
  if name == "com.google.android.material.R" then return {style={Widget_Material3_TextInputLayout_OutlinedBox=1}} end
  if not classes[name] then classes[name]=setmetatable({OnClickListener=function(v)return v end}, {__call=widget}) end
  return classes[name]
end}
_G["import"] = function(name)
  if name == "android.widget.*" then
    for _, suffix in ipairs({"LinearLayout","ScrollView"}) do _G[suffix]=luajava.bindClass("android.widget."..suffix) end
  else
    _G[name:match("[^.]+$")] = luajava.bindClass(name)
  end
end
local strings=setmetatable({function_bar_move_up="Move %s up",function_bar_move_down="Move %s down"},
  {__index=function(_,k)return k end})
res={string=strings,drawable=function(name)return name end}
android={R={attr={selectableItemBackground=1,selectableItemBackgroundBorderless=2},string={ok=1,cancel=2}}}
this={
  themeUtil=setmetatable({}, {__index=function() return function()return 1 end end}),
  getSharedData=function(key,fallback) if key==nil then return saved end; if saved[key]==nil then return fallback end; return saved[key] end,
  setSharedData=function(key,value)
    if (key == "function_tab_text_size" or key == "symbol_bar_text_size") and type(value) == "number" then return false end
    saved[key]=value
    return true
  end,
  dpToPx=function(n)return n end,
  getVersionName=function()return "test" end,
}
activity={obtainStyledAttributes=function()return widget() end}
for _,name in ipairs({
  "android.widget.ScrollView", "android.widget.LinearLayout", "android.widget.FrameLayout",
  "android.widget.SeekBar", "android.widget.CheckBox", "android.widget.Button", "android.widget.TextView",
  "androidx.appcompat.widget.AppCompatImageView", "androidx.appcompat.widget.AppCompatImageButton",
  "android.graphics.Bitmap", "android.graphics.Canvas", "android.graphics.Paint", "android.graphics.drawable.BitmapDrawable",
  "vinx.material.textfield.MaterialTextField", "com.google.android.material.textview.MaterialTextView",
  "com.google.android.material.divider.MaterialDivider", "com.google.android.material.card.MaterialCardView",
  "com.google.android.material.checkbox.MaterialCheckBox",
  "com.google.android.material.materialswitch.MaterialSwitch",
}) do
  package.loaded[name]=luajava.bindClass(name)
  _G[name:match("[^.]+$")]=package.loaded[name]
end
loadlayout=function(node, target)
  target=target or _G
  layouts[#layouts+1]=node
  local function build(n)
    local v=widget(); v.node=n
    views[#views+1]=v
    for key,value in pairs(n) do if type(key)=="string" then v[key]=value end end
    if n.id then target[n.id]=v end
    for i=2,#n do v.children[#v.children+1]=build(n[i]) end
    return v
  end
  return build(node)
end
package.loaded["mods.utils.RunKeyConfig"]={getMode=function()return "off" end,label=function()return "Off" end}
package.loaded["mods.utils.RunWindowConfig"]={getMode=function()return "off" end,label=function()return "Off" end}
package.loaded["mods.utils.EditorUtil"]={notifyPrefsChanged=function()end}
package.loaded["activities.main.TabletMode"]={isLargeScreen=function()return false end}
local FunctionBarConfig = assert(loadfile(assets .. "mods/utils/FunctionBarConfig.lua"))()
package.loaded["mods.utils.FunctionBarConfig"] = FunctionBarConfig
assert(FunctionBarConfig.parseIds("java_editor") == nil, "a retired-only configuration must use the defaults")
assert(table.concat(FunctionBarConfig.getDefaultIds(), ",") ==
  "save,backup,format,analysis_import,api,resource,search,build,create_project,project_settings,help",
  "default toolbar keeps the established editor and project shortcuts")
saved.function_bar = "save\njava_editor\nredo\nbackup"
saved.function_tab_text_size, saved.symbol_bar_text_size = "5", 20
loadlayout(assert(loadfile(assets.."res/layout/setting_layout.lua"))())
assert(FunctionBarItem.node[3].layout_width == "0dp" and FunctionBarItem.node[3].layout_weight == 1,
  "settings text must share the remaining width with its icon, not overflow a match-parent column")
assert(FunctionBarItem.node[3][3].layout_marginTop == "4dp")
local group = layouts[1][2][4]
assert(group.radius == "16dp" and group.layout_marginLeft == "20dp", "home settings keeps the shared gutter and shape scale")
assert(loadfile(assets.."mods/settings/SettingsWiring.lua"))().apply()
assert(FunctionBarItemDesc.text == "save_file · redo · backup", "retired actions must preserve the remaining custom actions and order")
assert(FunctionTabTextSizeItemDesc.text == "14sp" and SymbolBarTextSizeItemDesc.text == "20sp")
assert(#bindings==17, "every settings switch must install the supported native delegate")
assert(SoraLineNumbersItemSwitch.checked and SoraCurrentLineItemSwitch.checked and not SoraCursorAnimationItemSwitch.checked)
assert(SoraScrollFlingItemSwitch.checked and SoraScalableItemSwitch.checked and not SoraOverScrollItemSwitch.checked)
assert(SoraIndentGuidesItemSwitch.checked and SoraBracketsItemSwitch.checked and not SoraUseTabsItemSwitch.checked)
for _,tag in ipairs({"SoraNumber", "SoraFunction", "SoraOperator", "SoraReference"}) do
  assert(_G[tag .. "Item"].onClick.onClick and _G[tag .. "Circle"])
end
for _, pair in ipairs(bindings) do
  local row,toggle=pair[1],pair[2]
  assert(type(row.contentDescription)=="string" and #row.contentDescription>0)
  assert(row.minimumHeight=="48dp")
  local old=toggle.checked
  row.onClick(); assert(toggle.checked~=old, "row click did not toggle the controlled switch")
end
assert(saved.tablet_mode==true and saved.editor_magnifier==false)
assert(saved.sora_line_numbers==false and saved.sora_current_line==false and saved.sora_cursor_animation==true)
assert(saved.sora_scroll_fling==false and saved.sora_scalable==false and saved.sora_over_scroll==true)
assert(saved.sora_indent_guides==false and saved.sora_brackets==false and saved.sora_use_tabs==true)

local scroll = 650
SettingsScroll.getScrollY = function() return scroll end
SettingsScroll.scrollTo = function(_, y) scroll = y end
local function checkSoraChoice(id, key, fallback, index, stored, label)
  local row, summary = _G[id], _G[id .. "Desc"]
  assert(summary.text == fallback)
  row.onClick()
  assert(picker.labels[picker.selected + 1] == fallback and picker.labels[index + 1] == label)
  scroll = 0
  picker.choose(picker.dialog, index)
  picker.dialog.onDismiss()
  assert(scroll == 650)
  assert(saved[key] == stored and summary.text == label)
  row.onClick()
  assert(picker.selected == index)
  picker.dialog.reset()
  assert(saved[key] == nil and summary.text == fallback)
end
checkSoraChoice("SoraLineSpacingItem", "sora_line_spacing", "100%", 4, "150", "150%")
checkSoraChoice("SoraCursorWidthItem", "sora_cursor_width", "2 dp", 2, "3", "3 dp")
checkSoraChoice("SoraBlinkPeriodItem", "sora_blink_period", "500 ms", 0, "0", "sora_always_on")
checkSoraChoice("SoraCompletionDelayItem", "sora_completion_delay", "65 ms", 0, "35", "35 ms")
checkSoraChoice("SoraAdviceItem", "sora_advice", "sora_all_warnings", 0, "0", "sora_errors_only")
EditorTabSpacesItem.onClick()
picker.choose(picker.dialog, 2)
assert(saved.editor_tab_spaces == "8")
picker.dialog.reset()
assert(saved.editor_tab_spaces == nil)

-- Settings and both real bar entry points agree on old, custom and reset sizes.
local functionBar = require("activities.main.FunctionBar")
local symbolBar = require("activities.main.SymbolBar")
local top, bottom = widget(), widget()
local logOpens = 0
local actions = { openLogs = function() logOpens = logOpens + 1 end }
saved.function_bar = saved.function_bar .. "\nlogs"
saved.symbol_bar, saved.symbol_bar_two_rows = "fun\n+\n-\n*", true
functionBar.render(top, actions)
top.children[#top.children].children[1].onClick()
assert(logOpens == 1, "the log shortcut delegates to the editor action")
saved.function_bar = saved.function_bar:gsub("\nlogs$", "")
symbolBar.init(bottom)
assert(top.children[1].children[1].textSize == "14sp", "old 5sp must recover to the readable default")
assert(saved.function_tab_text_size == "5", "reading old settings should not rewrite them")
local firstSymbol = bottom.children[1].children[1]
assert(firstSymbol.text == "fun" and bottom.children[2].children[1].text == "-")
assert(firstSymbol.textSize == "20sp" and firstSymbol.node.layout_height == "wrap",
  "custom symbol text keeps its size and can grow with the system font setting")
local pasted
package.loaded["mods.utils.EditorUtil"].currentFile = function() return "/test/main.lua" end
mLuaEditor = { paste = function(text) pasted = text end }
firstSymbol.onClick()
assert(pasted == "function()")

FunctionTabTextSizeItem.onClick()
assert(picker.labels[1] == "12sp" and picker.labels[#picker.labels] == "24sp" and picker.selected == 2)
picker.choose(picker.dialog, 0)
functionBar.render(top, actions)
assert(saved.function_tab_text_size == "12" and top.children[1].children[1].textSize == "12sp"
  and FunctionTabTextSizeItemDesc.text == "12sp")
SymbolBarTextSizeItem.onClick()
assert(picker.labels[picker.selected + 1] == "20sp")
picker.choose(picker.dialog, 6)
symbolBar.init(bottom)
assert(saved.symbol_bar_text_size == "18" and bottom.children[1].children[1].textSize == "18sp")
SymbolBarTextSizeItem.onClick()
picker.dialog.reset()
symbolBar.init(bottom)
assert(bottom.children[1].children[1].textSize == "14sp" and SymbolBarTextSizeItemDesc.text == "14sp")

bindClass = luajava.bindClass
ps_bar = bottom
local hintBar = widget()
local preselection = require("mods.PreSelection.SelectMain")
assert(preselection.addView("android.view.View", nil, nil, hintBar))
assert(#hintBar.children == 1 and #bottom.children == 2 and hintBar.children[1].children[1].textSize == "14sp",
  "class hints go in the dedicated strip without altering either symbol row")
assert(preselection.allMoveView(hintBar) and #hintBar.children == 0 and #bottom.children == 2)
assert(preselection.addView("android.view.View") and #bottom.children == 3)
assert(preselection.allMoveView() and #bottom.children == 2, "legacy callers can still omit the target")

FunctionBarItem.onClick()
local rows={}
for _,node in ipairs(layouts)do if node[2] and node[2].id=="enabled" then rows[#rows+1]=node end end
assert(#rows>2)
local first=rows[1]
assert(first[2].text=="save_file" and first[2].minHeight=="48dp", "checkbox must carry its visible label")
assert(first[3].layout_width=="48dp" and first[4].layout_height=="48dp")
assert(first[3].src=="s_up" and first[4].src=="s_down")
assert(first[3].enabled==false and first[4].enabled==true)
assert(first[4].contentDescription=="Move save_file down")
first[4].onClick()
local after={}
for _,node in ipairs(layouts)do if node[2] and node[2].id=="enabled" then after[#after+1]=node end end
assert(after[#rows+1][2].text=="redo", "reorder did not operate the actual list")
assert(after[#rows+2][2].text=="save_file")
-- Confirm rebuilt control receives keyboard AND accessibility focus.
local focused
for _,v in ipairs(views)do if rawget(v,"focused") then focused=v end end
assert(focused and focused.id=="down" and focused.accessibilityAction==64)
after[#rows+2][3].onClick()
for _,v in ipairs(views)do if rawget(v,"focused") then focused=v end end
assert(focused.id=="enabled" and focused.text=="save_file" and focused.accessibilityAction==64,
  "reaching the boundary must focus the same item's checkbox, not a disabled button")
local function checkSp(node)
  if node.textSize then assert(not tostring(node.textSize):match("dp$"), "dialog text ignores font scaling") end
  for i=2,#node do checkSp(node[i]) end
end
SymbolBarItem.onClick(); CustomApp.onClick()
for _,node in ipairs(layouts)do checkSp(node) end

do
  local projectDir = "/Projects/Alpha"
  local iconExists, canDelete, notification = true, false, nil
  local lock
  local oldBindClass = luajava.bindClass
  luajava.bindClass = function(name)
    if name == "java.io.File" then return function(path)
      return {
        isDirectory = function() return path == projectDir end,
        isFile = function() return path == projectDir .. "/init.lua" or (path == projectDir .. "/icon.png" and iconExists) end,
        delete = function()
          assert(lock == "project-icon" and path == projectDir .. "/icon.png")
          if canDelete then iconExists = false end
          return canDelete
        end,
      }
    end end
    if name == "android.text.TextWatcher" then return function(listener) return listener end end
    if name == "com.google.android.material.snackbar.Snackbar" then return {
      make = function(_, message) notification = message return { show = function() end } end,
    } end
    return oldBindClass(name)
  end
  luajava.kotlinObject = function(name)
    if name == "com.nekolaska.io.AtomicFile" then return {} end
    assert(name == "com.nekolaska.io.FileMutationEngine")
    return {
      tryAcquire = function(owner) lock = owner return "icon-lock" end,
      release = function(token) assert(token == "icon-lock") lock = nil end,
    }
  end
  for _, name in ipairs({ "java.io.File", "java.io.ByteArrayOutputStream", "android.content.Intent", "android.app.Activity",
    "android.graphics.Bitmap", "android.graphics.BitmapFactory", "android.graphics.drawable.ColorDrawable", "android.widget.LinearLayout",
    "android.content.pm.PermissionInfo", "android.text.TextWatcher", "com.google.android.material.snackbar.Snackbar",
    "com.google.android.material.dialog.MaterialAlertDialogBuilder", "vinx.material.textfield.MaterialTextField" }) do
    package.loaded[name] = luajava.bindClass(name)
  end
  local savedProject = {
    ok = true, version = "init-1", diagnostics = {},
    values = { app_name = "Alpha", package_name = "example.alpha", ver_name = "1.0", ver_code = 1,
      min_sdk = 26, target_sdk = 36, debug_mode = false, NeLuaJ_Theme = "", user_permission = {} },
  }
  local conflict = false
  package.loaded["mods.bootstrap"] = true
  package.loaded["mods.utils.SystemBars"] = { apply = function() end }
  package.loaded["mods.utils.ActivityUtil"] = {}
  package.loaded["mods.project.InitLuaUtil"] = {
    open = function() return savedProject end,
    save = function(path, version, fields)
      assert(path == projectDir and version == "init-1")
      if conflict then return { ok = false, code = "busy" } end
      savedProject.values, savedProject.version, savedProject.changed = fields, "init-2", true
      return savedProject
    end,
  }
  this.dynamicColor = function() end
  this.addOnBackPressedCallback = function() end
  activity.getWindow = function() return { setSoftInputMode = function() end } end
  setmetatable(activity, { __call = function(_, props)
    local start = #views
    loadlayout(props.ContentView)
    for index = start + 1, #views do
      local v = views[index]
      v.setText = function(value)
        v.text = value
        local watcher = rawget(v, "watcher")
        if watcher then watcher.afterTextChanged(value) end
      end
      v.getText = function() return rawget(v, "text") or "" end
      v.setEnabled = function(value) v.enabled = value end
      v.setChecked = function(value)
        v.checked = value
        local listener = rawget(v, "listener")
        if listener then listener() end
      end
      v.setOnCheckedChangeListener = function(listener) v.listener = listener end
      v.addTextChangedListener = function(watcher) v.watcher = watcher end
    end
    return { supportActionBar = function() end }
  end })
  res.layout = { project_settings_layout = assert(loadfile(assets .. "res/layout/project_settings_layout.lua"))() }
  assert(loadfile(assets .. "activities/projectsettings/ProjectSettingsActivity.lua"))(projectDir)
  onResume()
  assert(ps_ver_code.layout_width == "match" and ps_target_sdk.layout_width == "match", "long fields stay full width")
  assert(ps_save_status.text == "project_settings_saved" and ps_save.enabled == false)
  ps_debug.setChecked(true)
  assert(ps_save_status.text == "project_settings_unsaved" and ps_save.enabled == true)
  ps_clear_icon.onClick()
  assert(iconExists and notification == "project_icon_remove_failed", "a failed delete must not report a cleared icon")
  canDelete = true
  ps_clear_icon.onClick()
  assert(not iconExists and not ps_clear_icon.enabled and notification == "project_icon_cleared")
  assert(ps_save_status.text == "project_settings_unsaved", "immediate icon edits do not clear init.lua's dirty state")
  conflict = true
  ps_save.onClick()
  assert(ps_save.enabled and ps_debug.checked and notification == "project_init_busy", "a busy save preserves the draft")
  conflict = false
  ps_save.onClick()
  assert(ps_save_status.text == "project_settings_saved" and not ps_save.enabled and savedProject.values.debug_mode)
end
print("ALL-PASS")
