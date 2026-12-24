local assets = ASSETS or "legacy/app/src/main/assets/"
local java = luajava
package.path = assets .. "?.lua;" .. package.path
local session = assert(loadfile(assets .. "mods/editor/EditorSession.lua"))()

assert(session.current() == nil)
assert(session.isCurrent("a.lua") == false)
session.setCurrent("a.lua")
assert(session.isCurrent("a.lua"))
session.setCurrent("")
assert(session.current() == nil)
session.setCurrent("a.lua")

session.remember("a.lua")
session.remember("b.lua")
session.remember("a.lua")
local recent = session.recent()
assert(recent[1] == "a.lua" and recent[2] == "b.lua" and #recent == 2)
for index = 1, 60 do session.remember("f" .. index .. ".lua") end
assert(#session.recent() == 50)
assert(session.recent()[1] == "f60.lua")
print("PASS recent files stay unique and capped")

session.setCursor("a.lua", 12)
session.setCursor("a.lua", "bad")
assert(session.cursor("a.lua") == 12)
session.importCursors({ ["b.lua"] = 3, ["c.lua"] = "no" })
assert(session.cursor("b.lua") == 3 and session.cursor("c.lua") == nil)
assert(session.recent()[1] == "f60.lua")
print("PASS cursors stay separate from the recent-file list")

local function shouldReload(current, path)
  return current ~= path
end
local function acceptRead(text)
  return text ~= nil
end
local function canReplace(saveResult)
  return saveResult == true or saveResult == "same"
end
assert(shouldReload("a.lua", "a.lua") == false)
assert(acceptRead(nil) == false and acceptRead("") == true)
assert(canReplace(nil) == false and canReplace(false) == false)
assert(canReplace(true) and canReplace("same"))
print("PASS open decisions keep the current buffer unless the read can replace it")
-- Exercise the real EditorUtil, including its same-file shortcut and external writer bridge.
local disk, buffer = { ["/project/a.lua"] = "old" }, ""
local tabs = { Table = {} }
tabs.add = function(path) tabs.Table[path] = { obj = { select = function() end } } end
tabs.remove = function(path) tabs.Table[path] = nil end
package.loaded["mods.utils.TabUtil"] = tabs
package.loaded["mods.editor.EditorSession"] = session
package.loaded["mods.editor.EditorMinimap"] = { noteEdit = function() end }
package.loaded["mods.editor.EditorCompletion"] = {}
package.loaded["mods.editor.EditorSelection"] = {}
bindClass = function(name)
  if name ~= "java.io.File" then return {} end
  return function(path)
    return {
      isFile = function() return disk[path] ~= nil end,
      isDirectory = function() return false end,
      exists = function() return disk[path] ~= nil end,
      length = function() return #(disk[path] or "") end,
      getCanonicalPath = function() return path:gsub("/sdcard/", "/project/"):gsub("/%./", "/") end,
      getName = function() return path end,
    }
  end
end
res = { string = {} }
Bean = { Path = { app_root_pro_dir = "/Projects", this_dir = "/Projects/A" }, Project = {} }
PathManager = { updateFile = function(path) Bean.Path.this_file = path end }
activity = { setTitle = function() end, getSupportActionBar = function() return { setSubtitle = function() end } end }
this = { setSharedData = function() end }
mLuaEditor = {
  setText = function(text) buffer = text end,
  getText = function() return { toString = function() return buffer end,
    length = function() return java.newInstance("java.lang.String", buffer).length() end } end,
  setVisibility = function() end,
  clearFocus = function() end,
  getSelectionEnd = function() return 2 end,
  setSelection = function() end,
}
LuaFileUtil = {
  read = function(path) return disk[path] or "" end,
  write = function(path, text) disk[path] = text; return true end,
}
session.setCurrent(nil)
local editor = assert(loadfile(assets .. "mods/utils/EditorUtil.lua"))()
package.loaded["mods.utils.EditorUtil"] = editor
local externalEdits = require "mods.editor.ExternalEdits"
local drafts, failDraft, busy, race, lastToken, afterObserve = {}, false, false, false, nil, nil
local draftWrites, saves, writeFault = 0, 0, nil
luajava = nil -- Explicit non-Android storage harness.
editor.setTestStorage({
  observe = function(path)
    local value = {kind = disk[path] and "file" or "missing", text = disk[path], version = disk[path] or "missing"}
    if afterObserve then afterObserve(path) end
    return value
  end,
  saveText = function(token, path, text, expected)
    saves = saves + 1
    lastToken = token
    if busy then return {outcome = "rejected", error = {code = "LOCK_REQUIRED"}} end
    if race then disk[path] = "racing external writer"; race = false end
    if (disk[path] or "missing") ~= expected then return {outcome = "rejected", error = {code = "conflict"}} end
    if writeFault == "rejected" then return {outcome = "rejected", error = {code = "IO_ERROR"}} end
    local same = text == disk[path]
    if writeFault == "later_writer" then
      disk[path] = "newer than the published layout"
      return {outcome = "committed", version = text}
    end
    disk[path] = text
    if writeFault == "late_error" then return {outcome = "partial", error = {code = "IO_ERROR"}} end
    return {outcome = same and "unchanged" or "committed", version = text}
  end,
  readDraft = function(slot) return drafts[slot] end,
  writeDraft = function(slot, draft)
    draftWrites = draftWrites + 1
    if failDraft then return false end
    drafts[slot] = draft
    return true
  end,
})
editor.load("/project/a.lua")
assert(buffer == "old")
buffer = "manual before AI"
local snapshot = editor.prepareExternalWrite("/sdcard/./a.lua")
assert(snapshot and disk["/project/a.lua"] == buffer)
disk["/project/a.lua"] = "AI update"
editor.load("/project/a.lua")
assert(buffer == "manual before AI", "ordinary load must still preserve a same-file buffer")
assert(editor.finishExternalWrite(snapshot))
assert(buffer == "AI update" and editor.save() == "same")
snapshot = editor.prepareExternalWrite("/project/a.lua")
buffer = "manual during AI"
disk["/project/a.lua"] = "second AI update"
local refreshed, reason = editor.finishExternalWrite(snapshot)
assert(refreshed == false and reason and buffer == "manual during AI")
assert(editor.save() == false and disk["/project/a.lua"] == "second AI update")
assert(not pcall(editor.prepareExternalWrite, "/project/a.lua"), "conflicting edits block the next write")
assert(editor.finishExternalWrite(snapshot, nil, true))
assert(buffer == "second AI update" and editor.save() == "same", "forced refresh must use disk content")
local savedDrafts = editor.listExternalDrafts("/project/a.lua")
assert(#savedDrafts == 1 and editor.readDraft(savedDrafts[1].id).text == "manual during AI")
buffer = "new input before draft restore"
do
  local path, writes = "/project/a.lua", draftWrites
  drafts[8] = {path = path, created = "broken", text = false}
  assert(#editor.listExternalDrafts(path) == 1 and not editor.restoreExternalDraft(8))
  drafts[8] = nil
  disk[path] = "unseen external version"
  assert(not editor.restoreExternalDraft(savedDrafts[1].id))
  assert(buffer == "new input before draft restore" and draftWrites == writes)
  assert(not editor.save() and disk[path] == "unseen external version", "restore must not accept an unseen save baseline")
  disk[path] = "second AI update"
  local originalDrafts, setText = drafts, mLuaEditor.setText
  drafts = {}
  for slot = 1, 8 do drafts[slot] = {path = path, text = "draft " .. slot, created = slot} end
  mLuaEditor.setText = function() error("editor unavailable") end
  assert(not editor.restoreExternalDraft(1) and buffer == "new input before draft restore")
  assert(editor.readDraft(1).text == "draft 1" and editor.readDraft(2).text == buffer,
    "a failed restore from a full ring must leave both the requested draft and current input recoverable")
  drafts, mLuaEditor.setText = originalDrafts, setText
end
assert(editor.restoreExternalDraft(savedDrafts[1].id) and buffer == "manual during AI")
local protected = false
for _, draft in ipairs(editor.listExternalDrafts("/project/a.lua")) do
  if draft.text == "new input before draft restore" then protected = true end
end
assert(protected, "restoring a draft must protect the current buffer")
assert(editor.save() == true)
buffer, writeFault = "save reached disk before error", "late_error"
assert(editor.save() == false and disk["/project/a.lua"] == buffer)
writeFault = nil
assert(editor.captureLayoutEdit().text == buffer, "the verified disk baseline must track the published text")
buffer = "manual during AI"
assert(not editor.captureLayoutEdit(), "undo after a late error leaves a dirty buffer")
buffer = "save reached disk before error"
assert(editor.save() == "same", "a verified late publication must not conflict with its own retry")
snapshot = editor.prepareExternalWrite("/project/a.lua", "shared-lock")
assert(lastToken == "shared-lock")
buffer, disk["/project/a.lua"], failDraft = "draft failing", "second AI update", true
local refreshedDraft, draftWarning = editor.finishExternalWrite(snapshot, nil, true)
assert(refreshedDraft == false and draftWarning:find("草稿保存失败") and buffer == "draft failing")
assert(disk["/project/a.lua"] == "second AI update", "draft failure must leave the commit on disk")
failDraft = false
assert(editor.finishExternalWrite(snapshot, nil, true) and buffer == "second AI update")
assert(editor.listExternalDrafts("/project/a.lua")[1].text == "draft failing")
busy = true
local saved, saveError = editor.save()
assert(saved == false and saveError.code == "LOCK_REQUIRED")
busy = false
race = true
buffer = "must not overwrite race"
saved, saveError = editor.save()
assert(saved == false and saveError.code == "conflict" and disk["/project/a.lua"] == "racing external writer")
assert(editor.finishExternalWrite(snapshot, nil, true))
disk["/project/a.lua"] = "second AI update"
assert(editor.finishExternalWrite(snapshot, nil, true))
-- Switching ownership while an operation runs must never replace another editor buffer.
session.setCurrent("/project/b.lua")
assert(editor.finishExternalWrite(snapshot, nil, true) and buffer == "second AI update")
print("PASS real editor reloads AI writes, preserves concurrent edits, and blocks stale saves")
session.setCurrent("/project/a.lua")
local function renameEffects(from, to)
  return {outcome = "committed", changes = {
    {kind="rename", path=from, from=from, to=to, afterKind="missing"},
    {kind="rename", path=to, from=from, to=to, afterKind="dir"},
  }}
end
local operation = editor.prepareFileOperation("rename_file", { path = "/project", new_path = "/renamed" })
disk["/renamed/a.lua"], disk["/project/a.lua"] = disk["/project/a.lua"], nil
local loadBuffer = mLuaEditor.setText
mLuaEditor.setText = function() error("An unchanged rename must preserve the editor's undo history") end
assert(editor.finishFileOperation(operation, renameEffects("/project", "/renamed")))
mLuaEditor.setText = loadBuffer
assert(session.current() == "/renamed/a.lua" and buffer == "second AI update")
assert(tabs.Table["/renamed/a.lua"] and not tabs.Table["/project/a.lua"])
-- Undo a directory rename uses the reversed path mapping, then redo uses the original.
operation = editor.prepareFileOperation("rename_file", { path = "/renamed", new_path = "/project" })
disk["/project/a.lua"], disk["/renamed/a.lua"] = disk["/renamed/a.lua"], nil
assert(editor.finishFileOperation(operation, renameEffects("/renamed", "/project")))
assert(session.current() == "/project/a.lua" and tabs.Table["/project/a.lua"])
operation = editor.prepareFileOperation("apply_patch", { path = "/project/a.lua" })
disk["/project/a.lua"] = "undone content"
assert(editor.finishFileOperation(operation, {outcome="committed", changes={{kind="write", path="/project/a.lua", afterKind="file"}}}) and buffer == "undone content" and editor.save() == "same")
operation = editor.prepareFileOperation("delete_folder", { path = "/project" })
disk["/project/a.lua"] = nil
assert(editor.finishFileOperation(operation, {outcome="committed", changes={{kind="delete", path="/project", afterKind="missing"}}}))
assert(session.current() == nil and buffer == "" and not tabs.Table["/project/a.lua"])
print("PASS parent-directory rename maps editor and tabs; deletion clears them without recreating files")
disk["/project/a.lua"], disk["/project/b.lua"] = "A", "B"
editor.load("/project/a.lua")
do
  local a, b = "/project/a.lua", "/project/b.lua"
  buffer, disk[a] = "manual", "external"
  local opened, failure = editor.load(b, "B")
  assert(not opened and failure == "save_failed" and session.current() == a)
  assert(buffer == "manual" and disk[a] == "external")
  disk[a], disk[b] = "A", "changed after lookup"
  assert(not editor.load(b, "B") and session.current() == a and buffer == "manual")
  disk[b] = nil
  assert(not editor.load(b, "B") and session.current() == a and buffer == "manual")
  disk[b], buffer = "B", "A"
  assert(editor.load(b, "B") and buffer == "B")
  assert(editor.load(a) and buffer == "A")
end
local cursor, selected = 4, nil
mLuaEditor.getSelectionEnd = function() return cursor end
mLuaEditor.setSelection = function(value) selected = value end
operation = editor.prepareFileOperation("apply_patch", {path="/project/a.lua"})
local binding = session.identity()
editor.load("/project/b.lua")
editor.load("/project/a.lua")
assert(not session.isBinding(binding), "A-B-A must advance binding epoch")
cursor = 19
buffer = "manual on new A binding"
disk["/project/a.lua"] = "AI on A"
local writeEffects = {outcome="committed", changes={{kind="write",path="/project/a.lua",afterKind="file"}}}
writeEffects.changes[1].afterVersion = "superseded AI update"
assert(not editor.finishFileOperation(operation, writeEffects))
assert(buffer == "manual on new A binding" and disk["/project/a.lua"] == "AI on A")
writeEffects.changes[1].afterVersion = "AI on A"
assert(editor.finishFileOperation(operation, writeEffects))
writeEffects.changes[1].afterVersion = nil
assert(buffer == "AI on A" and selected == 7, "clamp new binding cursor to the shortened document, never reuse the old cursor")
local foundNewDraft = false
for _, draft in ipairs(editor.listExternalDrafts("/project/a.lua")) do
  if draft.text == "manual on new A binding" then foundNewDraft = true end
end
assert(foundNewDraft)
operation = editor.prepareFileOperation("apply_patch", {path="/project/a.lua"})
editor.load("/project/b.lua")
disk["/project/a.lua"] = "another AI A"
assert(editor.finishFileOperation(operation, writeEffects))
assert(session.current() == "/project/b.lua" and buffer == "B", "switching file never jumps back")
local context = require "mods.project.ProjectContext"
editor.load("/project/a.lua")
operation = editor.prepareFileOperation("apply_patch", {path="/project/a.lua"})
context.setDirectory("/Projects/B")
context.setDirectory("/Projects/A")
disk["/project/a.lua"] = "scope stale AI"
assert(editor.finishFileOperation(operation, writeEffects) and buffer == "another AI A", "scope A-B-A invalidates old callback")
-- Synchronize explicitly for the rest of the cases.
snapshot = session.identity(buffer); snapshot.text = buffer; snapshot.cursor = cursor
assert(editor.finishExternalWrite(snapshot, nil, true))
local beforeDraftWrites = draftWrites
local largeClean = string.rep("C", 1024 * 1024 + 1)
disk["/project/a.lua"] = largeClean
assert(editor.finishExternalWrite(snapshot, nil, true) and buffer == largeClean)
disk["/project/a.lua"], failDraft = "after large clean buffer", true
assert(editor.finishExternalWrite(snapshot, nil, true) and buffer == "after large clean buffer")
assert(draftWrites == beforeDraftWrites, "the loaded clean buffer is not an unsaved draft even if the snapshot is older")
failDraft = false
operation = editor.prepareFileOperation("rename_file", {path="/project",new_path="/moved"})
editor.load("/project/b.lua")
local oldATab, oldBTab = tabs.Table["/project/a.lua"], tabs.Table["/project/b.lua"]
local movedA = disk["/project/a.lua"]
disk["/moved/a.lua"],disk["/moved/b.lua"] = movedA,disk["/project/b.lua"]
disk["/project/a.lua"],disk["/project/b.lua"] = nil,nil
local movedResult = renameEffects("/project","/moved")
buffer, failDraft = "input during rename", true
local renamed, renameWarning = externalEdits.finish(operation, "rename_file", {}, movedResult)
assert(renamed == false and renameWarning:find("草稿保存失败"))
assert(movedResult.outcome == "committed" and disk["/moved/b.lua"] == "B")
assert(session.current() == "/project/b.lua" and buffer == "input during rename")
assert(tabs.Table["/project/a.lua"] == oldATab and tabs.Table["/project/b.lua"] == oldBTab)
assert(not tabs.Table["/moved/a.lua"] and not tabs.Table["/moved/b.lua"], "draft failure must defer the entire rename sync")
failDraft = false
disk["/moved/a.lua"] = nil
assert(not editor.finishFileOperation(operation, movedResult), "all renamed tab targets need evidence before a rebind")
assert(tabs.Table["/project/a.lua"] == oldATab and tabs.Table["/project/b.lua"] == oldBTab and buffer == "input during rename")
disk["/moved/a.lua"] = movedA
assert(externalEdits.finish(operation, "rename_file", {}, movedResult))
assert(session.current() == "/moved/b.lua" and tabs.Table["/moved/a.lua"] and not tabs.Table["/project/a.lua"])
assert(buffer == "B" and editor.listExternalDrafts("/moved/b.lua")[1].text == "input during rename")
-- Undo uses the original operation kind/from/to, but reversed observed kinds.
operation = editor.prepareFileOperation("rename_file", {path="/moved",new_path="/project"})
disk["/project/a.lua"],disk["/project/b.lua"] = disk["/moved/a.lua"],disk["/moved/b.lua"]
disk["/moved/a.lua"],disk["/moved/b.lua"] = nil,nil
assert(editor.finishFileOperation(operation, {outcome="committed",changes={
  {kind="rename",path="/project",from="/project",to="/moved",afterKind="dir"},
  {kind="rename",path="/moved",from="/project",to="/moved",afterKind="missing"},
}}))
assert(session.current() == "/project/b.lua" and tabs.Table["/project/a.lua"])
operation = editor.prepareFileOperation("delete_folder", {path="/project"})
local partialOk, partialWarning = editor.finishFileOperation(operation, {outcome="partial",changes={}})
assert(partialOk and partialWarning and buffer == "B", "partial without changes must not guess disk")
buffer = "manual during partial"
disk["/project/b.lua"] = "confirmed partial write"
partialOk, partialWarning = editor.finishFileOperation(operation, {outcome="partial", recoveryRequired=true,
  changes={{kind="write",path="/project/b.lua",afterKind="file",verified=true}},
  unknownPaths={{path="/project/a.lua",code="observe_failed",message="unreadable"}},
})
assert(partialOk and partialWarning:find("/project/a.lua",1,true) and buffer == "confirmed partial write")
local partialDraft = false
for _, draft in ipairs(editor.listExternalDrafts("/project/b.lua")) do
  if draft.text == "manual during partial" then partialDraft = true end
end
assert(partialDraft, "verified partial refresh must protect concurrent input")
buffer = "keep unknown buffer"
partialOk, partialWarning = editor.finishFileOperation(operation, {outcome="partial",changes={
  {kind="write",path="/project",afterKind="dir",verified=true}},
  unknownPaths={{path="/project/b.lua",code="observe_failed"}},
})
assert(partialOk and partialWarning and buffer == "keep unknown buffer", "unknown paths override ancestor refresh")
assert(editor.finishFileOperation(operation, {outcome="partial",changes={
  {kind="write",path="/project/b.lua",afterKind="file"}}}) and buffer == "keep unknown buffer", "partial needs confirmed evidence")
local oversized = string.rep("x", 1024 * 1024 + 1)
buffer = oversized
disk["/project/a.lua"],disk["/project/b.lua"] = nil,nil
local deletedResult = {outcome="committed",changes={{kind="delete",path="/project",afterKind="missing"}}}
local deleted, deleteWarning = editor.finishFileOperation(operation, deletedResult)
assert(deleted == false and deleteWarning:find("1 MiB") and buffer == oversized)
assert(session.current() == "/project/b.lua" and tabs.Table["/project/a.lua"] and tabs.Table["/project/b.lua"])
buffer, failDraft = "input during delete", true
deleted, deleteWarning = editor.finishFileOperation(operation, deletedResult)
assert(deleted == false and deleteWarning:find("草稿保存失败") and buffer == "input during delete")
assert(session.current() == "/project/b.lua" and tabs.Table["/project/a.lua"] and tabs.Table["/project/b.lua"])
failDraft = false
assert(editor.finishFileOperation(operation, deletedResult))
assert(not session.current() and not tabs.Table["/project/a.lua"] and not tabs.Table["/project/b.lua"])
assert(editor.listExternalDrafts("/project/b.lua")[1].text == "input during delete")
local closedBinding = session.identity()
disk["/project/a.lua"] = "reopened"
editor.load("/project/a.lua")
assert(not session.isBinding(closedBinding))
buffer = "input before replay"
disk["/project/a.lua"] = "recovered publication"
local recoveredResult = { scopeId = require("mods.project.ProjectContext").snapshot().scopePath,
  outcome = "committed", changes = {{kind="write",path="/project/a.lua",afterKind="file",afterVersion="recovered publication"}} }
local recoverySnapshot = assert(editor.captureRecovery(recoveredResult))
assert(disk["/project/a.lua"] == "recovered publication" and buffer == "input before replay", "capture must never save stale input")
assert(editor.finishFileOperation(recoverySnapshot,recoveredResult) and buffer == "recovered publication")
assert(editor.listExternalDrafts("/project/a.lua")[1].text == "input before replay")
buffer = "new input after historical transaction"
recoveredResult.changes[1].afterVersion = "older historical publication"
assert(editor.finishFileOperation(assert(editor.captureRecovery(recoveredResult)), recoveredResult))
assert(buffer == "new input after historical transaction", "superseded history must not clear or rebind the current document")
recoveredResult.changes[1].afterVersion = "recovered publication"
afterObserve = function(path)
  assert(path == "/project/a.lua")
  disk[path], afterObserve = "newer during replay", nil
end
assert(not editor.finishFileOperation(assert(editor.captureRecovery(recoveredResult)), recoveredResult))
assert(buffer == "new input after historical transaction", "replay must bind only the published file version")

local movedPath = "/project/renamed.lua"
disk["/project/a.lua"], disk[movedPath] = nil, "unrelated destination version"
local recoveredRename = {scopeId=recoveredResult.scopeId, outcome="committed", changes={
  {kind="rename",path="/project/a.lua",from="/project/a.lua",to=movedPath,afterKind="missing",afterVersion="missing"},
  {kind="rename",path=movedPath,from="/project/a.lua",to=movedPath,afterKind="file",afterVersion="recovered publication"},
}}
assert(not editor.finishFileOperation(assert(editor.captureRecovery(recoveredRename)), recoveredRename))
assert(session.current() == "/project/a.lua" and tabs.Table["/project/a.lua"] and not tabs.Table[movedPath])
assert(buffer == "new input after historical transaction", "a matching missing source must not downgrade a stale rename to delete")
disk[movedPath] = "recovered publication"
assert(editor.finishFileOperation(assert(editor.captureRecovery(recoveredRename)), recoveredRename))
assert(session.current() == movedPath and buffer == "recovered publication" and not tabs.Table["/project/a.lua"])
assert(editor.listExternalDrafts(movedPath)[1].text == "new input after historical transaction")

-- A reviewed layout applies to the original binding and expected disk version.
local layoutEdit = assert(editor.captureLayoutEdit())
local candidate = 'return { TextView, textSize = "18sp" }'
local batchCount = 0
local selectionActive = true
mLuaEditor.selectText = function(enabled) selectionActive = enabled end
mLuaEditor.getText = function()
  return { toString = function() return buffer end, length = function() return #buffer end }
end
mLuaEditor.replaceText = function(start, length, text)
  assert(not selectionActive, "full replacement must not delete a previous selection as well")
  assert(start == 0 and length == #buffer)
  batchCount = batchCount + 1
  buffer = text
end
busy = true
local applied, blocked = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, candidate)
assert(not applied and blocked == "busy" and buffer == layoutEdit.text and disk[movedPath] == layoutEdit.text)
assert(session.identity().bufferRevision == layoutEdit.bufferRevision, "busy must leave the original snapshot retryable")
busy, writeFault = false, "rejected"
applied, blocked = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, candidate)
assert(not applied and blocked == "save_failed" and batchCount == 0)
assert(session.identity().bufferRevision == layoutEdit.bufferRevision, "a failed write is not an editor edit")
writeFault = nil
assert(editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, candidate))
assert(batchCount == 1 and buffer == candidate and disk[movedPath] == candidate and session.current() == movedPath)
assert(not editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, "stale"))
layoutEdit = assert(editor.captureLayoutEdit())
buffer = "manual changes"
assert(not editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, "must not replace buffer"))
assert(buffer == "manual changes" and disk[movedPath] == candidate and batchCount == 1)
assert(editor.save() == true)
layoutEdit = assert(editor.captureLayoutEdit())
disk["/project/b.lua"] = "other tab"
editor.load("/project/b.lua")
editor.load(movedPath)
assert(not editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, "old binding"))
layoutEdit = assert(editor.captureLayoutEdit())
race = true
local applied, conflict = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, "old disk version")
assert(not applied and conflict == "stale" and batchCount == 1 and buffer == "manual changes")
assert(disk[movedPath] == "racing external writer")
local noopApplied, noopConflict = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, layoutEdit.text)
assert(not noopApplied and noopConflict == "stale", "unchanged candidates also require the original disk version")
assert(editor.finishExternalWrite({path=movedPath, owner=layoutEdit.owner, bindingEpoch=layoutEdit.bindingEpoch}, nil, true))

