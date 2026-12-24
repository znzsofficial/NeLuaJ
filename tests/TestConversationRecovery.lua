local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local KV = require "mods.utils.LuaKV"
local function ser(value)
  if type(value) == "table" then
    local out = {}
    for k, v in pairs(value) do out[#out + 1] = "[" .. ser(k) .. "]=" .. ser(v) end
    return "{" .. table.concat(out, ",") .. "}"
  end
  if type(value) == "string" then return string.format("%q", value) end
  return tostring(value)
end
local function de(text) return assert(loadstring("return " .. text))() end
local base = (os.getenv("TEMP") or "/tmp"):gsub("\\", "/") .. "/conv_recovery_" .. os.time() .. "_" .. math.random(1000000)
local realSet, realWrite, realGet = KV.set, KV.writeAtomic, KV.get
local root, shared, options
local function fresh(name, legacy)
  root = base .. "_" .. name
  KV.configure({ root = function() return root end, encode = ser, decode = de })
  shared = { ai_conversations = legacy and ser(legacy) }
  options = { getData = function(k, d) if shared[k] ~= nil then return shared[k] end; return d end,
    setData = function(k, v) shared[k] = v; return true end, encode = ser, decode = de,
    getProjectPath = function() return "/Projects/A" end }
  local store = assert(loadfile(assets .. "mods/agent/ConversationStore.lua"))()
  store.configure(options)
  return store
end
local function restart()
  local store = assert(loadfile(assets .. "mods/agent/ConversationStore.lua"))()
  store.configure(options)
  return store
end
local function legacy()
  return { { name = "first", projectPath = "/Projects/A", messages = { { role = "user", content = "kept" } } },
    { id = "second", name = "second", projectPath = "/Projects/A", messages = {} } }
end

for _, failure in ipairs({ "record", "index" }) do
  local cs = fresh(failure, legacy())
  KV.set = function(ns, key, value)
    if failure == "record" and ns == "conversations" and key == "second" then return false end
    return realSet(ns, key, value)
  end
  KV.writeAtomic = function(path, value)
    if failure == "index" and path == root .. "/conversations/_index.json" then return false end
    return realWrite(path, value)
  end
  local rows, err = cs.load(true)
  local expected = failure == "record" and "record_write_failed:second" or "index_write_failed"
  assert(#rows == 2 and err == expected, failure .. ": " .. tostring(err) .. " rows=" .. #rows)
  local firstId = rows[1].id
  assert(shared.ai_conversations ~= nil)
  local again, forceError = cs.load(true)
  assert(forceError and again[1].id == firstId and #again == 2)
  local restarted, restartError = restart().load(true)
  assert(restartError and #restarted == 2 and restarted[1].id == firstId)
  KV.set, KV.writeAtomic = realSet, realWrite
  local recovered = restart()
  local all, successError = recovered.load(true)
  assert(not successError and #all == 2 and all[1].id == firstId)
  assert(shared.ai_conversations == nil and #recovered.loadIndex(true) == 2)
  print("PASS legacy " .. failure .. " failure preserves source and stable IDs across force/restart")
end

-- Simulate a pre-existing partial index (also covers older broken migrations).
local cs = fresh("partial_index", legacy())
assert(realSet("conversations", "second", legacy()[2]))
assert(realWrite(root .. "/conversations/_index.json", ser({ { id = "second", name = "second" } })))
local all, err = cs.load(true)
assert(not err and #all == 2 and shared.ai_conversations == nil)
print("PASS partial index never hides the remaining legacy records")

cs = fresh("indexed_missing_record", legacy())
assert(realWrite(root .. "/conversations/_index.json", ser({ { id = "second", name = "second" } })))
local restored, restoreError = cs.load(true)
assert(not restoreError and #restored == 2 and KV.exists("conversations", "second") and not shared.ai_conversations)
print("PASS legacy migration writes indexed-but-missing records instead of dropping source rows")

-- Lightweight forced reads must not touch record bodies, even with no cache.
cs = restart()
local bodyReads = 0
KV.get = function(ns, key, fallback)
  if ns == "conversations" then bodyReads = bodyReads + 1; error("message body loaded") end
  return realGet(ns, key, fallback)
end
local index, indexError = cs.loadIndex(true)
assert(not indexError and #index == 2 and bodyReads == 0 and index[1].messages == nil)
index[1].name = "changed"
assert(cs.loadIndex(true)[1].name ~= "changed")
KV.get = realGet
print("PASS forced lightweight index reads open zero message records and isolate metadata")

assert(realWrite(root .. "/conversations/_index.json", "broken"))
local broken, brokenError = cs.loadIndex(true)
assert(#broken == 0 and brokenError == "index_corrupt")
assert(cs.create("must not overwrite", "/Projects/A") == nil)
print("PASS corrupt index reports failure and blocks destructive replacement")

local realRead = KV.read
KV.read = function(path)
  if path == root .. "/conversations/_index.json" then return nil, "read_failed" end
  return realRead(path)
end
local unreadable, readError = cs.loadIndex(true)
assert(#unreadable == 0 and readError == "index_read_failed")
KV.read = realRead
print("PASS index I/O failure is not reported as an empty success")

do
  local store = fresh("corrupt_shape")
  local row = assert(store.create("original", "/Projects/A"))
  local path = root .. "/conversations/_index.json"
  local body = root .. "/conversations/" .. row.id .. ".json"
  local indexBytes, recordBytes = assert(realRead(path)), assert(realRead(body))
  for _, id in ipairs({false, {}, " ", " _index", row.id .. " "}) do
    local damaged = ser({{id = id}})
    assert(realWrite(path, damaged))
    local _, reason = store.loadIndex(true)
    assert(reason == "index_corrupt" and not store.create("blocked", row.projectPath))
    assert(realRead(path) == damaged and realRead(body) == recordBytes)
  end
  assert(realWrite(path, indexBytes))
  local hole = { [1] = {role = "user", content = "start"}, [3] = {role = "assistant", content = "tail"} }
  assert(not store.save(row.id, hole, row.projectPath) and realRead(body) == recordBytes)
  for _, messages in ipairs({"invalid", hole, {hole[1], false, hole[3]}}) do
    row.messages = messages
    assert(realSet("conversations", row.id, row))
    local damaged = assert(realRead(body))
    local _, reason = restart().load(true)
    assert(reason == "record_corrupt:" .. row.id and not store.rename(row.id, "blocked", row.projectPath))
    assert(realRead(path) == indexBytes and realRead(body) == damaged)
  end
  assert(realWrite(body, recordBytes))
  options.encode = function() return nil end
  local deleted, reason = store.delete(row.id, row.projectPath)
  assert(not deleted and reason == "index_encode_failed")
  assert(realRead(path) == indexBytes and realRead(body) == recordBytes)
  options.encode = ser
  assert(restart().get(row.id, row.projectPath).name == "original")
  print("PASS malformed IDs and damaged histories block writes; failed index encoding preserves deleted data")
end

cs = fresh("journal_failure", legacy())
KV.set = function(ns, key, value)
  if ns == "conversations" and key == "_legacy_migration" then return false end
  return realSet(ns, key, value)
end
local pending, journalError = cs.load(true)
assert(#pending == 2 and journalError == "legacy_journal_write_failed" and shared.ai_conversations)
assert(not KV.exists("conversations", "second"))
KV.set = realSet
assert(#restart().load(true) == 2 and not shared.ai_conversations)
print("PASS journal failure prevents record writes and retains the full source")

cs = fresh("invalid_legacy")
shared.ai_conversations = "not valid data"
local invalid, invalidError = cs.load(true)
assert(#invalid == 0 and invalidError == "legacy_corrupt" and shared.ai_conversations == "not valid data")
assert(cs.create("must not replace source", "/Projects/A") == nil)
print("PASS invalid legacy data remains intact and returns an explicit error")

do
  local rows = legacy()
  rows[2].messages = { [2] = {role = "user", content = "recoverable"} }
  local store = fresh("invalid_legacy_messages", rows)
  local original = shared.ai_conversations
  local _, reason = store.load(true)
  assert(reason == "legacy_corrupt" and shared.ai_conversations == original)
  assert(not KV.exists("conversations", "second"))
  print("PASS a sparse legacy history is not migrated as an empty conversation")
end

cs = fresh("cleanup_failure", legacy())
local normalSetter = options.setData
options.setData = function(k, v) if k == "ai_conversations" then return false end; return normalSetter(k, v) end
local kept, cleanupError = cs.load(true)
assert(#kept == 2 and cleanupError == "legacy_cleanup_failed" and shared.ai_conversations)
options.setData = normalSetter
assert(#restart().load(true) == 2 and shared.ai_conversations == nil)
print("PASS source cleanup failure is retryable after records and index commit")

-- Existing stale-view deletion protection remains in effect.
cs = fresh("multi_view")
local one = assert(cs.create("one", "/Projects/A"))
assert(cs.save(one.id, { { role = "user", content = "one" } }, "/Projects/A"))
local other = restart()
assert(#other.load() == 1)
local two = assert(cs.create("two", "/Projects/A"))
assert(other.rename(one.id, "renamed", "/Projects/A"))
assert(#cs.loadIndex(true) == 2)
assert(cs.delete(one.id, "/Projects/A"))
assert(other.save(one.id, { { role = "user", content = "stale" } }, "/Projects/A"))
local final = cs.loadIndex(true)
assert(#final == 1 and final[1].id == two.id and not KV.exists("conversations", one.id))
print("PASS stale view preserves foreign creates and cannot resurrect deletion")

cs = fresh("target_io")
local project = "/Projects/A"
local target = assert(cs.create("", project))
local selected = assert(cs.create("selected", project))
local foreign = assert(cs.create("foreign", "/Projects/B"))
assert(cs.setCurrent(selected.id, project))
local editor = restart()
assert(#editor.load() == 3 and #editor.get(target.id).messages == 0)
local staleEmpty = restart()
assert(#staleEmpty.get(target.id).messages == 0)

local history = { { role = "user", content = "first turn" }, { role = "assistant", content = "answer" },
  { role = "user", content = "another turn" } }
local function publish(record, summary)
  local basis = assert(cs.captureCheckpointBasis(record.id, record.projectPath, history))
  local ok, checkpoint = cs.saveCheckpoint(record.id, record.projectPath, { summary = summary, through = 2 }, basis, history)
  assert(ok, checkpoint)
  return checkpoint
end
assert(cs.save(target.id, history, project, { usage = { tokens = 12 }, todos = { { text = "keep" } } }))
assert(cs.rename(target.id, "Title from another view", project))
local targetCheckpoint = publish(target, "target checkpoint")
assert(cs.save(foreign.id, history, foreign.projectPath))
local foreignCheckpoint = publish(foreign, "foreign checkpoint")
assert(not staleEmpty.save(target.id, {}, project), "the empty-save guard must use durable history")

local namespace = KV.nsPath("conversations") .. "/"
local indexPath = namespace .. "_index.json"
local targetPath = namespace .. target.id .. ".json"
local foreignPath = namespace .. foreign.id .. ".json"
local foreignBefore = assert(realRead(foreignPath))
local function onlyTargetIO(action)
  local realOpen = io.open
  local reads, writes = {}, {}
  io.open = function(path, mode)
    local counts = mode == "rb" and reads or writes
    counts[path] = (counts[path] or 0) + 1
    return realOpen(path, mode)
  end
  local ran, saved, err = pcall(action)
  io.open = realOpen
  assert(ran, saved)
  assert(saved, err)
  -- One read from the store, one from LuaKV's desktop atomic-replace fallback.
  assert(reads[indexPath] == 2 and reads[targetPath] == 2, "expected one store read per file")
  reads[indexPath], reads[targetPath] = nil, nil
  assert(next(reads) == nil, "unexpected read: " .. tostring(next(reads)))
  assert(writes[indexPath .. ".tmp"] == 1 and writes[targetPath .. ".tmp"] == 1)
  writes[indexPath .. ".tmp"], writes[targetPath .. ".tmp"] = nil, nil
  assert(next(writes) == nil, "unexpected write: " .. tostring(next(writes)))
end

history[4] = { role = "assistant", content = "updated tail" }
onlyTargetIO(function()
  return editor.save(target.id, history, project, { checkpoint = {}, checkpointSource = {} })
end)
assert(KV.get("conversations", target.id).name == "Title from another view")
onlyTargetIO(function() return editor.save(target.id, history, project) end)
local cold = restart()
onlyTargetIO(function() return cold.rename(target.id, " Final title ", project) end)
cold.invalidate()
onlyTargetIO(function() return cold.save(target.id, history, project, { usage = { tokens = 40 } }) end)
assert(realRead(foreignPath) == foreignBefore)
assert(cold.getCheckpoint(target.id, project).revision == targetCheckpoint.revision)
assert(cold.getCheckpoint(foreign.id, foreign.projectPath).revision == foreignCheckpoint.revision)
local loaded = editor.load()
assert(loaded[1].id == target.id and loaded[2].id == selected.id and loaded[3].id == foreign.id)
assert(loaded[3].checkpoint.revision == foreignCheckpoint.revision and #loaded[3].messages == 3)
local metadata = cold.loadIndex()[1]
assert(metadata.name == "Final title" and metadata.usage.tokens == 40 and metadata.messageCount == 4)
assert(cold.get(target.id).todos[1].text == "keep")
loaded[1].messages[1].content = "detached load"
cold.list(project)[1].conversation.todos[1].text = "detached list"
local current, selectedIndex = cold.current(project)
assert(current.id == selected.id and selectedIndex == 2)
current.name = "detached current"
assert(cold.current(project).name == "selected")
assert(editor.get(target.id).messages[1].content == "first turn" and cold.get(target.id).todos[1].text == "keep")
print("PASS warm, cold and invalidated saves/renames touch only their target and index; edits keep fresh metadata and checkpoints")

local indexBefore = assert(realRead(indexPath))
local targetBefore = assert(realRead(targetPath))
local encodeIndex = options.encode
options.encode = function() return nil end
local saved, saveError = editor.rename(target.id, "index encode fails", project)
options.encode = encodeIndex
assert(not saved and saveError == "index_encode_failed")
assert(realRead(indexPath) == indexBefore and realRead(targetPath) == targetBefore)

KV.set = function(ns, key, value)
  if ns == "conversations" and key == target.id then return false end
  return realSet(ns, key, value)
end
saved, saveError = editor.rename(target.id, "record write fails", project)
KV.set = realSet
assert(not saved and saveError == "record_write_failed:" .. target.id)
assert(realRead(indexPath) == indexBefore and realRead(targetPath) == targetBefore)

KV.writeAtomic = function(path, value)
  if path == indexPath then return false end
  return realWrite(path, value)
end
saved, saveError = editor.rename(target.id, "index write fails", project)
KV.writeAtomic = realWrite
assert(not saved and saveError == "index_write_failed" and realRead(indexPath) == indexBefore)
onlyTargetIO(function() return editor.rename(target.id, "retried title", project) end)
assert(editor.loadIndex()[1].name == "retried title")

local realOpen = io.open
io.open = function(path, mode)
  if path == targetPath and mode == "rb" then return nil, "permission denied" end
  return realOpen(path, mode)
end
saved, saveError = editor.save(target.id, history, project)
io.open = realOpen
assert(not saved and saveError == "record_read_failed:" .. target.id)

assert(realWrite(foreignPath, "broken"))
onlyTargetIO(function() return editor.save(target.id, history, project) end)
local _, corruptError = editor.load()
assert(corruptError == "record_corrupt:" .. foreign.id and #editor.loadIndex() == 3)
saved, saveError = editor.rename(foreign.id, "must not overwrite", foreign.projectPath)
assert(not saved and saveError == corruptError and realRead(foreignPath) == "broken")
onlyTargetIO(function() return editor.clear(target.id, project) end)
local cleared = assert(KV.get("conversations", target.id))
assert(#cleared.messages == 0 and #cleared.todos == 0 and cleared.usage.tokens == 40)
assert(not editor.getCheckpoint(target.id, project) and realRead(foreignPath) == "broken")
print("PASS targeted writes report real failures, and the body reader reports unrelated corruption without overwriting it")

cs = fresh("old_index_rows")
indexPath = KV.nsPath("conversations") .. "/_index.json"
targetPath = KV.nsPath("conversations") .. "/first.json"
local oldIndex = {}
for _, id in ipairs({ "first", "second" }) do
  local record = { id = id, projectPath = project, name = id, createdAt = "legacy", messages = {} }
  assert(realSet("conversations", id, record))
  oldIndex[#oldIndex + 1] = { id = id, projectPath = project, name = id }
end
assert(realWrite(indexPath, ser(oldIndex)))
onlyTargetIO(function() return cs.save("first", history, project) end)
assert(cs.loadIndex()[1].id == "first" and cs.list(project)[1].id == "first")
assert(cs.current(project).id == "second")
print("PASS older indexed files without sequence metadata retain their order after a targeted save")

cs = fresh("rename_scope")
local moved = assert(cs.create("moving", project))
assert(cs.save(moved.id, history, project))
editor = restart()
assert(editor.get(moved.id, project))
local staleDelete = restart()
assert(staleDelete.get(moved.id, project))
local destination = "/Projects/C"
indexPath = KV.nsPath("conversations") .. "/_index.json"
KV.writeAtomic = function(path, value)
  if path == indexPath then return false end
  return realWrite(path, value)
end
local movedOK, moveError = cs.reassociateProject(project, destination)
KV.writeAtomic = realWrite
assert(not movedOK and moveError == "index_write_failed")
local scopeError = "record_scope_changed:" .. moved.id
saved, saveError = editor.rename(moved.id, "stale title", project)
assert(not saved and saveError == scopeError)
saved, saveError = editor.save(moved.id, history, destination)
assert(not saved and saveError == scopeError)
assert(cs.reassociateProject(project, destination))
assert(not staleDelete.delete(moved.id, project))
local durable = assert(KV.get("conversations", moved.id))
assert(durable.projectPath == destination and durable.name == "moving" and #durable.messages == #history)
print("PASS interrupted reassociation blocks both project scopes and a stale delete leaves relocated history intact")

local deleting = assert(cs.create("interrupted deletion", project))
assert(KV.delete("conversations", deleting.id))
saved, saveError = cs.save(deleting.id, history, project)
assert(not saved and saveError == "record_missing:" .. deleting.id and not KV.exists("conversations", deleting.id))
print("PASS an indexed but missing target cannot be resurrected by a save")
print("ALL-PASS")
