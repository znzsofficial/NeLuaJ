-- UI-owned snapshots never cross into the worker Lua state.
local M = {}
local Host = luajava.bindClass('com.nekolaska.mcp.server.McpMutationHost')
local Context = require('mods.project.ProjectContext')
local Editor = require('mods.utils.EditorUtil')
local Storage = require('mods.agent.AgentStorage')
local snapshots, retainedKeys, sequence = {}, {}, 0
local identity = tostring(luajava.bindClass('java.util.UUID').randomUUID())
local registered = false
local recovery = require('mods.files.FileMutationService').new({
  context=Context,
  json=require('json'),
  prepareRecovery=Editor.captureRecovery,
  finish=function(snapshot, name, args, result)
    return Editor.finishFileOperation(snapshot, result)
  end,
  loadResults=function(dir, scope)
    return require('json').decode(tostring(luajava.kotlinObject('com.nekolaska.io.FileMutationEngine').listResults(dir,scope)))
  end,
  isAcknowledged=Storage.isMutationAcknowledged,
  acknowledge=Storage.acknowledgeMutation,
})
local function retain(key, snapshot)
  -- Rejected native requests do not have a finish callback. Bound their UI data.
  if #retainedKeys == 64 then snapshots[table.remove(retainedKeys, 1)] = nil end
  retainedKeys[#retainedKeys + 1] = key
  snapshots[key] = snapshot
end
local function capture(snapshot)
  if not snapshot then return {} end
  sequence = sequence + 1
  local key = identity .. ':' .. tostring(sequence)
  retain(key, snapshot)
  return {snapshot=key}
end
function M.dispatch(encoded)
  local codec = require('json')
  local ok, response = pcall(function()
    local request = codec.decode(tostring(encoded))
    local scope = Context.snapshot()
    if request.scopePath ~= scope.scopePath then return {synced=false,message='scope_stale'} end
    if request.action == 'prepare' then
      return capture(Editor.prepareFileOperation(request.name, request.args, request.token))
    elseif request.action == 'recovery' then
      return capture(Editor.captureRecovery(request.result))
    elseif request.action == 'finish' then
      local key, effects = request.snapshot, request.result
      if type(key) ~= 'string' then return {synced=false,message='editor_binding_stale'} end
      local snapshot = snapshots[key]
      if snapshot == false then return {synced=false,message='editor_binding_stale'} end
      snapshots[key] = nil
      local owner = key:match('^([^:]+):%d+$')
      if not snapshot and registered and owner and owner ~= identity
        and type(effects) == 'table' and effects.scopeId == scope.scopePath
        and type(effects.transactionId) == 'string' and effects.transactionId ~= '' and type(effects.changes) == 'table'
        and (effects.outcome == 'committed' or effects.outcome == 'partial') then
        -- The previous Activity's UI state is gone. Reconcile against the
        -- published versions once, without reusing its editor binding.
        retain(key, false)
        local reason
        snapshot, reason = Editor.captureRecovery(effects)
        if not snapshot then return {synced=false,message=reason or 'editor_binding_stale'} end
      end
      if not snapshot or not Context.isCurrent(snapshot.scope, 'project') then
        return {synced=false,message='editor_binding_stale'}
      end
      local synced, err = Editor.finishFileOperation(snapshot, effects)
      if MainActivity and MainActivity.RecyclerView then MainActivity.RecyclerView.update() end
      pcall(function() activity.invalidateOptionsMenu() end)
      return {synced=synced == true,message=err}
    end
    return {synced=false,message='unknown_editor_action'}
  end)
  return codec.encode(ok and response or {error=true,synced=false,message=tostring(response)})
end
function M.register(mutations)
  Host.registerEditor(activity)
  registered = true
  -- The configured local service also replays inbound effects from this ledger.
  -- Use the fallback when the Activity has not loaded AgentChat.
  return (mutations or recovery).reconcilePending(function(_, editorFinished)
    if editorFinished and MainActivity and MainActivity.RecyclerView then MainActivity.RecyclerView.update() end
  end)
end
function M.unregister()
  Host.unregisterEditor(activity)
  registered = false
  snapshots, retainedKeys = {}, {}
end
return M
