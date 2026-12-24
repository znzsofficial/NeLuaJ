require "mods.bootstrap"
import "android.content.ClipData"
import "android.content.Context"
import "android.view.View"
import "android.widget.LinearLayout"
import "android.widget.ImageView"
import "android.graphics.drawable.ColorDrawable"
import "com.google.android.material.textview.MaterialTextView"
import "com.google.android.material.card.MaterialCardView"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
import "com.google.android.material.snackbar.Snackbar"
import "android.widget.ArrayAdapter"

this.dynamicColor()
local Lookup = require "mods.ui.LookupStyle"
local res = res
local table = table
local insert = table.insert
local string = string
local ColorUtil = this.themeUtil
local S = res.string
local views = {}
local content = loadlayout(res.layout.resource_browser, views)
local searchEdit, resourceList = views.searchEdit, views.resourceList

this.setContentView(content)
.setTitle(res.string.resource_browser)
.getSupportActionBar()
.setElevation(0)
.setBackgroundDrawable(ColorDrawable(ColorUtil.getColorBackground()))
.setDisplayShowHomeEnabled(true)
.setDisplayHomeAsUpEnabled(true)

require("mods.utils.SystemBars").apply(
  activity.getWindow(),
  ColorUtil.getColorBackground()
)

function onConfigurationChanged(config)
  local width = tonumber(config.screenWidthDp) or 0
  local scale = tonumber(config.fontScale) or 1
  -- Leave room for two readable labels and their chevrons inside the 16dp gutters.
  local stack = width > 0 and width - 32 < 304 * math.max(1, scale)
  local gap = math.floor(this.dpToPx(8) + 0.5)
  local LayoutParams = LinearLayout.LayoutParams
  views.filters.setOrientation(stack and LinearLayout.VERTICAL or LinearLayout.HORIZONTAL)
  for i, button in ipairs({ views.source, views.kind }) do
    local params = LayoutParams(stack and LayoutParams.MATCH_PARENT or 0, LayoutParams.WRAP_CONTENT, stack and 0 or 1)
    if i == 1 then
      if stack then params.bottomMargin = gap else params.setMarginEnd(gap) end
    end
    button.setLayoutParams(params)
  end
end
onConfigurationChanged(activity.getResources().getConfiguration())

-- 自动扫描所有可用的 R 类
local knownRClasses = {
  -- 系统
  { name = "android",                          class = "android.R" },
  -- 本应用
  { name = "app",                              class = "github.znzsofficial.neluaj.R" },
  -- Material / AppCompat
  { name = "material",                         class = "com.google.android.material.R" },
  { name = "appcompat",                        class = "androidx.appcompat.R" },
  -- AndroidX 组件
  { name = "activity",                         class = "androidx.activity.R" },
  { name = "constraintlayout",                 class = "androidx.constraintlayout.widget.R" },
  { name = "coordinatorlayout",                class = "androidx.coordinatorlayout.R" },
  { name = "core",                             class = "androidx.core.R" },
  { name = "customview",                       class = "androidx.customview.R" },
  { name = "drawerlayout",                     class = "androidx.drawerlayout.R" },
  { name = "draganddrop",                      class = "androidx.draganddrop.R" },
  { name = "dynamicanimation",                 class = "androidx.dynamicanimation.R" },
  { name = "emoji2",                           class = "androidx.emoji2.R" },
  { name = "fragment",                         class = "androidx.fragment.R" },
  { name = "gridlayout",                       class = "androidx.gridlayout.R" },
  { name = "lifecycle",                        class = "androidx.lifecycle.R" },
  { name = "navigation",                       class = "androidx.navigation.R" },
  { name = "navigation.ui",                    class = "androidx.navigation.ui.R" },
  { name = "palette",                          class = "androidx.palette.R" },
  { name = "preference",                       class = "androidx.preference.R" },
  { name = "recyclerview",                     class = "androidx.recyclerview.R" },
  { name = "swiperefreshlayout",               class = "androidx.swiperefreshlayout.R" },
  { name = "transition",                       class = "androidx.transition.R" },
  { name = "viewpager",                        class = "androidx.viewpager.R" },
  { name = "viewpager2",                       class = "androidx.viewpager2.R" },
  -- 第三方
  { name = "collapsingtoolbar.subtitle",       class = "com.hendraanggrian.material.subtitlecollapsingtoolbarlayout.R" },
  { name = "lottie",                           class = "com.airbnb.lottie.R" },
  { name = "recyclerview-animators",           class = "jp.wasabeef.recyclerview.R" },
  { name = "fastscroll",                       class = "me.zhanghai.android.fastscroll.R" },
}

