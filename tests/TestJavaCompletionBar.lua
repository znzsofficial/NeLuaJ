-- Exercise both completion views without a device or a Java runtime.
package.path = (ASSETS or "legacy/app/src/main/assets/") .. "?.lua;" .. package.path
package.loaded["android.widget.LinearLayout"] = "LinearLayout"
package.loaded["android.widget.TextView"] = "TextView"
android = { R = { attr = { selectableItemBackground = 1 } } }
activity = {
  obtainStyledAttributes = function() return { getResourceId = function() return 99 end } end,
  themeUtil = {
    getColorPrimary = function() return 10 end,
    getColorOnSurface = function() return 20 end,
    getColorOnSurfaceVariant = function() return 30 end,
  },
}
this = { getSharedData = function(key)
  assert(key == "symbol_bar_text_size")
  return "18"
end }
function loadlayout(layout) return layout end
local views, visibility, scrolls = {}, 8, 0
member_choices = {
  removeAllViews = function() views = {} end,
  addView = function(view) views[#views + 1] = view end,
}
member_scroll = {
  setVisibility = function(value) visibility = value end,
  scrollTo = function(x, y)
    assert(x == 0 and y == 0)
    scrolls = scrolls + 1
  end,
}
local bar = require "activities.main.SymbolBar"
local method = { label = "setText(CharSequence)", detail = "void", insert = "setText()", caret = 8 }
local field = { label = "VISIBLE", detail = "int", insert = "VISIBLE" }
local selected
-- LuaEditor keeps the original module strip.
bar.showMembers({"load"}, function(value) selected = value end)
assert(visibility == 0 and scrolls == 1 and #views == 1)
assert(views[1].text == "load" and views[1].textSize == "18sp")
views[1].onClick()
assert(selected == "load")
local rows, pick, hidden
mLuaEditor = {
  caretOffset = function() return 7 end,
  showCompletionRows = function(items, callback) rows, pick = items, callback end,
  hideCompletionRows = function() hidden = true end,
}
local function selectItem(item) selected = item end
local native = {java=true, popupRows=true}
for i=1,300 do native[i] = {label="m"..i, insert="m"..i, selectable=true, kind="method"} end
bar.showMembers(native, selectItem)
assert(rows == native)
pick(300)
assert(selected == native[300])
bar.showMembers({method, field, java=true}, selectItem)
assert(#views == 0 and visibility == 8 and #rows == 2 and scrolls == 1)
assert(rows[1].kind == "method" and rows[2].kind == "field")
assert(rows[1].selectable and rows[2].detail == "int")
pick(2)
assert(selected == field)
pick(1)
assert(selected == method and not method.kind, "preserve the original edit metadata")
local hint = { label = "copy(int[], int[])", detail = "void · 2/2", active = "int[]", index = 2 }
bar.showMembers({hint, java=true}, selectItem)
assert(not rows[1].selectable and rows[1].kind == "signature")
assert(rows[1].active == "int[]" and rows[1].index == 2)
pick(1)
pick(0)
assert(selected == method)
bar.showMembers({"load"}, selectItem)
assert(rows[1].kind == "module")
pick(1)
assert(selected == "load")
bar.showMembers({"return", vocabulary=true}, selectItem)
assert(rows[1].kind == "word")
local path = { kind = "class", label = "java.io.File", insert = "java.io.File", caret = 12 }
bar.showMembers({path, java=true}, selectItem)
assert(rows[1].kind == "class" and rows[1].label == path.label)
pick(1)
assert(selected == path)
bar.showMembers(nil)
assert(hidden and visibility == 8)
print("PASS Sora completion popup and LuaEditor module strip")
print("ALL-PASS")
