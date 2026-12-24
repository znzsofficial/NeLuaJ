local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local Session = require "mods.editor.EditorSession"
local Adapter = require "mods.editor.EditorAdapter"
local path = "/project/main.lua"
local pref, saved, failed, corrupt, disposed, created = nil, false, false, false, 0, 0
drawer = {}
local parent, children = {}, {}
function parent.addView(v) children[v] = true end
function parent.removeView(v) children[v] = nil end
function parent.indexOfChild() return 0 end
local function view(sora)
  created = created + 1
  local v = { first = 0, last = 0, text = "" }
  function v.getParent() return parent end
  function v.getId() return 17 end
  function v.setId(id) assert(id == 17) end
  function v.getVisibility() return 0 end
  function v.setVisibility(i) assert(i == 0) end
  function v.getLayoutParams() return {} end
  function v.getText()
    return {toString = function() return v.text end, length = function() return #v.text end}
  end
  function v.setText(text) v.text = corrupt and "" or text end
  function v.getSelectionStart() return v.first end
  function v.getSelectionEnd() return v.last end
  function v.getCaretPosition() return v.last end
  function v.setSelection(a, n) v.first, v.last = a, a + (n or 0) end
  function v.setBufferEditListener(listener) v.listener = listener end
  if sora then
    function v.watchDrawer(host) assert(host == drawer); v.host = host end
    v.caretOffset = v.getCaretPosition
    function v.selectOffsets(a, b) v.first, v.last = a, b end
    function v.disposePane() disposed = disposed + 1 end
  end
  return v
end
luajava = {bindClass = function(name)
  return function() return view(name == "com.nekolaska.ideprobe.SoraPane") end
end}
this = {
  getSharedData = function(_, fallback) if pref == nil then return fallback end return pref end,
  setSharedData = function(_, value) pref = value end
}
res = {string = {save_fail = "conflict"}}
package.loaded["mods.utils.MagnifierManager"] = {destroy = function() end}
local active, bound, refreshCount
refreshCount = 0
EditorUtil = {
  save = function() return saved end,
  initControl = function() if failed then error("setup") end end,
  applyEditorPrefs = function() end,
  refreshSelection = function()
    assert(mLuaEditor == active and bound)
    refreshCount = refreshCount + 1
  end,
  adapter = function(v)
    v = v or mLuaEditor
    if v == active then return bound end
    local make = v.caretOffset and Adapter.sora or Adapter.luaEditor
    local instance = make(v, Session)
    if v == mLuaEditor then
      if bound then bound.dispose() end
      bound, active = instance, v
      bound.listen()
    end
    return instance
  end,
}
package.loaded["mods.utils.EditorUtil"] = EditorUtil
local workbench = assert(loadfile(assets .. "../../soraWorkbench/assets/SoraWorkbench.lua"))()
local hintIndex = 0
local column = {}
select_hint_scroll = {getParent = function() return column end}
member_scroll = {}
function column.indexOfChild(child)
  if child == member_scroll then return 4 end
  assert(child == select_hint_scroll)
  return hintIndex
end
function column.removeView(child) assert(child == select_hint_scroll); hintIndex = nil end
function column.addView(child, index) assert(not hintIndex and child == select_hint_scroll); hintIndex = index end
local errorBar = 0
error_Text = {getParent = function()
  return {setVisibility = function(value) errorBar = value end}
end}
mLuaEditor = view(false)
parent.addView(mLuaEditor)
workbench.start()
assert(mLuaEditor.host == drawer and mLuaEditor.caretOffset and children[mLuaEditor] and errorBar == 8 and hintIndex == 3)
Session.setCurrent(path)
local initial = mLuaEditor
local editor = EditorUtil.adapter()
editor.loadText("Tasks.load()")
editor.setSelection(6, 10)
local pending = editor.snapshot()
local count = created
local ok, reason = workbench.changeEditor(false)
assert(not ok and reason == "conflict" and pref == nil and created == count)
assert(mLuaEditor == initial and editor.isCurrent(pending) and disposed == 0)
print("PASS failed save cancels switching before a second view is created")
saved, corrupt = true, true
assert(not workbench.changeEditor(false))
corrupt, failed = false, true
assert(not workbench.changeEditor(false))
assert(mLuaEditor == initial and editor.isCurrent(pending) and children[initial])
assert(next(children) == initial and next(children, initial) == nil and disposed == 0)
print("PASS failed transfers retain the original listener, view and binding")
failed = false
assert(workbench.changeEditor(false) and pref == false and disposed == 1)
assert(not Session.isBinding(pending) and not initial.listener and not children[initial])
assert(Session.current() == path and not mLuaEditor.caretOffset and hintIndex == 0)
local legacy = EditorUtil.adapter().snapshot()
assert(legacy.text == pending.text and legacy.selectionStart == 6 and legacy.selectionEnd == 10)
saved = "same"
errorBar = 0
assert(workbench.changeEditor(true) and pref == true and mLuaEditor.caretOffset)
assert(not Session.isBinding(legacy) and EditorUtil.adapter().text() == pending.text)
assert(hintIndex == 3 and mLuaEditor.host == drawer)
assert(refreshCount == 2, "only successful transfers refresh the selection")
assert(errorBar == 8, "Sora must hide the previous LuaEditor diagnostic strip")
print("PASS both controls keep the document and selection and invalidate stale work")
print("ALL-PASS")