local sources = {}
local kinds, currentFields, displayed = {}, {}, {}
local sourceIndex, kindIndex, scanFailed, fieldsFailed = 1, 1, false, false
local scanJob

local function copyText(value)
  local clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
  clipboard.setPrimaryClip(ClipData.newPlainText(res.string.resource_browser, tostring(value)))
end

local function showCopied()
  if not activity.isFinishing() and content.isAttachedToWindow() then
    Snackbar.make(content, res.string.copy_success, Snackbar.LENGTH_SHORT).show()
  end
end

-- 获取 R 类的所有子类名（有字段的）
local function getSubClassNames(rClass)
  local names = {}
  local classes = rClass.getClasses()
  for i = 0, #classes - 1 do
    if #classes[i].getDeclaredFields() > 0 then
      insert(names, classes[i].getSimpleName())
    end
  end
  table.sort(names)
  return names
end

-- 获取某个 R 子类的所有字段
local function getFieldList(rClass, subClassName)
  local fields = {}
  local name = rClass.getName()
  local declaredFields = bindClass(name .. "$" .. subClassName).getFields()
  for i = 0, #declaredFields - 1 do
    local field = declaredFields[i]
    local ok, value = pcall(function() return field.get(nil) end)
    insert(fields, {
      name = tostring(field.Name),
      fullRef = name:gsub("%$", ".") .. "." .. subClassName .. "." .. field.Name,
      value = ok and tostring(value) or nil,
      kind = subClassName,
    })
  end
  table.sort(fields, function(a, b) return a.name < b.name end)
  return fields
end