layoutEdit = assert(editor.captureLayoutEdit())
writeFault = "later_writer"
applied, conflict = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, candidate)
assert(not applied and conflict == "stale" and buffer == layoutEdit.text and batchCount == 1)
assert(disk[movedPath] == "newer than the published layout", "verify the disk version before displaying a commit")
assert(editor.finishExternalWrite(layoutEdit, nil, true))

layoutEdit = assert(editor.captureLayoutEdit())
local realSetText = mLuaEditor.setText
mLuaEditor.setText = function() error("failed to refresh editor") end
mLuaEditor.replaceText = mLuaEditor.setText
writeFault = "late_error"
local applied, warning, published = editor.applyLayoutEdit(layoutEdit, layoutEdit.diskVersion, candidate)
writeFault = nil
assert(applied and warning == "refresh_pending" and disk[movedPath] == candidate and buffer ~= candidate)
assert(editor.save() == false and disk[movedPath] == candidate, "old buffer cannot auto-save over the layout edit")
mLuaEditor.setText = realSetText
local beforeReload = saves
assert(not editor.reloadLayoutEdit(layoutEdit, "another version") and buffer ~= candidate)
buffer = "new input before manual reload"
disk[movedPath] = "layout changed again after publishing"
local refreshed, _, reason = editor.reloadLayoutEdit(layoutEdit, published)
assert(not refreshed and reason == "version_changed" and buffer == "new input before manual reload")
local otherBinding = session.identity(buffer)
otherBinding.path = "/project/b.lua"
assert(not editor.reloadLayoutEdit(otherBinding, published, true) and session.current() == movedPath)
assert(editor.reloadLayoutEdit(layoutEdit, published, true) and buffer == disk[movedPath])
assert(saves == beforeReload, "reloading a published layout must not write it again")
assert(editor.listExternalDrafts(movedPath)[1].text == "new input before manual reload")
print("PASS reviewed layout applies in one undo batch; stale bindings, file races and failed refreshes preserve source")

