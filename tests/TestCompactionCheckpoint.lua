local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local KV = require "mods.utils.LuaKV"
local Store = require "mods.agent.ConversationStore"
local Session = require "mods.agent.SessionState"
local Checkpoint = require "mods.agent.CompactionCheckpoint"

local function encode(value)
  if type(value) == "table" then
    local out = {}
    for key, item in pairs(value) do out[#out + 1] = "[" .. encode(key) .. "]=" .. encode(item) end
    return "{" .. table.concat(out, ",") .. "}"
  end
  if type(value) == "string" then return string.format("%q", value) end
  return tostring(value)
end
local function decode(value) return assert(loadstring("return " .. value))() end

local root = (os.getenv("TEMP") or "/tmp"):gsub("\\", "/") .. "/checkpoint_" .. os.time() .. "_" .. math.random(1000000)
KV.configure({ root = function() return root end, encode = encode, decode = decode })
local project, otherProject = "/Projects/A", "/Projects/B"
local shared = {}
local options = {
  getData = function(key, fallback) return shared[key] or fallback end,
  setData = function(key, value) shared[key] = value; return true end,
  getProjectPath = function() return project end,
  encode = encode,
  decode = decode,
}
local function anotherStore()
  local store = assert(loadfile(assets .. "mods/agent/ConversationStore.lua"))()
  store.configure(options)
  return store
end
local function raw(id) return assert(KV.peek("conversations", id)) end
local function message(role, content) return { role = role, content = content } end
local function tool(id, name) return { id = id, ["function"] = { name = name, arguments = "{}" } } end
local function candidate(summary, through) return { summary = summary, through = through } end
local function basis(store, id, path, messages)
  return assert(store.captureCheckpointBasis(id, path, messages))
end
local function publish(store, id, path, summary, through, captured, messages)
  local ok, checkpoint = store.saveCheckpoint(id, path, candidate(summary, through), captured, messages)
  assert(ok, checkpoint)
  return checkpoint
end

Store.configure(options)
local conv = assert(Store.create("one", project))
local id = conv.id
local messages = {
  { role = "user", content = "需要保留的原文", request_error = "earlier request failure", request_error_kind = "prepare_failed" },
  { role = "assistant", tool_calls = { tool("r1", "read_file") }, response_output = { { type = "function_call", id = "native-r1" } } },
  { role = "tool", tool_call_id = "r1", content = "the full result", tool_ok = true },
  message("assistant", "first answer"),
  message("user", "second turn"),
  message("assistant", "second answer"),
  message("user", "latest stays verbatim"),
}
assert(not Store.captureCheckpointBasis(id, project, messages), "must wait until the original history is durable")
assert(Store.save(id, messages, project))
local stale = anotherStore()
assert(not stale.get(id, project).checkpoint)
local captured = basis(Store, id, project, messages)
for _, invalid in ipairs({ candidate("", 4), candidate("  \n", 4), candidate("bad", 0), candidate("bad", 1), candidate("bad", 2),
  candidate("bad", 4.5), candidate("bad", 7), candidate("bad", math.huge) }) do
  assert(not Store.saveCheckpoint(id, project, invalid, captured, messages))
end
local indexPath = KV.nsPath("conversations") .. "/_index.json"
local indexBefore = assert(KV.read(indexPath))
local first = publish(Store, id, project, "valid first summary", 4, captured, messages)
assert(first.version == 1 and type(first.sourceRevision) == "string" and #first.fingerprint == 64)
assert(KV.read(indexPath) == indexBefore, "checkpoint publication must not rewrite the index")
assert(Checkpoint.commonPrefix(raw(id).messages, messages) == #messages)
assert(raw(id).messages[1].request_error == "earlier request failure")
assert(raw(id).messages[2].response_output[1].id == "native-r1")
local restarted = anotherStore()
assert(restarted.getCheckpoint(id, project).revision == first.revision)
assert(Session.activate(restarted.get(id, project), project)[7].content == messages[7].content)
local localCopy = assert(Session.checkpoint())
localCopy.summary = "external mutation"
assert(Session.checkpoint().summary == first.summary)
print("PASS additive checkpoint validates coverage, preserves raw history and restores on restart")

assert(stale.rename(id, "renamed from another VM", project))
assert(stale.getCheckpoint(id, project).revision == first.revision)
local beforeTail = basis(Store, id, project, messages)
messages[1].request_error = nil
messages[1].request_error_kind = nil
messages[6].content = "updated tail"
messages[#messages + 1] = message("assistant", "stream complete")
assert(Store.save(id, messages, project, { usage = { requests = 2, tokens = 40 } }))
assert(Store.getCheckpoint(id, project).revision == first.revision)
-- A changed tail invalidates the wider in-flight basis, but not its unchanged prefix.
assert(not Store.saveCheckpoint(id, project, candidate("past changed tail", 6), beforeTail, messages))
local afterTail = basis(Store, id, project, messages)
local concurrent = basis(stale, id, project, messages)
local decorated = raw(id).messages
decorated[7].content = "temporary editor text for this request only"
local editorBasis = basis(Store, id, project, decorated)
messages[#messages + 1] = message("assistant", "another appended message")
assert(Store.save(id, messages, project))
local realSet = KV.set
KV.set = function(ns, key, value)
  if ns == "conversations" and key == id then return false end
  return realSet(ns, key, value)
end
local ok, err = Store.saveCheckpoint(id, project, candidate("transient write failure", 6), afterTail, messages)
assert(not ok and err == "checkpoint_write_failed")
assert(Store.getCheckpoint(id, project).revision == first.revision)
KV.set = realSet
local second = publish(Store, id, project, "expanded summary", 6, editorBasis, messages)
assert(raw(id).messages[7].content == "latest stays verbatim")
assert(not stale.saveCheckpoint(id, project, candidate("late competing response", 6), concurrent, messages))
assert(Store.getCheckpoint(id, project).revision == second.revision)
print("PASS title, usage and tail updates preserve evidence; failed and stale writes cannot replace it")

local beforeEdits = basis(Store, id, project, messages)
local original = messages[1].content
messages[1].content = "changed only in the working set"
assert(not Store.getCheckpoint(id, project, messages))
assert(not Store.saveCheckpoint(id, project, candidate("stale request", 6), beforeEdits, messages))
assert(Store.getCheckpoint(id, project).revision == second.revision)
assert(Store.save(id, messages, project))
assert(not Store.getCheckpoint(id, project))
messages[1].content = original
assert(stale.save(id, messages, project))
assert(not Store.getCheckpoint(id, project))
assert(not Store.saveCheckpoint(id, project, candidate("edit and revert is still stale", 6), beforeEdits, messages))

local restored = publish(Store, id, project, "new summary", 6, basis(Store, id, project, messages), messages)
Session.activate(Store.get(id, project), project)
assert(Session.checkpoint().revision == restored.revision)
assert(Session.undoTurn())
assert(not Session.checkpoint(), "the newest real user would be covered")
assert(Session.undoTurn())
assert(Session.redoTurn() and Session.redoTurn())
assert(not Session.checkpoint(), "in-memory undo of covered messages must not resurrect the summary on redo")
assert(Store.getCheckpoint(id, project).revision == restored.revision, "only the workset was undone")
print("PASS disk edit/revert and in-memory covered undo/redo cannot revive a stale summary")

-- Legacy import is optional and can preserve existing coverage in the same scope.
local imported = raw(id)
shared.ai_conversations = encode({ imported })
assert(not Store.getCheckpoint(id, project), "no publication while legacy history is pending")
local loaded, importError = Store.load(true)
assert(#loaded == 1 and not importError and not shared.ai_conversations)
assert(Store.getCheckpoint(id, project).revision == restored.revision)
local invalidCheckpoint = raw(id)
invalidCheckpoint.checkpoint = ""
assert(KV.set("conversations", id, invalidCheckpoint))
assert(not Store.getCheckpoint(id, project))
invalidCheckpoint.checkpoint = imported.checkpoint
invalidCheckpoint.checkpoint.fingerprint = string.rep("a", 64)
assert(KV.set("conversations", id, invalidCheckpoint))
assert(not Store.getCheckpoint(id, project))
assert(Checkpoint.commonPrefix(Store.get(id, project).messages, messages) == #messages)
local repaired = publish(Store, id, project, "repair without changing history", 6, basis(Store, id, project, messages), messages)
assert(repaired.revision ~= restored.revision)
print("PASS import preserves validated coverage and a corrupt fingerprint is ignored")

local secondConversation = assert(Store.create("other", project))
assert(Store.save(secondConversation.id, messages, project))
local scoped = basis(Store, id, project, messages)
assert(not Store.saveCheckpoint(secondConversation.id, project, candidate("wrong conversation", 4), scoped, messages))
assert(not Store.saveCheckpoint(id, otherProject, candidate("wrong project", 4), scoped, messages))
Session.activate(Store.get(id, project), project)
assert(Session.checkpoint())
assert(KV.set("project_migrations", "pending_rename", { oldPath = project, newPath = otherProject }))
assert(not Session.checkpoint())
assert(not Store.captureCheckpointBasis(id, project, messages))
assert(KV.delete("project_migrations", "pending_rename"))
assert(Store.reassociateProject(project, otherProject))
assert(not Session.checkpoint() and not Store.getCheckpoint(id, otherProject))
assert(not Store.saveCheckpoint(id, project, candidate("late before rename", 4), scoped, messages))
assert(Store.reassociateProject(otherProject, project))
assert(not Store.saveCheckpoint(id, project, candidate("old scope after rename back", 4), scoped, messages))
local beforeDelete = basis(stale, id, project, messages)
assert(Store.delete(id, project))
assert(not stale.saveCheckpoint(id, project, candidate("late after delete", 4), beforeDelete, messages))
assert(not KV.exists("conversations", id))
print("PASS publication respects conversation identity, project rename and deletion")

local fileVersion, removedVersion = string.rep("a", 64), string.rep("b", 64)
local function change(path, version, state) return { path = path, afterVersion = version, afterKind = state } end
local function result(scope, changes, outcome)
  return { scopeId = scope, transactionId = "local-only", outcome = outcome or "committed",
    commitState = outcome and "unknown" or "COMMITTED", changes = changes }
end
local history = {
  message("user", "older"),
  { role = "assistant", tool_calls = { tool("w", "write_file"), tool("p", "run_subtask"), tool("r", "read_file"), tool("f", "read_file") } },
  { role = "tool", tool_call_id = "w", file_result = result(project, {
    change(project .. "/main.lua", fileVersion, "file"), change(project .. "/../outside", fileVersion, "file"),
    change(project .. "2/neighbour.lua", fileVersion, "file"), change(project .. "/unversioned", "mtime", "file"),
  }) },
  { role = "tool", tool_call_id = "p", tool_ok = false, child_file_results = {
    { file_result = result(project, { change(project .. "/gone.lua", removedVersion, "missing") }) },
    { file_result = result(otherProject, { change(project .. "/wrong-scope.lua", fileVersion, "file") }) },
    { file_result = result(project, { change(project .. "/uncertain.lua", fileVersion, "file") }, "partial") },
  } },
  { role = "tool", tool_call_id = "r", tool_ok = true,
    file_read = { scopeId = project, path = project .. "/read.lua", version = fileVersion, kind = "file" } },
  { role = "tool", tool_call_id = "f", tool_ok = false,
    file_read = { scopeId = project, path = project .. "/failed.lua", version = fileVersion, kind = "file" } },
  message("user", "latest"),
}
local facts = Checkpoint.fileCandidates(history, 6, project)
assert(#facts == 3 and facts[1].path == "read.lua" and facts[2].path == "gone.lua" and facts[3].path == "main.lua")
assert(facts[2].state == "missing" and facts[2].version == removedVersion)
assert(not facts[2].transactionId and not facts[2].scopeId)
local checks = 0
facts = Checkpoint.fileFacts(history, 6, project, function(relative)
  checks = checks + 1
  if relative == "read.lua" then return { version = fileVersion, kind = "file" } end
  if relative == "gone.lua" then return { version = fileVersion, kind = "file" } end
  return nil -- disk or transaction state cannot be confirmed
end)
assert(checks == 3 and #facts == 1 and facts[1].path == "read.lua")

local factsConversation = assert(Store.create("facts", project))
assert(Store.save(factsConversation.id, history, project))
local withFacts = {
  summary = "checked file evidence",
  through = 6,
  facts = {
    { path = "read.lua", version = fileVersion, state = "file", transactionId = "ignored", rawPath = project .. "/read.lua" },
    { path = "main.lua", version = removedVersion, state = "file" },
    { path = "gone.lua", version = removedVersion, state = "file" },
    { path = "outside.lua", version = fileVersion, state = "file" },
    { path = project .. "/main.lua", version = fileVersion, state = "file" },
    { path = "gone.lua", version = removedVersion, state = "missing" },
    { path = "read.lua", version = fileVersion, state = "file" },
  },
}
local savedFacts, persisted = Store.saveCheckpoint(factsConversation.id, project, withFacts,
  basis(Store, factsConversation.id, project, history), history)
assert(savedFacts, persisted)
local storedFacts = raw(factsConversation.id).checkpoint.facts
assert(#storedFacts == 2 and storedFacts[1].path == "read.lua" and storedFacts[2].path == "gone.lua")
assert(not storedFacts[1].transactionId and not storedFacts[1].rawPath)
assert(#anotherStore().getCheckpoint(factsConversation.id, project).facts == 2)
Session.activate(Store.get(factsConversation.id, project), project)
assert(#Session.checkpoint().facts == 2)

for n = 1, 24 do history[3].file_result.changes[#history[3].file_result.changes + 1] = change(project .. "/" .. n, fileVersion, "file") end
assert(#Checkpoint.fileCandidates(history, 6, project) == 8)
checks = 0
Checkpoint.fileFacts(history, 6, project, function() checks = checks + 1 end)
assert(checks == 8)
assert(#Checkpoint.fileCandidates(history, 5, project) == 0, "partial tool units cannot contribute facts")
print("PASS file facts use real versioned evidence, bound observations and persist only matched confirmations")
print("ALL-PASS")
