-- 传入 View(Group) 返回菜单标签和对应的属性键。
local insert = table.insert
local sort = table.sort
local instanceof = luajava.instanceof
local bindClass = luajava.bindClass
local ipairs = ipairs
local pairs = pairs
local len = utf8.len
local tostring = tostring
local old_res = old_res
local type = type

import "android.widget.*"
import "androidx.appcompat.widget.*"
local ViewGroup = bindClass "android.view.ViewGroup"
local SpannableString = bindClass "android.text.SpannableString"
local ForegroundColorSpan = bindClass "android.text.style.ForegroundColorSpan"
local StyleSpan = bindClass "android.text.style.StyleSpan"
local Typeface = bindClass "android.graphics.Typeface"
local Spanned = bindClass "android.text.Spanned"

local viewMethods = {
  "•" .. old_res.string.delete,
  "•" .. old_res.string.parent_view,
  "id",
  "layout_width",
  "layout_height",
  "layout_gravity",
  "layout_weight",
  "layout_marginStart",
  "layout_marginEnd",
  "layout_behavior",
  "layout_anchor",
  "layout_anchorGravity",
  "layout_scrollFlags",
  "layout_collapseMode",
  "layout_collapseParallaxMultiplier",
  "layout_goneMarginLeft",
  "layout_goneMarginTop",
  "layout_goneMarginRight",
  "layout_goneMarginBottom",
  "layout_goneMarginStart",
  "layout_goneMarginEnd",
  "onClick",
  "onLongClick",
  "theme",
  "style",
  "styleAttr",
  "styleRes",
  "background",
  "backgroundColor",
  "backgroundResource",
  "gravity",
  "visibility",
  "textAlignment",
  "alpha",
  "layout_margin",
  "layout_marginLeft",
  "layout_marginTop",
  "layout_marginRight",
  "layout_marginBottom",
  "padding",
  "paddingLeft",
  "paddingTop",
  "paddingRight",
  "paddingBottom",
  "paddingStart",
  "paddingEnd",
  "rotation",
  "rotationX",
  "rotationY",
  "elevation",
  "clickable",
  "enabled",
  "strokeColor",
  "strokeWidth",
  "radius",
  "cardElevation",
  "boxBackgroundMode",
}

local viewGroupMethods = {
  "•" .. old_res.string.add,
  "•" .. old_res.string.child_view,
}

local textViewMethods = {
  "text",
  "textColor",
  "textSize",
  "textStyle",
  "singleLine",
  "maxLines",
  "minLines",
  "textAppearance",
  "hint",
  "hintTextColor",
}

local editTextMethods = { "inputType", "imeOptions", "error" }

local imageViewMethods = {
  "src",
  "scaleType",
  "ColorFilter",
  "MaxWidth",
  "MaxHeight",
  "ImageAlpha",
}

local relativeLayoutMethods = {
  "layout_above",
  "layout_alignBaseline",
  "layout_alignBottom",
  "layout_alignEnd",
  "layout_alignLeft",
  "layout_alignParentBottom",
  "layout_alignParentEnd",
  "layout_alignParentLeft",
  "layout_alignParentRight",
  "layout_alignParentStart",
  "layout_alignParentTop",
  "layout_alignRight",
  "layout_alignStart",
  "layout_alignTop",
  "layout_alignWithParentIfMissing",
  "layout_below",
  "layout_centerHorizontal",
  "layout_centerInParent",
  "layout_centerVertical",
  "layout_toEndOf",
  "layout_toLeftOf",
  "layout_toRightOf",
  "layout_toStartOf",
}

local function addMethods(methods, keys)
  for _, key in ipairs(keys) do
    methods[key] = key
  end
end

local function getViewMethods(view)
  local methods = {}
  addMethods(methods, viewMethods)
  if instanceof(view, ViewGroup) then
    addMethods(methods, viewGroupMethods)
    if instanceof(view, LinearLayout) then
      methods.orientation = "orientation"
    end
   elseif instanceof(view, TextView) then
    addMethods(methods, textViewMethods)
    if instanceof(view, EditText) then
      addMethods(methods, editTextMethods)
     else
      methods.ellipsize = "ellipsize"
    end
   elseif instanceof(view, ImageView) then
    addMethods(methods, imageViewMethods)
  end

  local parent = view.getParent()
  if parent and instanceof(parent, AbsoluteLayout) then
    methods.layout_x = "layout_x"
    methods.layout_y = "layout_y"
   elseif parent and instanceof(parent, RelativeLayout) then
    addMethods(methods, relativeLayoutMethods)
  end

  local tag = view.Tag
  for key, value : tag do
    if type(key) == "string" then
      local prefix = key .. " = "
      local text = prefix .. tostring(value)
      local label = SpannableString(text)
      local start, finish = len(prefix), len(text)
      local flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
      label.setSpan(ForegroundColorSpan(ColorPrimary), start, finish, flags)
      label.setSpan(StyleSpan(Typeface.BOLD), start, finish, flags)
      methods[key] = label
    end
  end

  local keys, labels = {}, {}
  for key in pairs(methods) do insert(keys, key) end
  sort(keys, function(left, right)
    return tostring(methods[left]) < tostring(methods[right])
  end)
  for index, key in ipairs(keys) do labels[index] = methods[key] end
  return labels, keys
end

return { getViewMethods = getViewMethods }
