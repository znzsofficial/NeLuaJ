local Request = require "app.request"
local Feed = require "app.feed"
local M = {}

local function readSource(call, examplePath)
  local body, problem, code
  if call then
    body, problem, code = Request.readRemote(call)
  else
    body, problem = Request.readExample(examplePath)
  end
  local rows
  if body then rows, problem = Feed.decode(body) end
  return { rows = rows, problem = problem, code = code }
end

function M.new(examplePath, changed)
  local state = {}
  local lastSource, active, disposed

  local function cancelActive()
    local operation = active
    active = nil
    if not operation then return end
    -- Cancel the HTTP call as well as the coroutine: the call may be blocked in IO.
    if operation.call then pcall(function() operation.call.cancel() end) end
    if operation.job then pcall(function() operation.job.cancel() end) end
  end

  local function start(source)
    if disposed then return end
    cancelActive()
    lastSource = source
    local operation = {}
    active = operation
    local remote = source.request ~= nil
    changed({ phase = "loading", remote = remote })

    local function complete(result)
      -- A cancelled request may finish after a replacement or Activity teardown.
      if disposed or active ~= operation then return end
      active = nil
      result = result or {}
      result.remote = remote
      if result.rows then
        result.phase = #result.rows == 0 and "empty" or "success"
      else
        result.phase = "failure"
        result.problem = result.problem or (remote and "request_failed" or "example_failed")
      end
      changed(result)
    end

    local ok, job = pcall(function()
      local call = remote and Request.newCall(source.request) or nil
      operation.call = call
      return xTask(function() return readSource(call, examplePath) end, complete, "io")
    end)
    if ok and job then
      operation.job = job
    else
      complete()
    end
  end

  function state.submit(url)
    if disposed then return end
    local request = Request.prepare(url)
    if not request then return false end
    start({ request = request })
    return true
  end

  function state.retry()
    if lastSource and not active then start(lastSource) end
  end

  function state.showExample()
    start({})
  end

  function state.dispose()
    disposed = true
    lastSource = nil
    cancelActive()
  end

  return state
end

return M
