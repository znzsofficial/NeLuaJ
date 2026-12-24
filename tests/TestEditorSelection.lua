local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local session = require "mods.editor.EditorSession"
session.setCurrent("/p/main.lua")

local function str(text) return luajava.newInstance("java.lang.String", text) end
bindClass = function(name)
  if name == "java.lang.String" then return str end
  if name == "android.graphics.Color" then return {parseColor = function(value)
    assert(value:match("^#%x%x%x%x%x%x$"))
    return value
  end} end
  return {}
end
local enabled = true
local prefs = {}
this = {
  getSharedData = function(key, fallback)
    if key == "editor_actionmode_comment" then return enabled end
    if prefs[key] ~= nil then return prefs[key] end
    return fallback
  end,
  themeUtil = setmetatable({}, {__index = function() return function() return 0 end end}),
}
res = {string = {block_comment = "comment", compile_error_line = "%d: %s"}, font = {}}
local function noop() end
package.loaded["mods.utils.TabUtil"] = {}
package.loaded["mods.editor.EditorMinimap"] = {refresh = noop, syncSelection = noop, noteEdit = noop}
package.loaded["mods.editor.EditorCompletion"] = {install = noop}
-- No TextWarrior magnifier or ActionMode on this path.
package.loaded["mods.utils.MagnifierManager"] = {}
local pending, hints, visibility = {}, {}, 8
select_hint_bar = { getParent = function() return {setVisibility = function(v) visibility = v end} end }
package.loaded["mods.PreSelection.SelectMain"] = {
  allMoveView = function(bar) assert(bar == select_hint_bar); hints = {} end,
  new = function(text, callback)
    pending[#pending + 1] = function() callback({ [text] = {"android.widget." .. text} }) end
  end,
  addView = function(name, _, _, bar, valid)
    assert(bar == select_hint_bar)
    hints[#hints + 1] = {name = name, valid = valid}
  end,
}

local palette, syntax, sora, motion, indent
local pane = {
  applyWorkbenchColors = noop, applyLuaColors = function(...) syntax = {...} end,
  applySoraMotion = function(...) motion = {...} end,
  applySoraAssistance = function(...) assistance = {...} end,
  applySoraIndent = function(...) indent = {...} end,
  applySoraPreferences = function(...) sora = {...} end,
  applyNameColors = function(...) palette = table.concat({...}, ",") end, setWordwrap = noop,
  setShowWhitespace = noop, setTabWidth = noop, setTypefaceText = noop,
  setSourcePath = noop, wordList = noop, disposePane = noop,
}
mLuaEditor = pane
local original = "TextView TextView\r\n" .. string.char(240,159,152,128) .. "]]"
local text = original
local first, last, caret, writes = 0, 0, 0, 0
local changed, selected, comment, composing, undo
local delayed = {}
function pane.getText() return str(text) end
function pane.getSelectedText() return str(text).substring(first, last) end
function pane.getSelectionStart() return first end
function pane.getSelectionEnd() return last end
function pane.caretOffset() return caret end
function pane.isSelectText() return first ~= last end
function pane.hasComposingText() return composing end
function pane.setBufferEditListener(cb) changed = cb end
function pane.setSelectionListener(cb) selected = cb end
function pane.setCommentAction(label, cb) assert(label == "comment"); comment = cb end
function pane.selectOffsets(a, b)
  first, last, caret = math.min(a,b), math.max(a,b), b
  selected()
end
function pane.postDelayed(cb) delayed[#delayed + 1] = cb end
local function tick()
  for _, cb in ipairs(delayed) do cb() end
  delayed = {}
end
function pane.replaceOffsets(a, b, value)
  writes, undo = writes + 1, text
  text = str(text).substring(0, a) .. value .. str(text).substring(b)
  changed()
  return true
end
function pane.undo() text = undo; changed() end

local util = require "mods.utils.EditorUtil"
util.initControl()
local adapter = util.adapter()
assert(selected and comment)
local day = palette
assert(assistance[1] == 65 and assistance[2] == 2)
assert(sora[1] and sora[2] and not sora[3] and sora[4] == 0)
assert(motion[1] and not motion[2] and motion[3] and motion[4] == 100 and motion[5] == 2 and motion[6] == 500)
assert(indent[1] == 4 and not indent[2] and indent[3] and indent[4])
prefs = {sora_scroll_fling=false, sora_over_scroll=true, sora_scalable=false,
  sora_line_spacing="120", sora_cursor_width=3, sora_blink_period="0",
  editor_tab_spaces="8", sora_use_tabs=true, sora_indent_guides=false, sora_brackets=false,
  sora_cursor_animation=true, sora_completion_delay="35", sora_advice="0"}
util.applyEditorPrefs()
assert(assistance[1] == 35 and assistance[2] == 0)
assert(sora[3] and not motion[1] and motion[2] and not motion[3])
assert(motion[4] == 120 and motion[5] == 3 and motion[6] == 0)
assert(indent[1] == 8 and indent[2] and not indent[3] and not indent[4])
prefs = {sora_line_spacing="bad", sora_cursor_width=-3, sora_blink_period="8"}
util.applyEditorPrefs()
assert(motion[4] == 100 and motion[5] == 2 and motion[6] == 500)
prefs = {}
this.sharedData = {UserWord = "#123456", BaseWord = "#654321"}
util.applyEditorPrefs()
assert(syntax[4] == "#123456" and syntax[5] == "#654321")
this.sharedData.SoraNumber, this.sharedData.SoraFunction = "#abcdef", "#112233"
this.sharedData.SoraOperator, this.sharedData.SoraReference = "#334455", "#556677"
prefs = {sora_line_numbers = false, sora_current_line = "false", sora_cursor_animation = false}
util.applyEditorPrefs()
assert(syntax[4] == "#abcdef" and syntax[5] == "#112233" and syntax[6] == "#334455")
assert(not sora[1] and not sora[2] and not sora[3] and sora[4] == "#556677")
this.sharedData, prefs = nil, {}
this.isNightMode = function() return true end
util.applyEditorPrefs()
assert(day and day ~= palette)
local night = palette
this.sharedData = {Global = "#111111", Local = "#222222", Upval = "#333333"}
util.applyEditorPrefs()
assert(palette == "#111111,#222222,#333333")
this.sharedData = {Local = "invalid"}
util.applyEditorPrefs()
assert(palette == night)
this.isNightMode, this.sharedData = nil, nil
util.applyEditorPrefs()
assert(palette == day)
print("PASS scope colors use light and dark defaults, custom preferences and fallback")

pane.selectOffsets(0, 3)
pane.selectOffsets(0, 8)
tick()
assert(#pending == 1, "coalesce drag samples")
pane.selectOffsets(9, 17)
tick()
pending[1]()
assert(not next(hints) and visibility == 8, "ignore the old selection of the same word")
pending[2]()
assert(hints[1].name == "android.widget.TextView" and visibility == 0)
local valid = hints[1].valid
pane.selectOffsets(17, 17)
assert(not valid() and not next(hints) and visibility == 8)
pane.selectOffsets(0, 8)
tick()
session.setCurrent("/p/other.lua")
session.setCurrent("/p/main.lua")
pending[3]()
assert(not next(hints))
util.refreshSelection()
tick()
session.invalidateBuffer()
pending[4]()
assert(not next(hints))
util.refreshSelection()
tick()
mLuaEditor = {}
pending[5]()
comment()
assert(not next(hints) and writes == 0)
mLuaEditor = pane
print("PASS Sora coalesces selection hints and rejects stale ranges, files, revisions and panes")

composing = true
pane.selectOffsets(9, 17)
tick()
comment()
assert(not util.toggleBlockComment(pane) and writes == 0 and #pending == 5)
composing = false
local oldComment = comment
enabled = false
util.applyEditorPrefs()
oldComment()
assert(not comment and writes == 0)
enabled = true
util.applyEditorPrefs()
pane.selectOffsets(str(text).length(), 9)
comment()
assert(writes == 1 and text == "TextView --[=[" .. original:sub(10) .. "]=]")
assert(first == 9 and last == str(text).length() and caret == 9)
comment()
assert(writes == 2 and text == original and caret == 9)
pane.selectOffsets(2, 2)
assert(util.toggleBlockComment(pane))
assert(text == "--[[TextView TextView]]" .. original:sub(18), "keep CRLF outside line comments")
adapter.undo()
assert(text == original and writes == 3)
print("PASS Sora block comments respect preferences, composition, direction, UTF-16 and CRLF")
for _, sample in ipairs({"--[[one]] --[[two]]", "x]", "x]=]", "x]]]=]x]==", "--[[a]]x]]"}) do
  text = sample
  pane.selectOffsets(0, #text)
  comment()
  local eq = assert(text:match("^%-%-%[(=*)%["))
  local close = "]" .. eq .. "]"
  assert(text:find(close, 5 + #eq, true) == #text - #close + 1, "no earlier closing delimiter")
  comment()
  assert(text == sample, "unwrapping must preserve adjacent comments and trailing brackets")
end
for _, row in ipairs({{"c", "/*", "*/"}, {"xml", "<!--", "-->"}}) do
  pane.blockCommentStyle = function() return row[1] end
  text = original
  pane.selectOffsets(str(text).length(), 0)
  comment()
  assert(text == row[2] .. original .. row[3] and caret == 0)
  comment()
  assert(text == original and caret == 0)
end
for _, row in ipairs({{"", "no comment"}, {"c", "*/"}, {"c", "/*a*//*b*/"}, {"c", "x/*y"},
    {"xml", "a--b"}, {"xml", "trailing-"}, {"xml", "<!--a--><!--b-->"}}) do
  pane.blockCommentStyle = function() return row[1] end
  text = row[2]
  pane.selectOffsets(0, #text)
  local before = writes
  comment()
  assert(writes == before and text == row[2])
end
print("PASS language-specific comments preserve direction and reject conflicting delimiters")
print("ALL-PASS")
