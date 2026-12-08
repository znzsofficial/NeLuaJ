require "mods.bootstrap"
import "android.content.ClipData"
import "android.content.Context"
import "android.graphics.drawable.ColorDrawable"
import "android.view.View"
import "android.widget.ArrayAdapter"
import "android.widget.ImageView"
import "android.widget.LinearLayout"
import "android.widget.ScrollView"
import "com.androlua.adapter.LuaAdapter"
import "com.google.android.material.card.MaterialCardView"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "com.google.android.material.snackbar.Snackbar"
import "com.google.android.material.textview.MaterialTextView"
import "activities.api.sub.util"

local name = tostring(... or "")
local S, colors = res.string, this.themeUtil
this.setTheme(R.style.Theme_NeLuaJ_Material3_DynamicColors)
this.dynamicColor()

local views = {}
local content = loadlayout(res.layout.api_sub, views)
activity.setContentView(content)
activity.setTitle(name:match("[^.$]+$") or name)
activity.getSupportActionBar()
  .setElevation(0)
  .setBackgroundDrawable(ColorDrawable(colors.getColorBackground()))
  .setDisplayHomeAsUpEnabled(true)
require("mods.utils.SystemBars").apply(activity.getWindow(), colors.getColorBackground())

function onOptionsItemSelected(item)
  if item.getItemId() ~= android.R.id.home then return false end
  activity.finish()
  return true
end

local ok, classInfo, targetClass = pcall(assignClass, name)
views.packageLabel.setText(name)
local categories = { "aa", "bb", "cc", "dd", "ee", "ff", "gg", "hh" }
if not ok then
  views.status.setText(S.lookup_load_failed)
  views.ed.setEnabled(false)
  for _, key in ipairs(categories) do views[key].setVisibility(View.GONE) end
  return
end

local function snack(message)
  if not activity.isFinishing() and content.isAttachedToWindow() then
    Snackbar.make(content, message, Snackbar.LENGTH_SHORT).show()
  end
end

local function copy(value)
  local clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
  clipboard.setPrimaryClip(ClipData.newPlainText(S.api_title, value))
end

local function splitMember(raw, category)
  if category == "hh" or category == "aa" or category == "dd" then return "", raw end
  local modifier, body = raw:match("^(.* )(%S+)$")
  if not body then return "", raw end
  if category == "bb" or category == "cc" then
    local simple = targetClass.getSimpleName()
    local owner = body:find(simple, 1, true)
    if owner then body = body:sub(owner) end
  elseif category == "ee" then
    body = body:match("[^.]+$") or body
  end
  return modifier, body
end

local function sortedKeys(keys)
  local result = {}
  for key in pairs(keys) do result[#result + 1] = key end
  table.sort(result)
  return result
end

local methodKinds = {}
for _, raw in ipairs(classInfo.cc) do
  local modifiers = splitMember(raw, "cc")
  modifiers = modifiers:gsub("^public%s+", ""):match("^%s*(.-)%s*$")
  if modifiers ~= "" then methodKinds[modifiers] = true end
end
local methodChoices = sortedKeys(methodKinds)
table.insert(methodChoices, 1, S.api_all_methods)

local resourceNames = {}
for _, nested in luajava.iterate(android.R.getClasses()) do
  if #nested.getFields() > 0 then resourceNames[nested.getSimpleName()] = true end
end
local resourceChoices = sortedKeys(resourceNames)

local function setChoices(spinner, items)
  local adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item)
  for _, item in ipairs(items) do adapter.add(item) end
  adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
  spinner.setAdapter(adapter)
end
setChoices(views.spc, methodChoices)
setChoices(views.sph, resourceChoices)

local item = { LinearLayout, orientation = "vertical", layout_height = "wrap", layout_width = "match",
  minHeight = "48dp", paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp", paddingBottom = "8dp",
  { MaterialTextView, id = "memberBody", layout_width = "match", layout_height = "wrap", textSize = "15sp",
    textColor = "?attr/colorOnSurface" },
  { MaterialTextView, id = "memberModifier", layout_width = "match", layout_height = "wrap", textSize = "13sp",
    textColor = "?attr/colorOnSurfaceVariant" },
}

local selected = #classInfo.cc > 0 and "cc" or nil
local methodPosition, resourcePosition = 1, 1
local displayed = {}