local source = "-- 😀\rfirst\r\nsecond\n\rlast"
buffer = source
assert(editor.save())
layoutEdit = assert(editor.captureLayoutEdit())
local caret, beforeLocation = nil, saves
mLuaEditor.setSelection = function(offset) caret = offset end
assert(editor.openLayoutSource(layoutEdit, layoutEdit.diskVersion, 4) and caret == 21)
assert(editor.goToSourceLine(2) and caret == 6, "CR-only separators count for init.lua diagnostics")
assert(editor.goToSourceLine(4) and caret == 21)
assert(not editor.openLayoutSource(layoutEdit, layoutEdit.diskVersion, 5) and caret == 21)
assert(not editor.openLayoutSource(layoutEdit, "other version", 2) and caret == 21)
disk[movedPath] = "concurrent source edit"
assert(not editor.openLayoutSource(layoutEdit, layoutEdit.diskVersion, 2) and caret == 21)
disk[movedPath], buffer = source, "concurrent manual edit"
assert(not editor.openLayoutSource(layoutEdit, layoutEdit.diskVersion, 2) and caret == 21)
assert(saves == beforeLocation and session.current() == movedPath and disk[movedPath] == source)
print("PASS locating a layout line checks the original version and jumps without writing the source")

disk[movedPath], buffer = source, source
do
  local layout = assert(editor.captureLayoutEdit())
  local strings = "/project/res/string/zh.lua"
  local resourceText = "-- 文案\ntitle = '送出'\n"
  local target = { path = strings, line = 2, version = resourceText }
  local lookups = 0
  luajava = { bindClass = function(name)
    assert(name == "com.nekolaska.layout.LayoutStringSource")
    return { locate = function(project, language, key, displayed)
      assert(project == "/project" and language == "zh" and key == "title" and displayed == "送出")
      lookups = lookups + 1
      return target
    end }
  end }
  local function openString() return editor.openLayoutString(layout, layout.diskVersion, "/project", "zh", "title", "送出") end
  disk[strings] = "changed after resolution"
  assert(not openString() and editor.currentFile() == movedPath and not tabs.Table[strings])
  disk[strings] = resourceText
  assert(openString() and editor.currentFile() == strings and caret == 6)
  assert(not openString() and lookups == 2, "A late layout result cannot open a different tab")
  editor.load(movedPath)
  luajava = nil
