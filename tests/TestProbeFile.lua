local assets = ASSETS or "legacy/app/src/main/assets/"
local ProbeFile = assert(loadfile(assets .. "../../soraProbe/assets/ProbeFile.lua"))()
local session = assert(loadfile(assets .. "mods/editor/EditorSession.lua"))()
local path = "/private/sample.lua"
local disk, draft, writes, failDraft, partial = "original", nil, 0
local function version() return "v:" .. disk end
local storage = {}
function storage.observe(p)
  assert(p == path)
  if not disk then return {kind = "missing"} end
  return {kind = "file", text = disk, version = version()}
end
function storage.readDraft() return draft end
function storage.writeDraft(value)
  if failDraft then return false end
  draft = value
  return true
end
function storage.save(p, text, expected)
  assert(p == path)
  writes = writes + 1
  if expected ~= version() then
    return {outcome = "rejected", error = {code = "CONFLICT"}}
  end
  disk = text
  if partial then
    if partial == "race" then disk = "late writer" end
    return {outcome = "partial", observedVersion = version()}
  end
  return {outcome = "committed", version = version()}
end
local function new() return ProbeFile.new(path, session, storage) end
local file = new()
local text, caret, status = file.open()
assert(text == disk and caret == 0 and status == "opened")
assert(file.save(text, 1) and writes == 0)
assert(file.pause("manual", 4) and draft.text == "manual" and disk == "original")
local old = file
file = new()
text, caret, status = file.open()
assert(text == "manual" and caret == 4 and status == "recovered")
assert(not old.pause("late callback", 1) and draft.text == "manual")
assert(file.save(text, 2) and disk == "manual" and not draft)
local binding = session.identity()
text, caret, status = file.open()
assert(text == "manual" and caret == 2 and not session.isBinding(binding))
print("PASS draft survives recreation, switching after save rebinds the same sample")

disk = "remote" -- same path and length as "manual"
local saved
saved, status = file.save("local", 3)
assert(not saved and status == "conflict" and disk == "remote" and draft.text == "local")
local count = writes
file = new()
text, caret, status = file.open()
assert(status == "conflict" and text == "local" and caret == 3)
assert(not file.save(text, caret) and writes == count)
assert(not file.restore(text, caret))
text, caret, status = file.reload(text, caret)
assert(status == "reloaded" and text == "remote" and file.hasDraft())
assert(file.pause(text, 1))
file = new()
assert(file.open() == "remote" and file.hasDraft())
assert(not file.restore("new edits", 2))
disk = "latest"
assert(not file.restore("remote", 1) and writes == count)
assert(file.reload("remote", 1) == "latest")
text, caret, status = file.restore("latest", 1)
assert(status == "restored" and text == "local" and caret == 3 and disk == "latest")
assert(file.save(text, caret) and disk == "local" and not file.hasDraft())
print("PASS equal-length rewrite requires reload and explicit recovery before a new save")

failDraft = true
assert(not file.save("unprotected", 2) and disk == "local")
assert(not file.reload("unprotected", 2))
failDraft = false
partial = "published"
saved, status = file.save("mine", 1)
assert(not saved and status == "partial" and disk == "mine")
assert(file.save("mine", 1) and not draft)
partial = "race"
saved, status = file.save("another", 2)
assert(not saved and status == "partial" and disk == "late writer")
assert(not file.save("another", 2) and draft.text == "another" and disk == "late writer")
disk = nil
assert(not file.reload("another", 2) and draft.text == "another")
print("PASS failed draft, missing file, partial publish and competing late writer fail safely")
print("ALL-PASS")
