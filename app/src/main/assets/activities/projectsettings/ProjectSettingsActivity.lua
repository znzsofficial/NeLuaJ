---@diagnostic disable: undefined-global
require "mods.bootstrap"
import "java.io.File"
import "java.io.ByteArrayOutputStream"
import "android.content.Intent"
import "android.app.Activity"
import "android.graphics.Bitmap"
import "android.graphics.BitmapFactory"
import "android.graphics.drawable.ColorDrawable"
import "android.widget.LinearLayout"
import "android.content.pm.PermissionInfo"
import "android.text.TextWatcher"
import "com.google.android.material.snackbar.Snackbar"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "vinx.material.textfield.MaterialTextField"

local InitConfig = require "mods.project.InitLuaUtil"
local ActivityUtil = require "mods.utils.ActivityUtil"
local BrowserFileOps = require "mods.files.BrowserFileOps"
local AtomicFile = luajava.kotlinObject("com.nekolaska.io.AtomicFile")

this.dynamicColor()
local res = res
local ColorUtil = this.themeUtil
local barColor = ColorUtil.getColorBackground()
local MDC_R = luajava.bindClass "com.google.android.material.R"

local argument, fromEditor = ...
local projectDir = tostring(argument or "")
if projectDir == "" then
  pcall(function()
    local name = Bean.Project.this_project
    if name and name ~= "" then
      projectDir = Bean.Path.app_root_pro_dir .. "/" .. name
    end
  end)
end

activity {
  title = res.string.project_settings,
  ContentView = res.layout.project_settings_layout,
}
  .supportActionBar {
    Elevation = 0,
    BackgroundDrawable = ColorDrawable(barColor),
    DisplayShowTitleEnabled = true,
    DisplayHomeAsUpEnabled = true,
  }

-- 顶栏是 background，底部保存条是 surface。
activity.getWindow().setSoftInputMode(0x10)
require("mods.utils.SystemBars").apply(
  activity.getWindow(),
  barColor,
  ColorUtil.getColorSurface()
)

local function snack(msg)
  pcall(function()
    Snackbar.make(ps_save, tostring(msg), Snackbar.LENGTH_SHORT).show()
  end)
end

local ProjectTheme = require "mods.utils.ProjectTheme"
local THEME_OPTIONS = ProjectTheme.OPTIONS
local selectedThemeValue = ProjectTheme.DEFAULT
local permissions = {} -- Ordered names; platform permissions use their short form.
local permCatalogCache -- { { name=, full=, label= }, ... }
local updatingForm, refreshSaveState = false, nil

local function themeLabel(opt)
  return ProjectTheme.displayLabel(opt, res)
end

local function findThemeOpt(value)
  return ProjectTheme.find(value)
end

local function refreshThemeUi()
  local opt = findThemeOpt(selectedThemeValue)
  local label = opt and themeLabel(opt) or (res.string.project_theme_custom or selectedThemeValue)
  pcall(function()
    ps_theme_label.setText(label)
    ps_theme_value.setText(selectedThemeValue)
  end)
end

local function permListHas(name)
  for _, p in ipairs(permissions) do
    if p == name then return true end
  end
  return false
end

-- 对齐 PermissionHelper.isSystemPermission：signature 级不展示
local function isSignaturePermission(fullName)
  local ok, result = pcall(function()
    local pm = activity.getPackageManager()
    local info = pm.getPermissionInfo(fullName, 0)
    local base
    local okGet = pcall(function()
      base = info.getProtection() -- API 28+
    end)
    if not okGet or base == nil then
      local level = tonumber(tostring(info.protectionLevel)) or 0
      base = level - math.floor(level / 16) * 16 -- 低 4 位
    end
    local SIG = PermissionInfo.PROTECTION_SIGNATURE or 2
    return base == SIG
  end)
  return ok and result == true
end

local function permissionDisplayName(fullName)
  local ok, label = pcall(function()
    local pm = activity.getPackageManager()
    local info = pm.getPermissionInfo(fullName, 0)
    return tostring(info.loadLabel(pm))
  end)
  if ok and label and label ~= "" then return label end
  return fullName
end