local function renderFieldList()
  local query = tostring(searchEdit.text or ""):lower()
  local adapter = ArrayAdapter(activity, R.layout.item_check)
  displayed = {}
  for _, field in ipairs(currentFields) do
    if query == "" or field.name:lower():find(query, 1, true) then
      displayed[#displayed + 1] = field
      adapter.add(field.name)
    end
  end
  resourceList.setAdapter(adapter)
  local status = #displayed > 0 and S.lookup_item_count:format(#displayed)
    or query ~= "" and S.search_no_result or S.lookup_empty
  local failed = scanFailed or fieldsFailed
  if failed then status = S.lookup_load_failed end
  if scanJob then status = S.lookup_loading end
  views.status.setText(status)
  views.retry.setVisibility(failed and not scanJob and View.VISIBLE or View.GONE)
end

local function refreshFieldList()
  local kind = kinds[kindIndex]
  local ok, fields = true, {}
  if kind then ok, fields = pcall(getFieldList, sources[sourceIndex].rClass, kind) end
  fieldsFailed, currentFields = not ok, ok and fields or {}
  views.kind.setText(kind and (S.resource_type .. ": " .. kind) or S.resource_type)
  renderFieldList()
end

local function selectSource(index)
  local kind = kinds[kindIndex]
  sourceIndex, kindIndex = index, 1
  local source = sources[index]
  local ok, names = pcall(getSubClassNames, source.rClass)
  kinds = ok and names or {}
  for i, name in ipairs(kinds) do
    if name == kind then kindIndex = i break end
  end
  views.source.setText(S.resource_source .. ": " .. source.name)
  views.kind.setEnabled(#kinds > 0)
  if not ok then
    fieldsFailed, currentFields = true, {}
    views.kind.setText(S.resource_type)
    renderFieldList()
    return
  end
  refreshFieldList()
end

-- 详情弹窗
local function showFieldDetail(fieldInfo)
  local detail = {}
  local detailLayout = {
    LinearLayout,
    orientation = "vertical",
    layout_width = "match",
    layout_height = "wrap",
    padding = "20dp",
    {
      MaterialCardView,
      id = "colorPreview",
      layout_height = "28dp",
      layout_width = "match",
      visibility = "gone",
    },
    {
      ImageView,
      id = "drawablePreview",
      layout_height = "88dp",
      layout_width = "88dp",
      layout_gravity = "center",
      visibility = "gone",
    },
    {
      MaterialTextView,
      id = "detailText",
      textSize = "15sp",
      padding = "6dp",
      textIsSelectable = true,
    },
  }

  local dialog = MaterialAlertDialogBuilder(this)
  dialog.setTitle(fieldInfo.name)
  dialog.setView(loadlayout(detailLayout, detail))

  local valueLabel = "ID"
  local displayValue = fieldInfo.value or S.lookup_load_failed
  local suffix = ""

  -- 根据子类类型做特殊展示
  if fieldInfo.kind == "color" and fieldInfo.value then
    try
      local colorValue = activity.getColor(tonumber(fieldInfo.value))
       displayValue = ("#%08X"):format(colorValue % 0x100000000)
      detail.colorPreview.setCardBackgroundColor(colorValue)
      detail.colorPreview.setVisibility(View.VISIBLE)
      valueLabel = res.string.resource_color
     catch
    end
  elseif fieldInfo.kind == "drawable" and fieldInfo.value then
    try
      local drawable = activity.getDrawable(tonumber(fieldInfo.value))
      if drawable then
        detail.drawablePreview.setImageDrawable(drawable)
        detail.drawablePreview.setVisibility(View.VISIBLE)
        displayValue = fieldInfo.fullRef
        valueLabel = res.string.resource_drawable
      end
     catch
    end
  elseif fieldInfo.kind == "string" and fieldInfo.value then
    try
      displayValue = tostring(activity.getResources().getString(tonumber(fieldInfo.value)))
      valueLabel = res.string.resource_string
     catch
    end
  elseif fieldInfo.kind == "dimen" and fieldInfo.value then
    try
      displayValue = tostring(activity.getResources().getDimension(tonumber(fieldInfo.value)))
      valueLabel = res.string.resource_dimen
      suffix = " px"
     catch
    end
  end

  detail.detailText.setText(fieldInfo.fullRef .. "\n\n" .. valueLabel .. ": " .. displayValue .. suffix)

  local copied = false
  dialog.setPositiveButton(res.string.copy_field, function()
    copyText(fieldInfo.fullRef)
    copied = true
  end)
  if fieldInfo.value then
    dialog.setNeutralButton(string.format(res.string.copy_value, valueLabel), function()
      copyText(displayValue)
      copied = true
    end)
  end
  dialog.setNegativeButton(android.R.string.cancel, nil)
  dialog.setOnDismissListener(function()
    if copied then showCopied() end
  end)
  dialog.show()
end

-- 异步扫描所有可用的 R 类
local function scanRClasses()
  local result = {}
  for _, entry in ipairs(knownRClasses) do
    try
      local cls = luajava.bindClass(entry.class)
      if cls and #cls.getClasses() > 0 then
        insert(result, { name = entry.name, rClass = cls })
      end
     catch
    end
  end
  return result
end

local function loadSources()
  if scanJob then return end
  views.source.setEnabled(false)
  views.kind.setEnabled(false)
  views.status.setText(S.lookup_loading)
  views.retry.setVisibility(View.GONE)
  scanJob = xTask(scanRClasses, function(scanned)
    scanJob = nil
    if activity.isFinishing() or activity.isDestroyed() then return end
    sources = scanned or {}
    scanFailed = #sources == 0
    views.source.setEnabled(not scanFailed)
    if scanFailed then renderFieldList() else selectSource(1) end
  end, "default")
end

views.source.onClick = function()
  local labels = {}
  for i, source in ipairs(sources) do labels[i] = source.name end
  Lookup.choose(S.resource_source, labels, sourceIndex, selectSource)
end
views.kind.onClick = function()
  Lookup.choose(S.resource_type, kinds, kindIndex, function(index)
    kindIndex = index
    refreshFieldList()
  end)
end
views.retry.onClick = function()
  if scanFailed then loadSources() else selectSource(sourceIndex) end
end
Lookup.bindSearch(searchEdit, views.clearQuery, renderFieldList)

-- 列表点击
resourceList.onItemClick = function(_, _, position)
  local field = displayed[position + 1]
  if field then showFieldDetail(field) end
  return true
end

-- 长按复制
resourceList.onItemLongClick = function(_, _, position)
  local field = displayed[position + 1]
  if field then copyText(field.fullRef) showCopied() end
  return true
end

loadSources()

function onOptionsItemSelected(m)
  if m.getItemId() == android.R.id.home
    activity.finish()
  end
end