local function resourceMembers()
  local kind = resourceChoices[resourcePosition]
  local result = {}
  if not kind then return result end
  local rClass = bindClass("android.R$" .. kind)
  for _, field in luajava.iterate(rClass.getFields()) do
    result[#result + 1] = "android.R." .. kind .. "." .. field.Name
  end
  return result
end

local function render()
  local query = tostring(views.ed.text or ""):lower()
  if selected == "cc" then
    local shortcuts = { set = ".set", get = ".get", is = ".is", add = ".add", li = "listener", bo = "boolean" }
    query = shortcuts[query] or query
  end
  local methodFilter = selected == "cc" and methodPosition > 1 and methodChoices[methodPosition] or nil
  displayed = {}
  local members = selected == "hh" and resourceMembers() or classInfo[selected]
  for _, raw in ipairs(members) do
    local modifiers, body = splitMember(raw, selected)
    local label = modifiers:gsub("^public%s+", ""):match("^%s*(.-)%s*$")
    if (not methodFilter or label == methodFilter)
        and (query == "" or raw:lower():find(query, 1, true) or body:lower():find(query, 1, true)) then
      displayed[#displayed + 1] = { raw = raw, body = body, modifiers = modifiers }
    end
  end
  table.sort(displayed, function(a, b) return a.body:lower() < b.body:lower() end)
  local rows = {}
  for i, entry in ipairs(displayed) do
    rows[i] = { memberBody = entry.body,
      memberModifier = { text = entry.modifiers, visibility = entry.modifiers == "" and View.GONE or View.VISIBLE } }
  end
  views.li.setAdapter(LuaAdapter(activity, rows, item))
  views.status.setText(#rows > 0 and S.lookup_item_count:format(#rows)
    or query ~= "" and S.search_no_result or S.lookup_empty)
end

local function selectCategory(key)
  selected = key
  for _, category in ipairs(categories) do views[category].setChecked(category == key) end
  views.spc.setVisibility(key == "cc" and #methodChoices > 1 and View.VISIBLE or View.GONE)
  views.sph.setVisibility(key == "hh" and #resourceChoices > 1 and View.VISIBLE or View.GONE)
  render()
end

for _, key in ipairs(categories) do
  local available = key == "hh" and #resourceChoices > 0 or #classInfo[key] > 0
  views[key].setVisibility(available and View.VISIBLE or View.GONE)
  views[key].onClick = function() selectCategory(key) end
  if available and not selected then selected = key end
end
views.ed.addTextChangedListener { onTextChanged = render }
views.spc.setOnItemSelectedListener { onItemSelected = function(_, _, index)
  methodPosition = index + 1
  if selected == "cc" then render() end
end }
views.sph.setOnItemSelectedListener { onItemSelected = function(_, _, index)
  resourcePosition = index + 1
  if selected == "hh" then render() end
end }

local detailLayout = { ScrollView, layout_width = "match", layout_height = "wrap",
  { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap", padding = "24dp",
    { MaterialCardView, id = "swatch", layout_height = "32dp", layout_width = "match", radius = "12dp",
      layout_marginBottom = "12dp", visibility = "gone" },
    { ImageView, id = "image", layout_height = "96dp", layout_width = "96dp", layout_gravity = "center",
      layout_marginBottom = "12dp", visibility = "gone" },
    { MaterialTextView, id = "detail", layout_width = "match", layout_height = "wrap", textSize = "14sp",
      textColor = "?attr/colorOnSurface", textIsSelectable = true },
  },
}

local function fieldValue(signature, category, preview)
  local field = signature:match("[^.]+$")
  local kind = category == "hh" and signature:match("^android%.R%.([^.]+)%.") or nil
  local read, value = pcall(function()
    local owner = kind and bindClass("android.R$" .. kind) or targetClass
    return tostring(owner.getField(field).get(nil))
  end)
  if not read then return nil end
  local label = S.parameter_value
  local id = kind and tonumber(value)
  if id then
    label = "ID"
    pcall(function()
      if kind == "color" then
        local color = activity.getColor(id)
        preview.swatch.setCardBackgroundColor(color)
        preview.swatch.setVisibility(View.VISIBLE)
        value, label = ("#%08X"):format(color % 0x100000000), S.resource_color
      elseif kind == "drawable" then
        local image = activity.getDrawable(id)
        if image then
          preview.image.setImageDrawable(image)
          preview.image.setVisibility(View.VISIBLE)
        end
      elseif kind == "string" then
        value, label = tostring(activity.getString(id)), S.resource_string
      end
    end)
  end
  return value, label
end

views.li.onItemLongClick = function(_, _, position)
  local entry = displayed[position + 1]
  if entry then copy(entry.raw) snack(S.copy_success) end
  return true
end
views.li.onItemClick = function(_, _, position)
  local entry = displayed[position + 1]
  if not entry then return true end
  local category = selected
  local preview = {}
  local detail = loadlayout(detailLayout, preview)
  local dialog = MaterialAlertDialogBuilder(activity).setTitle(views[category].getText()).setView(detail)
  local feedback
  local function copyAndNotify(value)
    copy(value)
    feedback = S.copy_success
  end
  dialog.setOnDismissListener(function() if feedback then snack(feedback) end end)
  preview.detail.setText(entry.raw)
  if category == "ee" or category == "hh" then
    local value, label = fieldValue(entry.raw, category, preview)
    preview.detail.setText(entry.raw .. "\n\n" .. (value and (label .. ": " .. value) or S.api_value_unavailable))
    dialog.setPositiveButton(S.copy_field, function() copyAndNotify(entry.raw) end)
    if value then dialog.setNeutralButton(S.copy_value:format(label), function() copyAndNotify(value) end) end
    dialog.setNegativeButton(android.R.string.cancel, nil)
  elseif category == "bb" or category == "cc" or category == "ff" or category == "gg" then
    dialog.setNegativeButton(S.api_copy_signature, function() copyAndNotify(entry.raw) end)
    local methodName = entry.raw:match("([^%.%s(]+)%(")
    if methodName and (category == "bb" or category == "cc") then
      dialog.setNeutralButton(S.api_copy_name, function() copyAndNotify(methodName) end)
    end
    dialog.setPositiveButton(S.api_open_selection, function()
      local first, last = preview.detail.getSelectionStart(), preview.detail.getSelectionEnd()
      if first > last then first, last = last, first end
      if first < 0 or first == last then feedback = S.api_select_query_text return end
      local selectedText = tostring(preview.detail.getText().subSequence(first, last))
      if pcall(bindClass, selectedText) then
        activity.newActivity(activity.getLuaPath("activities/api/sub/main"), { selectedText })
      else
        activity.result({ selectedText })
      end
    end)
  else
    dialog.setPositiveButton(S.copy, function() copyAndNotify(entry.raw) end)
      .setNegativeButton(android.R.string.cancel, nil)
  end
  dialog.show()
  return true
end

if selected then selectCategory(selected) else views.status.setText(S.lookup_empty) end