-- 对齐 PermissionHelper.getPermissions：反射 Manifest.permission + MANAGE_EXTERNAL_STORAGE
local function buildPermissionCatalog()
  if permCatalogCache then return permCatalogCache end
  local list = {}
  local seen = {}
  pcall(function()
    local clazz = luajava.bindClass("android.Manifest$permission")
    local fields = clazz.getDeclaredFields()
    local n = fields.length
    for i = 0, n - 1 do
      local field = fields[i]
      pcall(function()
        local full = tostring(field.get(nil))
        local name = InitConfig.normalizePermission(full)
        if not name or seen[name] or isSignaturePermission(full) then return end
        seen[name] = true
        list[#list + 1] = {
          name = name,
          full = full,
          label = permissionDisplayName(full),
        }
      end)
    end
  end)
  -- 与 Helper 一致：额外加入 MANAGE_EXTERNAL_STORAGE（不一定在 Manifest.permission 字段里）
  if not seen["MANAGE_EXTERNAL_STORAGE"] then
    list[#list + 1] = {
      name = "MANAGE_EXTERNAL_STORAGE",
      full = "android.permission.MANAGE_EXTERNAL_STORAGE",
      label = permissionDisplayName("android.permission.MANAGE_EXTERNAL_STORAGE"),
    }
  end
  table.sort(list, function(a, b)
    return a.name < b.name
  end)
  -- 反射失败时的兜底常用列表
  if #list == 0 then
    local fallback = {
      "INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE",
      "WRITE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
      "CAMERA", "RECORD_AUDIO", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION",
      "VIBRATE", "READ_PHONE_STATE", "POST_NOTIFICATIONS", "FOREGROUND_SERVICE", "WAKE_LOCK",
    }
    for _, name in ipairs(fallback) do
      list[#list + 1] = {
        name = name,
        full = "android.permission." .. name,
        label = name,
      }
    end
  end
  permCatalogCache = list
  return list
end

local function refreshPermSummary()
  local text
  if #permissions == 0 then
    text = res.string.project_permissions_empty
  else
    text = table.concat(permissions, "\n")
  end
  pcall(function() ps_perm_summary.setText(text) end)
end

local iconPath = projectDir .. "/icon.png"
local iconBusy = false
local function refreshIconControls()
  ps_pick_icon.setEnabled(not iconBusy)
  ps_clear_icon.setEnabled(not iconBusy and File(iconPath).isFile())
end

local function refreshIcon()
  refreshIconControls()
  pcall(function()
    local size = this.dpToPx(56)
    local iconFile = File(iconPath)
    if iconFile.isFile() then
      local bmp = BitmapFactory.decodeFile(iconFile.getAbsolutePath())
      if bmp then
        ps_icon.setImageBitmap(bmp)
        return
      end
    end
    local d = res.drawable("android_studio", ColorUtil.getColorSecondary())
    if d then
      d.setBounds(0, 0, size, size)
      ps_icon.setImageDrawable(d)
    end
  end)
end

local function encodeIcon(uri)
  local input = activity.getContentResolver().openInputStream(uri)
  if not input then return end
  local decoded, bmp = pcall(function() return BitmapFactory.decodeStream(input) end)
  pcall(function() input.close() end)
  if not decoded or not bmp then return end
  local out = ByteArrayOutputStream()
  if bmp.compress(Bitmap.CompressFormat.PNG, 100, out) then return out.toByteArray() end
end

local function publishIcon(png)
  return BrowserFileOps.withWriteToken("project-icon", function()
    if not File(projectDir).isDirectory() then return false end
    AtomicFile.replaceBytesOrThrow(iconPath, png)
    return true
  end)
end