end
local initPath = "/project/init.lua"
disk[initPath] = "appname = 'Demo'"
editor.load(initPath)
local initTab, beforeRefresh = tabs.Table[initPath], saves
disk[initPath] = "appname = 'Updated'"
assert(editor.refreshCleanInit() and buffer == disk[initPath] and tabs.Table[initPath] == initTab)
assert(saves == beforeRefresh and editor.currentFile() == initPath, "a form save refreshes the open init tab without writing it")
disk[initPath] = "appname = 'Saved elsewhere'"
assert(editor.save() == "same" and buffer == disk[initPath] and saves == beforeRefresh)
cursor = 8
editor.load(movedPath)
editor.load(initPath)
assert(caret == 8 and session.cursor(initPath) == 8, "leaving clean init.lua remembers its source location")
buffer, disk[initPath] = "manual edits", "another form save"
assert(not editor.refreshCleanInit() and buffer == "manual edits")
assert(not editor.save() and disk[initPath] == "another form save", "dirty source keeps its original write version")

-- Native binding errors cannot silently fall back to the legacy writer.
local snapshot = session.identity(buffer)
assert(editor.finishExternalWrite(snapshot, nil, true))
editor.load(movedPath)
editor.setTestStorage(nil)
buffer = "cannot write with missing native"
local nativeSaved, nativeError = editor.save()
assert(nativeSaved == false and nativeError and disk[movedPath] == source)
print("PASS draft failure and oversize defer refresh and tab changes; clean buffers and verified recovery still synchronize")

