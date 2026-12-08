--- Home handles creator results; the editor consumes the new-conversation route.
--- Shared pending identity prevents duplicate launches from onResume/onResult.
local M = {}
function M.new(deps)
  local nav = deps.navigation
  local completed, order = {}, {}
  local controller = {}
  local function supported(action)
    return action == "open_project" or action == "project_created" or action == "open_agent_new"
  end
  local function remember(pending)
    if completed[pending.id] then return end
    completed[pending.id] = true
    order[#order + 1] = pending.id
    if #order > 8 then completed[table.remove(order, 1)] = nil end
  end
  local function handle(action, path)
    if not supported(action) then return false, "invalid" end
    if not deps.hasPermission() then return false, "permission" end
    if type(path) ~= "string" or path == "" or not deps.isDirectory(path) then
      return false, "project_missing"
    end
    if action == "project_created" then deps.refresh() return true end
    if action == "open_agent_new" then return deps.open(path) == true end
    local entry = path .. "/main.lua"
    if not deps.isFile(entry) then return false, "file_missing" end
    return deps.open(path, entry) == true
  end

  local function forwardConversation(pending, current, retry)
    if not current or current.token ~= pending.token or pending.payload == "" then return false end
    if completed[pending.id] then return true end
    pending = current
    if retry and (pending.expired or pending.blocked) then
      -- The editor consumes as a normal resume. An explicit retry here must
      -- renew the token so it does not arrive there already blocked or expired.
      if not nav.setPending(pending.action, pending.payload) then
        deps.failure(pending, "failed", retry)
        return false
      end
      remember(pending)
      local renewal = nav.peekPending()
      if not renewal or renewal.action ~= pending.action or renewal.payload ~= pending.payload then return false end
      pending = renewal
    end
    local failureReason
    if not pending.expired and not pending.blocked then
      local called, opened, reason = pcall(handle, pending.action, pending.payload)
      if called and opened then
        -- Keep the active token for MainActivity. Only it can confirm that the
        -- guarded editor transition and opening the conversation succeeded.
        remember(pending)
        return true
      end
      failureReason = called and reason or "failed"
    end
    local _, reason = nav.consumePending(function() return false, failureReason end, pending, retry)
    if reason ~= "replaced" then deps.failure(pending, reason, retry) end
    return false
  end

  function controller.process(retry, expected)
    if not deps.alive() then return false end
    local current = nav.peekPending()
    local pending = expected or current
    if not pending or not supported(pending.action) then return false end
    if pending.action == "open_agent_new" then return forwardConversation(pending, current, retry) end
    local ok, reason = nav.consumePending(function(action, path)
      -- An acknowledgement can fail after launch; retry the ack, not the launch.
      if completed[pending.id] then return true end
      return handle(action, path)
    end, pending, retry)
    if ok then remember(pending) end
    if (not ok and reason ~= "replaced") or reason == "unacknowledged" then
      deps.failure(pending, reason, retry)
    end
    return ok
  end
  function controller.result(action, path, requestId)
    if not deps.alive() or not supported(action) then return false end
    if action == "open_agent_new" and (type(path) ~= "string" or path == "") then return false end
    if requestId and completed[requestId] then return true end
    local pending = nav.peekPending()
    if pending then
      if requestId and pending.id ~= requestId then return false end
      if pending.action ~= action or pending.payload ~= tostring(path or "") then return false end
      return controller.process(false, pending)
    end
    if nav.setPending(action, path) then return controller.process(false) end
    deps.failure({ action = action, payload = path, id = requestId }, "failed", false)
    return false
  end
  return controller
end
return M
