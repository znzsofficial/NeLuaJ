local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local Adapter = require "mods.editor.EditorAdapter"
local session = assert(loadfile(assets .. "mods/editor/EditorSession.lua"))()
local path = "/project/a.lua"
session.setCurrent(path)

-- A, a surrogate pair, a newline and two letters occupy six UTF-16 units.
local prefix = "A" .. string.char(240, 159, 152, 128) .. "\n"
local original, edited = prefix .. "BC", prefix .. "BD"
local buffer, units = original, 6
local first, last, caret = 5, 1, 1
local calls, view = {}, {}
function view.getText()
  return { toString = function() return buffer end, length = function() return units end }
end
function view.getSelectionStart() return first end
function view.getSelectionEnd() return last end
function view.getCaretPosition() return caret end
function view.setSelection(start, length)
  calls.start, calls.length = start, length
  first, last = start, start + (length or 0)
  caret = last
end
function view.undo() buffer = original end
function view.redo() buffer = edited end

local notices = {}
local editor = Adapter.luaEditor(view, session, function(value) notices[#notices+1] = value end)
local a, b = editor.selection()
assert(a == 1 and b == 5 and editor.caret() == 1 and editor.text() == original)
local initial = editor.snapshot()
assert(session.isBinding(initial) and initial.path == path and initial.text == original)
assert(initial.selectionStart == 1 and initial.selectionEnd == 5 and initial.caret == 1)
assert(editor.isCurrent(initial) and initial.bufferRevision == session.identity().bufferRevision)
caret = 5
assert(not editor.isCurrent(initial), "same range with a different active end")
caret, first = 1, 6
assert(not editor.isCurrent(initial), "same caret with a different anchor")
assert(editor.snapshot().bufferRevision == initial.bufferRevision)
print("PASS reversed multiline selection keeps the active end without revising the buffer")

editor.setSelection(5, 1)
assert(calls.start == 1 and calls.length == 4, "native selection takes a length")
editor.setSelection(-3, 90)
assert(calls.start == 0 and calls.length == 6, "clamp to UTF-16 units, not bytes")
editor.setSelection(3)
assert(calls.start == 3 and calls.length == nil and editor.caret() == 3)
editor.setSelection(99)
assert(calls.start == 6 and calls.length == nil)
local atEnd = editor.snapshot()
assert(atEnd.selectionStart == 6 and atEnd.selectionEnd == 6)
assert(atEnd.bufferRevision == initial.bufferRevision)
print("PASS end-exclusive offsets map to the native range and caret overloads")

buffer = edited
assert(not editor.isCurrent(atEnd), "unsaved equal-length edits invalidate pending work")
local dirty = editor.snapshot()
assert(dirty.text == edited and atEnd.text == original and dirty.bufferRevision > atEnd.bufferRevision)
editor.undo()
local undone = editor.snapshot()
assert(undone.text == original and undone.bufferRevision > dirty.bufferRevision)
assert(not editor.isCurrent(atEnd), "undo cannot revive a previous revision")
editor.redo()
assert(#notices == 2 and notices[1] == original and notices[2] == edited)
local redone = editor.snapshot()
assert(redone.text == edited and redone.bufferRevision > undone.bufferRevision)
assert(not editor.isCurrent(dirty) and editor.isCurrent(redone))
print("PASS undo and redo preserve revision checks even when text and caret match again")

session.setCurrent("/project/b.lua")
session.setCurrent(path)
local rebound = editor.snapshot()
assert(rebound.documentId ~= redone.documentId and not editor.isCurrent(redone))
session.setCurrent("/project/b.lua")
session.setCurrent(path)
local reopened = editor.snapshot()
assert(reopened.bufferRevision == rebound.bufferRevision and not editor.isCurrent(rebound),
  "returning to the same file with matching text and revision still changes the binding")
buffer, units = "", 0
editor.setSelection(4)
assert(editor.caret() == 0 and editor.snapshot().text == "")
print("PASS stale bindings stay invalid and empty documents clamp to zero")
local readStart, readLength
view.getText = function()
  return {length = function() return units end, subSequence = function(at, length)
    readStart, readLength = at, length
    return "Tasks.lo"
  end}
end
units, caret = 510000, 500000
local at, size, tail = editor.prefix(96, 512 * 1024)
assert(at == caret and size == units and tail == "Tasks.lo" and readStart == caret - 96 and readLength == 96)
readStart, units = nil, 524289
assert(not editor.prefix(96, 524288) and readStart == nil)
print("PASS completion peeks only at a bounded UTF-16 suffix")
-- Simulate multiple IME replacements in the same tick, including a return to
-- exactly the same text, selection and caret. No document copy in a native callback.
local listener, reads = nil, 0
function view.setBufferEditListener(callback) listener = callback end
function view.getText()
  return {toString = function() reads = reads + 1; return buffer end, length = function() return units end}
end
function view.setText(text) buffer = text end
function view.undo() buffer = original; listener() end
buffer, units, first, last, caret = original, 6, 1, 1, 1
editor.listen()
local previous = editor.snapshot()
local baseline = reads
buffer = edited
listener()
buffer = original
listener()
assert(reads == baseline and session.identity().bufferRevision > previous.bufferRevision)
assert(editor.flushChanges() == original and reads == baseline + 1 and #notices == 3)
assert(not editor.flushChanges() and reads == baseline + 1 and #notices == 3)
assert(not editor.isCurrent(previous), "a complete edit/revert between samples cancels pending work")
local observed = editor.snapshot()
buffer = edited
listener()
local revision = session.identity().bufferRevision
assert(editor.snapshot().bufferRevision == revision and revision > observed.bufferRevision)
editor.undo()
assert(#notices == 4 and not editor.flushChanges(), "native and explicit undo share one refresh")
buffer = edited
listener()
session.setCurrent("/project/c.lua")
editor.loadText(original)
assert(session.observeText(original) == 1 and not editor.flushChanges(), "do not apply the old tick to a different file")
local detached = listener
editor.dispose()
assert(listener == nil)
detached()
assert(session.identity().bufferRevision == 1 and not editor.flushChanges())
print("PASS edits immediately invalidate snapshots, coalesce refreshes and detach safely")

-- Sora takes exclusive ends, including at nonzero offsets. Model UTF-16 offsets
-- explicitly rather than letting Lua byte indices silently drive these tests.
local pane, content = {}, {}
local allReads, writes, releases = 0, 0, 0
local line = prefix .. "Tasks.lo"
local beforeEdit, afterEdit = line, prefix .. "Tasks.load"
local startAt, endAt, active = 4, 12, 4
local function notify()
  if listener then listener() end
end
function pane.getText() return content end
function content.toString() allReads = allReads + 1; return line end
function content.length() return #line - #prefix + 4 end
function content.subSequence(from, to)
  readStart, readLength = from, to
  if from < 4 then return "invalid split" end
  return line:sub(#prefix + from - 3, #prefix + to - 4)
end
function pane.setText(value) line = value end
function pane.caretOffset() return active end
function pane.getSelectionStart() return startAt end
function pane.getSelectionEnd() return endAt end
function pane.selectOffsets(from, to)
  startAt, endAt, active = math.min(from, to), math.max(from, to), to
end
function pane.replaceOffsets(from, to, value)
  if from == 2 or to == 2 then return false end
  writes = writes + 1
  if from == 0 and to == content.length() then
    line = value
  else
    assert(from == 10 and to == 12 and value == "load")
    line = afterEdit
  end
  notify()
  return true
end
function pane.undo() line = beforeEdit; notify() end
function pane.redo() line = afterEdit; notify() end
function pane.setBufferEditListener(callback) listener = callback end
function pane.disposePane() releases = releases + 1 end

local changes = {}
local deferred = 0
local sora = Adapter.sora(pane, session, function(value, fromInput)
  if value == nil then
    assert(fromInput)
    deferred = deferred + 1
  else
    changes[#changes + 1] = value
  end
end)
sora.listen()
local published, clears = nil, 0
function pane.setModuleDiagnostics(source, items, titleFormat, messageFormat)
  assert(source == line and titleFormat == 'title' and messageFormat == 'format')
  published = items
end
function pane.clearModuleDiagnostics() clears = clears + 1; published = nil end
local issues = {{symbol="loda"}}
assert(not editor.moduleDiagnostics)
sora.moduleDiagnostics(line, issues, 'title', 'format')
assert(published == issues)
sora.moduleDiagnostics()
assert(not published and clears == 1)
local snap = sora.snapshot()
assert(snap.text == line and snap.caret == 4 and snap.selectionStart == 4 and snap.selectionEnd == 12)
assert(sora.selectionEnd() == 12 and sora.isCurrent(snap))
active = 12
assert(not sora.isCurrent(snap))
local count = allReads
at, size, tail = sora.prefix(8, 12)
assert(at == 12 and size == 12 and tail == "Tasks.lo" and readStart == 4 and readLength == 12)
assert(not sora.prefix(8, 11) and allReads == count)
sora.setSelection(-2, 500)
assert(startAt == 0 and endAt == 12)
sora.setSelection(12)
assert(startAt == 12 and endAt == 12)
print("PASS Sora snapshots retain the active end and read bounded exclusive suffixes")

local imeUpdates = 0
function pane.notifyIMEExternalCursorChange()
  imeUpdates = imeUpdates + 1
  assert(active == 14 and line == afterEdit)
end
local request = sora.snapshot()
for _, range in ipairs({{-1, 1}, {10, 3}, {12, -1}, {10.5, 1}, {2, 1}}) do
  local ok, why = sora.replace(request, beforeEdit, range[1], range[2], "load", 14)
  assert(not ok and why == "range" and line == beforeEdit and writes == 0)
end
assert(sora.replace(request, beforeEdit, 10, 2, "load", 10, 14))
assert(startAt == 10 and endAt == 14 and active == 14, "selection restored before notifying the IME")
assert(line == afterEdit and writes == 1 and active == 14 and #changes == 1 and not sora.flushChanges() and imeUpdates == 1)
local checked, message, rejected, deliver, reject
function pane.checkSyntax(callback) deliver = callback end
function pane.hasSyntaxResult() return checked end
function pane.getError() return message end
function pane.syntaxProblems() return {{offset=10, label="L1:11"}} end
function pane.formatLua(callback) reject = callback end
local reports = 0
local problemJump
local function report(ok, text, items, jump)
  assert(ok == checked and text == message)
  assert(items[1].offset == 10)
  problemJump = jump
  reports = reports + 1
end
checked, message = false, nil
sora.checkSyntax(report)
deliver()
checked, message = true, "3: missing end"
sora.checkSyntax(report)
deliver()
assert(problemJump(1) and active == 10 and not problemJump(2))
assert(reports == 2 and sora.format(function() rejected = true end))
reject()
assert(rejected)
rejected = false
sora.checkSyntax(report)
sora.format(function() rejected = true end)
assert(sora.format() == false)
sora.undo()
assert(line == beforeEdit and #changes == 2 and not sora.flushChanges())
assert(not problemJump(1), "discard problem list after an edit")
local ok, why = sora.replace(request, beforeEdit, 10, 2, "load", 14)
assert(not ok and why == "stale" and writes == 1)
sora.redo()
assert(line == afterEdit and #changes == 3)
assert(sora.applyCommitted(afterEdit, beforeEdit) and line == beforeEdit and writes == 2)
print("PASS Sora replaces one range, rejects split pairs and never revives a stale request after undo")

sora.loadText(beforeEdit)
request = sora.snapshot()
count = allReads
notify()
notify()
assert(allReads == count and sora.flushChanges() == beforeEdit and not sora.flushChanges())
assert(not sora.isCurrent(request))
request = sora.snapshot()
count = allReads
notify()
notify()
assert(not sora.flushChanges(true) and not sora.flushChanges(true))
assert(allReads == count and deferred == 1, "no snapshot for background tick without a consumer")
assert(session.identity().bufferRevision == request.bufferRevision + 2)
assert(not sora.isCurrent(request))
assert(sora.snapshot().bufferRevision == request.bufferRevision + 2, "first reader must not double count")
notify()
assert(sora.flushChanges(false) == beforeEdit and deferred == 1, "search still requests the current text")
request = sora.snapshot()
session.setCurrent(path)
assert(not sora.replace(request, beforeEdit, 10, 2, "load", 14) and writes == 2)
request = sora.snapshot()
detached = listener
sora.dispose()
sora.moduleDiagnostics(line, issues, 'title', 'format')
assert(not published)
sora.dispose()
detached()
deliver()
reject()
assert(reports == 2 and not rejected, "retired panes cannot publish messages")
assert(listener == nil and releases == 1 and not sora.flushChanges())
assert(not sora.isCurrent(request) and not sora.replace(request, beforeEdit, 10, 2, "load", 14))
print("PASS Sora coalesces native edits and discards callbacks from old files and disposed panes")
print("ALL-PASS")