-- The real search controller uses JVM Unicode matching with an editor double
-- that exposes the native UTF-16 range and records one undo batch per edit.
do
  local saveLimit = 1572864
  editor.setTestStorage({ editorSaveLimitBytes = function() return saveLimit end })
  luajava = java
  local function javaString(text) return java.newInstance("java.lang.String", text) end
  local function widget()
    local view = {text = "", visibility = 0}
    view.setText = function(value) view.text = value; if view.watcher then view.watcher.afterTextChanged() end end
    view.getVisibility = function() return view.visibility end
    view.setVisibility = function(value) view.visibility = value end
    view.addTextChangedListener = function(watcher) view.watcher = watcher end
    view.setOnEditorActionListener = function() end
    view.setContentDescription = function() end
    view.setTooltipText = function() end
    return view
  end
  local popupItems, message, undo = {}, nil, {}
  bindClass = function(name)
    if name == "android.text.TextWatcher" then return function(watcher) return watcher end end
    if name == "androidx.appcompat.widget.PopupMenu" then
      return function()
        popupItems = {}
        local menu = { add = function(label)
          local item = {}; popupItems[label] = item
          item.setCheckable = function() return item end
          item.setChecked = function() return item end
          return item
        end }
        return { getMenu = function() return menu end, show = function() end }
      end
    end
    if name == "java.lang.String" then return javaString end
    if name == "java.util.regex.Pattern" or name == "java.lang.Character" then return java.bindClass(name) end
    return {}
  end
  package.loaded["activities.main.Actions"] = { snack = function(value) message = value end }
  local S = res.string
  S.file_outline = "Outline"
  S.search_replaced_n, S.search_whole_word, S.search_match_case = "Replaced %d", "Word", "Case"
  S.search_empty, S.search_no_result, S.clear, S.replace = "Enter a term", "No matches", "Clear", "Replace"
  mSearch, mSearchEdit, mReplaceEdit, search_options = widget(), widget(), widget(), widget()
  search_count, search_up, search_down, search_close = widget(), widget(), widget(), widget()
  search_replace_row, search_replace_one, search_replace_all = widget(), widget(), widget()
  local a, b = 0, 0
  local batch
  mLuaEditor.getText = function()
    local text = javaString(buffer)
    return { length = function() return text.length() end,
      subSequence = function(start, length) return text.substring(start, start + length) end,
      isBatchEdit = function() return batch ~= nil end,
      beginBatchEdit = function() batch = {before = buffer} end,
      endBatchEdit = function() undo[#undo + 1] = batch; batch = nil end,
      deleteAt = function(start, length, timestamp)
        assert(a == b and batch and timestamp == java.bindClass("java.lang.Long").MIN_VALUE)
        batch.at, batch.length = start, length
        buffer = text.substring(0, start) .. text.substring(start + length)
      end,
      insertBefore = function(chars, start, timestamp)
        assert(batch and timestamp == java.bindClass("java.lang.Long").MIN_VALUE)
        local remaining = javaString(buffer)
        buffer = remaining.substring(0, start) .. java.newInstance("java.lang.String", chars).toString()
          .. remaining.substring(start)
      end,
    }
  end
  mLuaEditor.getSelectionStart = function() return a end
  mLuaEditor.getSelectionEnd = function() return b end
  mLuaEditor.setSelection = function(start, length) a, b = start, start + (length or 0) end
  mLuaEditor.moveCaret = mLuaEditor.setSelection
  mLuaEditor.selectText = function() a = b end
  mLuaEditor.setText = function() error("search must not replace the document or its undo history") end
  mLuaEditor.setEdited, mLuaEditor.respan, mLuaEditor.invalidate = function() end, function() end, function() end
  local Search = require "mods.functions.SearchCode"
  -- The desktop compiler's source reader can encode literal surrogate pairs in
  -- two UTF-8 triples. Supply the real UTF-8 bytes that Android views return.
  local emoji = string.char(240, 159, 152, 128)
  local orange = string.char(240, 159, 141, 138)
  local deseret = string.char(240, 144, 144, 128)
  local function loadBuffer(path, text, caret)
    session.setCurrent(path)
    buffer = text
    mLuaEditor.setSelection(caret or 0)
  end
  Search.install()
  loadBuffer("/search/a.lua", emoji .. " CAFÉ ____ café")
  mSearchEdit.setText("café")
  assert(search_count.text == "0/2")
  search_down.onClick()
  assert(a == 3 and b == 7 and search_count.text == "1/2", "first navigation uses the first UTF-16 match")
  loadBuffer("/search/b.lua", emoji .. " new café")
  search_down.onClick()
  assert(a == 7 and b == 11, "navigation cannot use cached offsets from another binding")
  buffer = "café at start; selection no longer matches"
  mLuaEditor.setSelection(20, 3)
  mReplaceEdit.setText(orange)
  search_replace_one.onClick()
  assert(buffer == orange .. " at start; selection no longer matches" and a == 2 and b == 2)
  assert(#undo == 1 and undo[1].at == 0 and undo[1].length == 4)
  local stale = session.identity(buffer)
  loadBuffer("/search/a.lua", buffer)
  loadBuffer("/search/b.lua", buffer)
  assert(not editor.replaceBufferRange(stale, buffer, 0, 2, "never", 0) and #undo == 1,
    "an A-B-A transition invalidates replacement even when the buffer is identical")

  loadBuffer("/search/c.lua", "BEGIN aaaaa END")
  mSearchEdit.setText("aa")
  mReplaceEdit.setText("$\\")
  mLuaEditor.setSelection(0, 5)
  search_replace_all.onClick()
  assert(buffer == "BEGIN $\\$\\a END" and message == "Replaced 2" and #undo == 2)
  assert(undo[2].at == 6 and undo[2].length == 4 and undo[2].before == "BEGIN aaaaa END")

  loadBuffer("/search/d.lua", deseret .. "é 中é é_ é́ É " .. emoji .. "é")
  mSearchEdit.setText("é")
  search_options.onClick(search_options)
  assert(popupItems.Outline and popupItems.Outline.onMenuItemClick)
  popupItems.Word.onMenuItemClick()
  assert(search_count.text == "0/2", "wrong Unicode word boundaries at UTF-16 offsets: " .. table.concat(Search.refresh().starts, ", "))
  search_options.onClick(search_options)
  popupItems.Case.onMenuItemClick()
  assert(search_count.text == "0/1")
  loadBuffer("/search/e.lua", "ba-a-a")
  mSearchEdit.setText("a-a")
  mReplaceEdit.setText("")
  search_replace_all.onClick()
  assert(buffer == "ba-", "a rejected overlapping candidate cannot hide a valid whole-word match")
  mSearchEdit.setText("")
  search_replace_all.onClick()
  assert(message == "Enter a term" and #undo == 3)

  local cat = string.char(231, 140, 171)
  S.editor_replace_too_large = "Too large to save"
  saveLimit = 7
  loadBuffer("/search/f.lua", "foo foo")
  mSearchEdit.setText("foo")
  mReplaceEdit.setText(cat .. cat .. cat)
  search_replace_all.onClick()
  assert(buffer == "foo foo" and message == "Too large to save" and #undo == 3,
    "replacement with the same UTF-16 length may exceed the UTF-8 save limit")
  mReplaceEdit.setText(cat)
  search_replace_all.onClick()
  assert(buffer == cat .. " " .. cat and #undo == 4, "a result exactly at the byte limit can be saved")
end
print("PASS search checks the current binding and selection, matches Unicode whole words, and bulk replacement uses one range")

do
  local function menu()
    return { add = function() return {} end, addSubMenu = menu }
  end
  luajava = {createProxy = function(_, proxy) return proxy end, bindClass = function(name)
    if name == "androidx.appcompat.widget.PopupMenu" then
      return function() return {getMenu = menu, getDragToOpenListener = function() end} end
    end
    if name == "com.google.android.material.textview.MaterialTextView" then return {} end
    return bindClass(name)
  end}
  android = { R = { id = { text1 = 1 } } }
  local tabColors = {}
  loadlayout = function(layout)
    assert(layout.singleLine and layout.ellipsize == "middle")
    local label = {}
    label.setId = function(value) label.id = value end
    label.setTextColor = function(value) label.colors = value end
    return label
  end
  local openTabs, tabVisibility = 0, nil
  local preDraw, selectedIndex, scrolledTo
  local observer = {
    isAlive = function() return true end,
    addOnPreDrawListener = function(listener) preDraw = listener end,
    removeOnPreDrawListener = function(listener) assert(preDraw == listener); preDraw = nil end,
  }
  mTab = {
    newTab = function()
      local tab = {view = {setOnTouchListener = function() end}}
      tab.setText = function(text) tab.title = text end
      tab.setContentDescription = function(value) tab.description = value end
      tab.setCustomView = function(value) tab.label = value end
      tab.getPosition = function() return tab.position end
      return tab
    end,
    getTabTextColors = function() return tabColors end,
    addTab = function(tab, position) tab.position = position; openTabs = openTabs + 1 end,
    removeTab = function() openTabs = openTabs - 1 end,
    getTabCount = function() return openTabs end,
    setVisibility = function(value) tabVisibility = value end,
    getViewTreeObserver = function() return observer end,
    getSelectedTabPosition = function() return selectedIndex end,
    setScrollPosition = function(position, offset, selected)
      assert(offset == 0 and selected)
      scrolledTo = position
    end,
  }
  package.loaded["activities.main.Workspace"] = {saveFor = function() end}
  local labels = assert(loadfile(assets .. "mods/utils/TabUtil.lua"))()
  local a, b, c = "/Projects/A/src/main.lua", "/Projects/B/src/main.lua", "/Projects/B/tests/main.lua"
  local tab = labels.add(a, {select = false})
  assert(tab.title == "main.lua" and tab.description == a and tabVisibility == 0)
  assert(tab.label.id == android.R.id.text1 and tab.label.colors == tabColors and tab.view.onLongClick)
  labels.add(c, {select = false})
  assert(labels.label(a) == "main.lua · src" and labels.label(c) == "main.lua · tests")
  selectedIndex = 1
  labels.revealRestored(c)
  assert(preDraw.onPreDraw() and not preDraw and scrolledTo == 1)
  labels.revealRestored(c)
  selectedIndex = 0
  assert(preDraw.onPreDraw() and not preDraw and scrolledTo == 1, "a stale restore must not scroll to another tab")
  labels.add(b, {select = false})
  assert(labels.label(a) == "main.lua · A/src" and labels.label(b) == "main.lua · B/src")
  assert(labels.label(c) == "main.lua · tests")
  labels.remove(b)
  assert(labels.label(a) == "main.lua · src")
end
print("PASS same-name tabs gain the shortest distinguishing parent label and shorten again on close")
print("ALL-PASS")
