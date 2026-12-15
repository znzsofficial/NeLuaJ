-- One history per editor Activity. Keep offsets, never retain the source buffers.
local M = {}

function M.new(env)
  local history, serial = {}, 0
  local nav = {}
  local diagnosticRequest

  function nav.clearDiagnostics()
    -- Invalidate an in-flight check without dropping navigation history.
    if diagnosticRequest == serial then serial = serial + 1 end
    diagnosticRequest = nil
    local editor = env.editor()
    if editor.moduleDiagnostics then editor.moduleDiagnostics() end
  end

  function nav.dispose()
    serial = serial + 1
    history = {}
  end

  local function navigate(back, mode, filter)
    serial = serial + 1
    local request = serial
    local checks = mode == 'diagnose'
    if checks then
      nav.clearDiagnostics()
      diagnosticRequest = request
    end
    local path = env.current()
    local root = env.root(path)
    if not root or not path:match('%.lua$') then return env.message('definition_missing') end
    local previous = back and history[#history] or nil
    if back and (not previous or previous.root ~= root) then return env.message('definition_no_history') end
    local editor = env.editor()
    local binding = editor.snapshot()
    local text, offset = binding.text, binding.caret
    local function current()
      return request == serial and env.editor() == editor and env.root(path) == root
          and editor.isCurrent(binding)
    end
    local function open(target)
      if not current() then return end
      if not target then
        if back then table.remove(history) end
        return env.message(back and 'navigation_file_missing' or 'definition_missing')
      end
      if target.path ~= path then
        local ok, opened, reason = pcall(env.load, target.path, target.version)
        if not ok or not opened or env.current() ~= target.path then
          return env.message(reason == 'save_failed' and 'save_fail' or 'navigation_file_failed')
        end
      elseif target.offset == offset and not back then return end
      env.editor().setSelection(target.offset)
      if back then
        table.remove(history)
      else
        if #history > 0 and history[#history].root ~= root then history = {} end
        history[#history + 1] = { root = root, path = path, offset = offset }
        if #history > 32 then table.remove(history, 1) end
      end
    end
    if mode == 'outline' then
      return env.run(function() return env.outline(text, filter) end, function(list)
        if not current() then return end
        if not list then return env.message('outline_unavailable') end
        if #list == 0 then return env.message('outline_empty') end
        env.showOutline(list, function(index)
          local hit = list[index]
          if hit then open({path = path, offset = hit.offset}) end
        end)
      end)
    end
    if mode then
      local inline = checks and editor.moduleDiagnostics
      local query = checks and env.diagnose or env.references
      env.run(function()
        local list = query(root, path, text, offset)
        if inline and list then
          -- Validate each resolved import once on the worker, even when the
          -- same member is called many times. Never publish a mixed snapshot.
          local verified = {}
          for _, hit in ipairs(list) do
            local previous = verified[hit.spec]
            if not previous then
              if not env.validIssue(root, path, hit) then return false end
              verified[hit.spec] = hit
            elseif previous.version ~= hit.version or previous['module'] ~= hit['module'] then
              return false
            end
          end
        end
        return list
      end, function(list)
        if not current() then return end
        if list == false then return env.message('navigation_file_failed') end
        if not list then return env.message(checks and 'module_calls_partial' or 'definition_missing') end
        if #list == 0 then
          if checks and not list.partial and list.checked == 0 then return env.message('module_calls_none') end
          local key = checks and 'module_calls' or 'references'
          return env.message(key .. (list.partial and '_partial' or '_empty'))
        end
        if inline then inline(text, list, env.issueTitle, env.issueMessage) end
        env.show(list, function(index)
          local target = list[index]
          if not target or not current() then return end
          env.run(function()
            if checks then return env.validIssue(root, path, target) end
            return env.confirm(list, target, root, path)
          end, function(valid)
            if not current() then return end
            if not valid then
              if inline then nav.clearDiagnostics() end
              return env.message('navigation_file_failed')
            end
            open(checks and {path = path, offset = target.offset} or target)
          end)
        end, checks)
      end)
    else
      env.run(function()
        if previous then
          if env.valid(root, previous.path) then return previous end
          return nil
        end
        return env.locate(root, path, text, offset)
      end, open)
    end
  end
  function nav.jump(back) navigate(back) end
  function nav.outline(filter) navigate(false, 'outline', filter) end
  function nav.references() navigate(false, 'references') end
  function nav.diagnose() navigate(false, 'diagnose') end
  return nav
end

return M
