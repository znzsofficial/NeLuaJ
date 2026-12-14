-- The probe edits one private file. No file name comes from the document or draft.
local M = {}

local function validDraft(value)
  return type(value) == "table" and type(value.text) == "string"
    and type(value.version) == "string" and value.version ~= ""
    and type(value.caret) == "number" and value.caret >= 0 and value.caret % 1 == 0
end

function M.new(path, session, storage)
  local file = {}
  local base, binding, active, previous, blocked

  local function read()
    local ok, value = pcall(storage.observe, path)
    if ok and type(value) == "table" and value.kind == "file" and type(value.text) == "string"
        and type(value.version) == "string" and value.version ~= "" then return value end
  end

  -- Keep the currently edited text separate from the local copy set aside at
  -- explicit reload. Pausing with a clean buffer must not erase that copy.
  local function persist(nextActive, nextPrevious)
    if not active and not previous and not nextActive and not nextPrevious then return true end
    local record
    if nextActive or nextPrevious then
      record = { previous = nextPrevious, caret = session.cursor(path) or 0 }
      if nextActive then
        record.text, record.version, record.caret = nextActive.text, nextActive.version, nextActive.caret
      end
    end
    local ok, written = pcall(storage.writeDraft, record)
    if not ok or not written then return false end
    active, previous = nextActive, nextPrevious
    return true
  end

  local function bind(disk, text, caret, status)
    base = disk
    session.setCurrent(nil)
    session.setCurrent(path)
    session.setCursor(path, caret)
    binding = session.identity(text)
    return text, caret, status
  end

  function file.open()
    local disk = read()
    if not disk then return nil, nil, "read_failed" end
    local ok, record = pcall(storage.readDraft)
    if not ok or (record ~= nil and (type(record) ~= "table"
        or (record.text ~= nil and not validDraft(record))
        or (record.previous ~= nil and not validDraft(record.previous))
        or (record.text == nil and record.previous == nil))) then
      return nil, nil, "draft_failed"
    end
    previous = record and record.previous
    active = record and record.text and { text = record.text, version = record.version, caret = record.caret }
    blocked = active and active.version ~= disk.version
    if active then
      return bind(disk, active.text, active.caret, blocked and "conflict" or "recovered")
    end
    return bind(disk, disk.text, session.cursor(path) or 0, "opened")
  end

  function file.hasDraft()
    return active ~= nil or previous ~= nil
  end

  function file.pause(text, caret)
    if not session.isBinding(binding) then return false, "save_failed" end
    session.observeText(text)
    session.setCursor(path, caret)
    local current
    if blocked or text ~= base.text then
      current = { text = text, version = blocked and active and active.version or base.version, caret = caret }
    end
    if not persist(current, previous) then return false, "draft_failed" end
    return true, current and "draft" or "unchanged"
  end

  function file.save(text, caret)
    local ok, status = file.pause(text, caret)
    if not ok then return false, status end
    if blocked then return false, "conflict" end
    if text == base.text then
      local disk = read()
      if not disk then return false, "read_failed" end
      if disk.version ~= base.version then return false, "conflict" end
      return true, "unchanged"
    end
    local called, result = pcall(storage.save, path, text, base.version)
    if not called or type(result) ~= "table" then return false, "save_failed" end
    if result.outcome == "partial" then
      -- A late writer's observedVersion does not authorize the next save.
      local disk = read()
      if disk and disk.text == text then base = disk else blocked = true end
      return false, "partial"
    end
    if result.outcome ~= "committed" and result.outcome ~= "unchanged" then
      if type(result.error) == "table" and result.error.code == "CONFLICT" then
        blocked = true
        return false, "conflict"
      end
      return false, "save_failed"
    end
    if type(result.version) ~= "string" or result.version == "" then return false, "save_failed" end
    base = { text = text, version = result.version }
    if not persist(nil, previous) then return false, "draft_failed" end
    return true, "saved"
  end

  function file.reload(text, caret)
    local disk = read()
    if not disk then return nil, nil, "read_failed" end
    local ok, status = file.pause(text, caret)
    if not ok then return nil, nil, status end
    if active and previous then return nil, nil, "save_first" end
    if not persist(nil, active or previous) then return nil, nil, "draft_failed" end
    blocked = false
    return bind(disk, disk.text, caret, "reloaded")
  end

  function file.restore(text)
    if not session.isBinding(binding) then return nil, nil, "save_failed" end
    if blocked then return nil, nil, "conflict" end
    if not previous then return nil, nil, "no_draft" end
    if text ~= base.text then return nil, nil, "save_first" end
    local disk = read()
    if not disk then return nil, nil, "read_failed" end
    if disk.version ~= base.version then return nil, nil, "conflict" end
    local restored = {text = previous.text, caret = previous.caret, version = base.version}
    if not persist(restored, nil) then return nil, nil, "draft_failed" end
    return bind(disk, restored.text, restored.caret, "restored")
  end

  return file
end

return M
