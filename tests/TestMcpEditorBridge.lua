local ASSETS = ASSETS or "legacy/app/src/main/assets/"
package.path = ASSETS .. "?.lua;" .. package.path
-- Execute the real bridge; Android, codec and mutation/editor IO are boundaries.
local messages, serial = {}, 0
local codec = {
  encode = function(value)
    serial = serial + 1
    local key = "encoded:" .. serial
    messages[key] = value
    return key
  end,
  decode = function(key) return assert(messages[key], "invalid JSON") end,
}
package.loaded.json = codec
local registered, unregistered, reconciled, finished, refreshed, invalidated = 0, 0, 0, 0, 0, 0
local function newActivity()
  return { invalidateOptionsMenu = function() invalidated = invalidated + 1 end }
end
activity = newActivity()
MainActivity = { RecyclerView = { update = function() refreshed = refreshed + 1 end } }
local uuid = 0
luajava = { bindClass = function(name)
  if name == "java.util.UUID" then return { randomUUID = function() uuid = uuid + 1; return "host-" .. uuid end } end
  assert(name == "com.nekolaska.mcp.server.McpMutationHost")
  return {
    registerEditor = function(host) assert(host == activity); registered = registered + 1 end,
    unregisterEditor = function(host) assert(host == activity); unregistered = unregistered + 1 end,
  }
end }
local scope, current, prepareMode = "/p", true, "ok"
local prepareCalls, recoveryCalls = 0, 0
local recoveryMode, finishMode = "ok", "ok"
local context = {
  snapshot = function() return { scopePath = scope } end,
  isCurrent = function(value, kind) assert(value.scopePath == "/p" and kind == "project"); return current end,
}
package.loaded["mods.project.ProjectContext"] = context
local snapshot = { scope = { scopePath = "/p" }, buffer = "UI-only" }
local recoverySnapshot = { scope = { scopePath = "/p" }, recovery = true }
local result = { outcome = "committed", scopeId = "/p", transactionId = "fixture-transaction",
  changes = {{ kind = "write", path = "/p/a.lua", afterKind = "file", afterVersion = "published" }} }
local editor = {
  prepareFileOperation = function(name, args, token)
    assert(name == "write_file" and args.path == "a.lua" and token == "lock")
    prepareCalls = prepareCalls + 1
    if prepareMode == "throw" then error("save failed") end
    if prepareMode == "nil" then return nil end
    return snapshot
  end,
  captureRecovery = function(value)
    assert(value == result)
    recoveryCalls = recoveryCalls + 1
    if recoveryMode == "unavailable" then return nil, "editor_unavailable" end
    return recoverySnapshot
  end,
  finishFileOperation = function(value, outcome)
    assert((value == snapshot or value == recoverySnapshot) and outcome == result)
    if finishMode == "draft_failed" then return false, "draft persistence failed" end
    finished = finished + 1
    return true
  end,
}
package.loaded["mods.utils.EditorUtil"] = editor
package.loaded["mods.agent.AgentStorage"] = {}
package.loaded["mods.files.FileMutationService"] = { new = function(options)
  assert(options.context == context and options.prepareRecovery == editor.captureRecovery)
  return { reconcilePending = function() reconciled = reconciled + 1 end }
end }
local newBridge = assert(loadfile(ASSETS .. "mods/mcp/EditorBridge.lua"))
local bridge = newBridge()
local function dispatch(request)
  request.scopePath = request.scopePath or "/p"
  return codec.decode(bridge.dispatch(codec.encode(request)))
end
local function prepare()
  return dispatch({ action = "prepare", name = "write_file", args = { path = "a.lua" }, token = "lock" })
end
local function finish(key) return dispatch({ action = "finish", snapshot = key, result = result }) end
bridge.register()
assert(registered == 1 and reconciled == 1)
local captured = prepare()
assert(type(captured.snapshot) == "string" and captured.buffer == nil and captured.scope == nil,
  "only an opaque snapshot identity may cross the worker boundary")
assert(finish(captured.snapshot).synced and finished == 1 and refreshed == 1 and invalidated == 1)
assert(finish(captured.snapshot).message == "editor_binding_stale" and finished == 1,
  "finish must consume the snapshot exactly once")
captured = prepare()
current = false
assert(finish(captured.snapshot).message == "editor_binding_stale" and finished == 1)
current = true
assert(finish(captured.snapshot).message == "editor_binding_stale")
assert(dispatch({ action = "prepare", scopePath = "/other" }).message == "scope_stale")
assert(dispatch({ action = "unknown" }).message == "unknown_editor_action")
assert(codec.decode(bridge.dispatch("broken")).error)
prepareMode = "throw"
assert(prepare().error and finished == 1)
prepareMode = "nil"
assert(prepare().snapshot == nil)
prepareMode = "ok"
captured = dispatch({ action = "recovery", result = result })
assert(finish(captured.snapshot).synced and finished == 2)
captured = prepare()
bridge.unregister()
assert(unregistered == 1 and finish(captured.snapshot).message == "editor_binding_stale")
bridge.register()
assert(registered == 2 and reconciled == 2)
captured = prepare()
for i = 1, 64 do prepare() end
assert(finish(captured.snapshot).message == "editor_binding_stale",
  "unclaimed snapshot retention must be bounded")
assert(finish(prepare().snapshot).synced and finished == 3)

local oldKey, unavailableKey = prepare().snapshot, prepare().snapshot
local preparesBeforeRebuild, recoveriesBeforeRebuild = prepareCalls, recoveryCalls
bridge.unregister()
activity = newActivity()
bridge = newBridge()
assert(finish(oldKey).message == "editor_binding_stale" and recoveryCalls == recoveriesBeforeRebuild)
bridge.register()
assert(dispatch({action = "finish", scopePath = "/other", snapshot = oldKey, result = result}).message == "scope_stale")
result.scopeId = "/other"
assert(finish(oldKey).message == "editor_binding_stale")
result.scopeId, result.outcome = "/p", "rejected"
assert(finish(oldKey).message == "editor_binding_stale" and recoveryCalls == recoveriesBeforeRebuild)
result.outcome, recoveryMode = "committed", "unavailable"
assert(finish(unavailableKey).message == "editor_unavailable" and finished == 3)
recoveryMode = "ok"
assert(finish(oldKey).synced and finished == 4 and recoveryCalls == recoveriesBeforeRebuild + 2)
assert(finish(oldKey).message == "editor_binding_stale" and recoveryCalls == recoveriesBeforeRebuild + 2)
assert(prepareCalls == preparesBeforeRebuild, "a rebuilt Activity must recapture from effects, never save on prepare")

finishMode = "draft_failed"
local deferred = finish(prepare().snapshot)
assert(not deferred.synced and deferred.message == "draft persistence failed" and result.outcome == "committed")
finishMode = "ok"
captured = dispatch({ action = "recovery", result = result })
assert(finish(captured.snapshot).synced and finished == 5, "a committed result must remain available for a later sync")
local localReconciles = 0
local oldRefreshes = refreshed
bridge.register({ reconcilePending = function(done)
  localReconciles = localReconciles + 1
  done({recovered=true}, true)
end })
assert(localReconciles == 1 and reconciled == 3 and refreshed == oldRefreshes + 1,
  "resume delegates once to the configured service and refreshes the tree after replay")
print("ALL-PASS MCP editor bridge snapshots, shared Activity recovery, and deferred synchronization")