local function showThemePicker()
  local labels = {}
  local checked = 0
  for i, opt in ipairs(THEME_OPTIONS) do
    labels[i] = themeLabel(opt)
    if opt.value == selectedThemeValue then checked = i - 1 end
  end
  -- 自定义主题：若不在列表中，追加一项
  local customExtra = nil
  if not findThemeOpt(selectedThemeValue) and selectedThemeValue and selectedThemeValue ~= "" then
    customExtra = selectedThemeValue
    labels[#labels + 1] = res.string.project_theme_custom .. ": " .. selectedThemeValue
    checked = #labels - 1
  end

  MaterialAlertDialogBuilder(this)
    .setTitle(res.string.project_theme)
    .setSingleChoiceItems(labels, checked, function(_, which)
      checked = which
    end)
    .setPositiveButton(android.R.string.ok, function()
      local idx = checked + 1
      if customExtra and idx == #labels then
        selectedThemeValue = customExtra
      else
        local opt = THEME_OPTIONS[idx]
        if opt then selectedThemeValue = opt.value end
      end
      refreshThemeUi()
      refreshSaveState()
    end)
    .setNegativeButton(android.R.string.cancel, nil)
    .show()
end

local showAddPermission -- forward decl

local function applyPermissionChecks(entries, checked)
  local nextList, selected = {}, {}
  for i, entry in ipairs(entries) do
    if checked[i] then selected[entry.name] = true end
  end
  -- Keep the order of existing entries, including when OK changes nothing.
  local function keep(name)
    if selected[name] then
      nextList[#nextList + 1] = name
      selected[name] = nil
    end
  end
  for _, name in ipairs(permissions) do keep(name) end
  for _, entry in ipairs(entries) do keep(entry.name) end
  permissions = nextList
  refreshPermSummary()
  refreshSaveState()
end

local function showPermissionEditor()
  local catalog = buildPermissionCatalog()
  -- entry: { name, display }
  local entries = {}
  local checked = {}
  local catalogKeys = {}

  for _, item in ipairs(catalog) do
    catalogKeys[item.name] = true
    local display = item.name
    if item.label and item.label ~= "" and item.label ~= item.full and item.label ~= item.name then
      display = item.name .. "  ·  " .. item.label
    end
    entries[#entries + 1] = { name = item.name, display = display }
    checked[#entries] = permListHas(item.name)
  end

  -- 用户已有、但不在系统目录中的自定义权限：始终展示且默认勾选（取消勾选才会删除）
  for _, p in ipairs(permissions) do
    if not catalogKeys[p] then
      local tag = res.string.project_theme_custom
      entries[#entries + 1] = {
        name = p,
        display = p .. "  (" .. tag .. ")",
      }
      checked[#entries] = true
    end
  end

  local labels = {}
  for i, e in ipairs(entries) do
    labels[i] = e.display
  end

  MaterialAlertDialogBuilder(this)
    .setTitle(res.string.project_permissions)
    .setMultiChoiceItems(labels, checked, function(_, which, isChecked)
      checked[which + 1] = isChecked
    end)
    .setPositiveButton(android.R.string.ok, function()
      applyPermissionChecks(entries, checked)
    end)
    .setNegativeButton(android.R.string.cancel, nil)
    .setNeutralButton(res.string.project_permissions_add, function()
      applyPermissionChecks(entries, checked)
      showAddPermission()
    end)
    .show()
end

showAddPermission = function()
  local binding = {}
  local dialogView = loadlayout({
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    paddingLeft = "20dp",
    paddingRight = "20dp",
    paddingTop = "8dp",
    paddingBottom = "4dp",
    {
      MaterialTextField,
      id = "perm_input",
      hint = res.string.project_permissions_add_hint,
      layout_width = "match",
      layout_height = "wrap",
      textSize = "14sp",
      TintColor = ColorUtil.getColorPrimary(),
      style = MDC_R.style.Widget_Material3_TextInputLayout_OutlinedBox,
      boxBackgroundMode = 2,
      singleLine = true,
    },
  }, binding)
  MaterialAlertDialogBuilder(this)
    .setTitle(res.string.project_permissions_add)
    .setView(dialogView)
    .setPositiveButton(android.R.string.ok, function()
      local input = tostring(binding.perm_input.text or ""):match("^%s*(.-)%s*$")
      local name = InitConfig.normalizePermission(input:find("%.") and input or input:upper())
      if input == "" then
        snack(res.string.project_permissions_add_hint)
      elseif not name then
        snack(res.string.project_permission_invalid)
      elseif permListHas(name) then
        snack(res.string.project_permissions_exists)
      else
        permissions[#permissions + 1] = name
        refreshPermSummary()
        refreshSaveState()
        snack(res.string.project_permissions_added)
      end
    end)
    .setNegativeButton(android.R.string.cancel, nil)
    .show()
end

-- 校验工程路径
if projectDir == "" or not File(projectDir).isDirectory() then
  snack(res.string.noProject)
  this.finish()
  return
end

local initPath = projectDir .. "/init.lua"
ps_path.setText(projectDir)

local inputViews = {
  app_name = ps_app_name, package_name = ps_package, ver_name = ps_ver_name,
  ver_code = ps_ver_code, min_sdk = ps_min_sdk, target_sdk = ps_target_sdk,
}
local snapshot, sourceLine

local function showStatus(message, line)
  sourceLine = line and line > 0 and line or nil
  ps_init_status.setText(message or "")
  ps_init_status.setVisibility(message and 0 or 8)
  ps_open_init.setText(sourceLine and res.string.project_init_open_line:format(sourceLine) or res.string.project_open_init)
  ps_open_init.setEnabled(File(initPath).isFile())
end

local function displayDocument(loaded)
  updatingForm = true
  snapshot = loaded
  local enabled = loaded.ok
  for _, view in pairs(inputViews) do
    view.setEnabled(enabled)
    view.setError(nil)
  end
  for _, view in ipairs({ ps_theme_pick, ps_perm_edit, ps_perm_add, ps_debug }) do
    view.setEnabled(enabled)
  end
  if not enabled then
    local issue = loaded.issue
    showStatus(res.string.project_init_source_only .. (issue and ("\n" .. issue.detail) or ""), issue and issue.line)
    updatingForm = false
    refreshSaveState()
    return
  end

  local values = loaded.values
  for key, view in pairs(inputViews) do
    local text = tostring(values[key])
    if tostring(view.text or "") ~= text then view.setText(text) end
  end
  ps_debug.setChecked(values.debug_mode)
  selectedThemeValue = values.NeLuaJ_Theme
  permissions = {}
  for i, name in ipairs(values.user_permission) do permissions[i] = name end
  refreshThemeUi()
  refreshPermSummary()

  local details, firstLine = {}, nil
  for _, issue in ipairs(loaded.diagnostics) do
    details[#details + 1] = issue.detail
    if not firstLine and issue.line > 0 then firstLine = issue.line end
  end
  showStatus(#details > 0 and table.concat(details, "\n") or nil, firstLine)
  updatingForm = false
  refreshSaveState()
end

local function reloadForm()
  displayDocument(InitConfig.open(projectDir))
end

local function readForm()
  local fields = { debug_mode = ps_debug.isChecked(), NeLuaJ_Theme = selectedThemeValue, user_permission = permissions }
  for key, view in pairs(inputViews) do fields[key] = tostring(view.text or "") end
  return fields
end

local function hasChanges()
  if not snapshot or not snapshot.ok then return false end
  local fields, values = readForm(), snapshot.values
  for key in pairs(inputViews) do
    if fields[key] ~= tostring(values[key]) then return true end
  end
  local savedPermissions = values.user_permission
  if fields.debug_mode ~= values.debug_mode or fields.NeLuaJ_Theme ~= values.NeLuaJ_Theme
      or #permissions ~= #savedPermissions then
    return true
  end
  for i, permission in ipairs(permissions) do
    if permission ~= savedPermissions[i] then return true end
  end
  return false
end

refreshSaveState = function()
  if updatingForm then return end
  local dirty = hasChanges()
  local label = res.string.project_settings_source_only
  if snapshot and snapshot.ok then
    label = dirty and res.string.project_settings_unsaved or res.string.project_settings_saved
  end
  if tostring(ps_save_status.getText()) ~= label then ps_save_status.setText(label) end
  ps_save.setEnabled(dirty)
end

for _, view in pairs(inputViews) do
  view.addTextChangedListener(TextWatcher {
    beforeTextChanged = function() end, onTextChanged = function() end, afterTextChanged = refreshSaveState,
  })
end
ps_debug.setOnCheckedChangeListener(refreshSaveState)

local function leaveForm(action)
  if not hasChanges() then action() return end
  MaterialAlertDialogBuilder(this)
    .setTitle(res.string.editor_discard_changes)
    .setMessage(res.string.project_init_discard)
    .setPositiveButton(res.string.editor_discard_changes, action)
    .setNegativeButton(android.R.string.cancel, nil)
    .show()
end

local function close()
  leaveForm(function() this.finish() end)
end

function onOptionsItemSelected(item)
  if item.getItemId() ~= android.R.id.home then return false end
  close()
  return true
end
this.addOnBackPressedCallback(close)

refreshIcon()

function onResume()
  if hasChanges() then return end
  local latest = InitConfig.open(projectDir)
  if not snapshot or not latest.ok or not snapshot.ok or latest.version ~= snapshot.version then
    displayDocument(latest)
  end
end

local pickLauncher
pcall(function()
  pickLauncher = this.resultLauncher(function(result)
    if not result then return end
    local resultCode
    pcall(function() resultCode = result.resultCode end)
    if resultCode == nil then pcall(function() resultCode = result.getResultCode() end) end
    if resultCode ~= Activity.RESULT_OK then return end
    local data
    pcall(function() data = result.data end)
    if data == nil then pcall(function() data = result.getData() end) end
    if not data then return end
    local uri
    pcall(function() uri = data.getData() end)
    if not uri or iconBusy then return end
    iconBusy = true
    refreshIconControls()
    local function finishedIcon(png)
      iconBusy = false
      if this.isFinishing() or this.isDestroyed() then return end
      -- Publish with the other foreground project operations, after the IO
      -- job and only while this settings page still owns the destination.
      local saved, reason
      if png then saved, reason = publishIcon(png) end
      refreshIcon()
      snack(saved and res.string.project_icon_updated
        or (reason == "busy" and res.string.project_init_busy or res.string.project_icon_fail))
    end
    local scheduled = pcall(xTask, function()
      local encoded, png = pcall(encodeIcon, uri)
      if encoded then return png end
    end, finishedIcon, "io")
    if not scheduled then finishedIcon() end
  end)
end)

ps_theme_pick.onClick = showThemePicker
ps_perm_edit.onClick = showPermissionEditor
ps_perm_add.onClick = showAddPermission

ps_pick_icon.onClick = function()
  if iconBusy then return end
  if not pickLauncher then
    snack(res.string.not_supported)
    return
  end
  local intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
  intent.addCategory(Intent.CATEGORY_OPENABLE)
  intent.setType("image/*")
  pcall(function() intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) end)
  local launched = pcall(function() pickLauncher.launch(intent) end)
  if not launched then snack(res.string.project_icon_fail) end
end

ps_clear_icon.onClick = function()
  if iconBusy then return end
  local removed, reason = BrowserFileOps.withWriteToken("project-icon", function()
    local icon = File(iconPath)
    if not icon.isFile() then return nil, "missing" end
    return icon.delete()
  end)
  refreshIcon()
  if removed == true then
    snack(res.string.project_icon_cleared)
  elseif reason ~= "missing" then
    snack(reason == "busy" and res.string.project_init_busy or res.string.project_icon_remove_failed)
  end
end

ps_open_init.onClick = function()
  if not File(initPath).isFile() then
    snack(res.string.project_no_init)
    return
  end
  leaveForm(function()
    if fromEditor then
      ActivityUtil.finishWith("open_init", ActivityUtil.initSourcePayload(initPath, sourceLine))
    elseif ActivityUtil.openInitInEditor(projectDir, sourceLine) then
      this.finish()
    else
      snack(res.string.home_open_failed)
    end
  end)
end

ps_save.onClick = function()
  if not hasChanges() then return end
  for _, view in pairs(inputViews) do view.setError(nil) end
  local result = InitConfig.save(projectDir, snapshot.version, readForm())
  if result.ok then
    displayDocument(result)
    snack(result.changed and res.string.save_success or res.string.save_same)
  elseif result.code == "conflict" then
    showStatus(res.string.project_init_stale_title)
    MaterialAlertDialogBuilder(this)
      .setTitle(res.string.project_init_stale_title)
      .setMessage(res.string.project_init_stale_detail)
      .setPositiveButton(res.string.project_init_reload, reloadForm)
      .setNegativeButton(android.R.string.cancel, nil)
      .show()
  elseif result.code == "busy" then
    snack(res.string.project_init_busy)
  else
    local issue = result.issue
    local detail = issue and issue.detail or res.string.save_fail
    showStatus(detail, issue and issue.line)
    local field = issue and inputViews[issue.field]
    if field then
      field.setError(detail)
      field.getEditText().requestFocus()
    else
      snack(detail)
    end
  end
end
