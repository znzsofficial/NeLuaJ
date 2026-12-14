--- 会话数据存储：稳定 ID、工程作用域和持久化操作集中在这里。
local _M = {}

local CONVERSATIONS_KEY = "ai_conversations"
local CURRENT_BY_PROJECT_KEY = "ai_current_conv_by_project"
local CURRENT_ID_KEY = "ai_current_conv_id"
local LEGACY_CURRENT_INDEX_KEY = "ai_current_conv"

local config = {}
local conversations
local knownProjects = {}
local currentByProject
local sequence = 0

-- 会话按记录存储（LuaKV）：每会话一个记录文件 + 元数据索引，
-- 一次工具轮保存只写当前会话，不再整包重写
local KV = require("mods.utils.LuaKV")
local TextUtil = require("mods.utils.TextUtil")
local Checkpoint = require("mods.agent.CompactionCheckpoint")
local CONV_KV_NS = "conversations"
local maxSeq = 0
local kvReady = false
local loadError
local checkpointBases = setmetatable({}, { __mode = "k" })
local storeLock, lockResolved

local function withStoreLock(action, ...)
  if not lockResolved then
    lockResolved = true
    if luajava and luajava.bindClass then
      local ok, value = pcall(function()
        return luajava.bindClass("com.nekolaska.agent.ConversationStoreLock").LOCK
      end)
      if ok then storeLock = value end
    end
  end
  if not storeLock then return action(...) end
  storeLock.lock()
  local ok, result, err = pcall(action, ...)
  storeLock.unlock()
  if not ok then error(result, 0) end
  return result, err
end

local function ensureKV()
  if kvReady then return true end
  if not KV.isConfigured() then
    KV.configure({
      root = function()
        return (Bean and Bean.Path and Bean.Path.agent_root_dir or "/sdcard/LuaJ/agents") .. "/kv"
      end,
    })
  end
  kvReady = KV.isConfigured()
  return kvReady
end

local function cfg()
  return config or {}
end

local function getData(key, defaultValue)
  local getter = cfg().getData
  if not getter then
    -- 未 configure 时的默认回退（与 encode/decode 回退 json 同理）：
    -- 首页等未加载 AgentChat 的环境也能读到共享数据
    if this and this.getSharedData then
      local ok, value = pcall(this.getSharedData, key, defaultValue)
      if ok and value ~= nil then return value end
    end
    return defaultValue
  end
  local ok, value = pcall(getter, key, defaultValue)
  if ok and value ~= nil then return value end
  return defaultValue
end

local function setData(key, value)
  local setter = cfg().setData
  if not setter then
    if this and this.setSharedData then
      local ok, result = pcall(this.setSharedData, key, value)
      return ok and result == true
    end
    return false
  end
  local ok, result = pcall(setter, key, value)
  return ok and result == true
end

local function legacyHistory()
  local raw = getData(CONVERSATIONS_KEY, "")
  if type(raw) == "string" and raw ~= "" then return raw end
end

local function encode(value)
  local encoder = cfg().encode or (json and json.encode)
  if not encoder then return nil end
  local ok, result = pcall(encoder, value)
  return ok and result or nil
end

local function decode(value)
  local decoder = cfg().decode or (json and json.decode)
  if not decoder then return nil end
  local ok, result = pcall(decoder, value)
  return ok and result or nil
end

local function clone(value, seen)
  if type(value) ~= "table" then return value end
  seen = seen or {}
  if seen[value] then return seen[value] end
  local copy = {}
  seen[value] = copy
  for key, item in pairs(value) do
    copy[clone(key, seen)] = clone(item, seen)
  end
  return copy
end

local function trim(value)
  return tostring(value or ""):gsub("^%s*(.-)%s*$", "%1")
end

local function projectPath(value)
  local path = tostring(value or "")
  local normalizer = cfg().normalizeProjectPath
  if normalizer then
    local ok, normalized = pcall(normalizer, path)
    if ok and normalized and normalized ~= "" then path = tostring(normalized) end
  end
  if path == "" and cfg().getProjectPath then
    local ok, current = pcall(cfg().getProjectPath)
    if ok then path = tostring(current or "") end
  end
  return path
end

local function now()
  if cfg().now then
    local ok, value = pcall(cfg().now)
    if ok and value ~= nil then return tostring(value) end
  end
  return os.date("%m-%d %H:%M")
end

local function makeId(used)
  while true do
    sequence = sequence + 1
    local value
    if cfg().newId then
      local ok, generated = pcall(cfg().newId, sequence)
      if ok then value = tostring(generated or "") end
    end
    if not value or value == "" then
      value = "conv_" .. tostring(os.time()) .. "_" .. tostring(sequence)
    end
    if not used[value] and value ~= "_index" and value ~= "_legacy_migration" then return value end
  end
end

local function validId(id)
  return type(id) == "string" and id ~= "" and trim(id) == id
    and id ~= "_index" and id ~= "_legacy_migration"
end

-- ipairs stops at the first hole. Never normalize a damaged history into a
-- shorter list and then persist that list over the only recoverable copy.
local function validMessages(messages)
  if type(messages) ~= "table" then return false end
  local count, last = 0, 0
  for key, message in pairs(messages) do
    if type(key) ~= "number" or key < 1 or key % 1 ~= 0 or type(message) ~= "table" then return false end
    count, last = count + 1, math.max(last, key)
  end
  return count == last
end

local function normalizeMessages(value)
  if type(value) ~= "table" then return {}, true end
  local result = {}
  local changed = false
  for _, message in ipairs(value) do
    if type(message) == "table" then
      local copy = clone(message)
      if copy.response_output ~= nil and type(copy.response_output) ~= "table" then
        copy.response_output = nil
        copy.response_origin = nil
        changed = true
      end
      result[#result + 1] = copy
    else
      changed = true
    end
  end
  if #result ~= #value then changed = true end
  return result, changed
end

local function normalizeMetadata(record)
  local changed = false
  local name = tostring(record.name or "")
  if record.name ~= name then changed = true end
  record.name = name

  local createdAt = record.createdAt
  if createdAt == nil or tostring(createdAt) == "" then
    record.createdAt = now()
    changed = true
  else
    record.createdAt = tostring(createdAt)
    if record.createdAt ~= createdAt then changed = true end
  end

  if record.updatedAt ~= nil then
    local updatedAt = tostring(record.updatedAt)
    if record.updatedAt ~= updatedAt then changed = true end
    record.updatedAt = updatedAt
  end
  return changed
end

local function normalizeRecord(value, fallbackProject, used)
  if type(value) ~= "table" then return nil, true end
  local record = clone(value)
  local changed = normalizeMetadata(record)

  local id = trim(record.id)
  if id == "" or used[id] or id == "_index" or id == "_legacy_migration" then id = makeId(used) end
  if record.id ~= id then changed = true end
  record.id = id
  used[id] = true

  local path = projectPath(record.projectPath or fallbackProject)
  if record.projectPath ~= path then changed = true end
  record.projectPath = path
  local messages, messagesChanged = normalizeMessages(record.messages)
  record.messages = messages
  if messagesChanged then changed = true end
  return record, changed
end

--- 磁盘索引是成员名单。别的界面已经删掉的 id 不能再写回去；
--- 磁盘上有、这份内存里没有的会话要留在索引里，避免整表覆盖把它们抹掉。
local function readDiskIndex()
  if not ensureKV() then return nil, "storage_unavailable" end
  local raw, readError = KV.read(KV.nsPath(CONV_KV_NS) .. "/_index.json")
  if raw == nil then
    return nil, (readError and readError ~= "missing") and "index_read_failed" or "index_missing"
  end
  if type(raw) ~= "string" or raw == "" then return nil, "index_corrupt" end
  local decoded = decode(raw)
  if type(decoded) ~= "table" then return nil, "index_corrupt" end
  local byId = {}
  local entries = {}
  local count = 0
  for key in pairs(decoded) do
    if type(key) ~= "number" or key < 1 or key % 1 ~= 0 then return nil, "index_corrupt" end
    count = count + 1
  end
  for position = 1, count do
    local entry = decoded[position]
    if type(entry) == "table" and validId(entry.id) and entry.messages == nil then
      local id = entry.id
      if byId[id] then return nil, "index_corrupt" end
      byId[id] = position
      entries[position] = entry
    else return nil, "index_corrupt" end
  end
  return { entries = entries, byId = byId }
end

local function readRecord(id)
  local record = KV.get(CONV_KV_NS, id)
  if record == nil then
    -- get() recovers interrupted replacements. Distinguish a genuinely missing
    -- record from an unreadable or corrupt one when no value was returned.
    local err
    record, err = KV.peek(CONV_KV_NS, id)
    if err == "missing" then return nil end
    if err == "read_failed" then return nil, "record_read_failed:" .. id end
  end
  if type(record) ~= "table" or record.id ~= id or not validMessages(record.messages) then
    return nil, "record_corrupt:" .. id
  end
  return record
end

local function readIndexedRecord(id, entry)
  if not entry then return nil, "record_missing:" .. id end
  local record, readError = readRecord(id)
  if not record then return nil, readError or ("record_missing:" .. id) end
  local path = projectPath(record.projectPath or entry.projectPath)
  if entry.projectPath ~= nil and projectPath(entry.projectPath) ~= path then
    return nil, "record_scope_changed:" .. id
  end
  return record, nil, path
end

local function indexEntry(record)
  return {
    id = tostring(record.id),
    name = record.name,
    projectPath = record.projectPath,
    createdAt = record.createdAt,
    updatedAt = record.updatedAt,
    messageCount = type(record.messages) == "table" and #record.messages or 0,
    runPending = record.running == true or nil,
    usage = record.usage,
    seq = record.seq,
  }
end

local function cacheRecords(records)
  conversations = records
  knownProjects = {}
  for _, record in ipairs(records) do
    if type(record.id) == "string" and type(record.projectPath) == "string" then
      knownProjects[record.id] = record.projectPath
    end
  end
end

local function idSet(list)
  local set = {}
  for _, id in ipairs(list or {}) do
    set[tostring(id)] = true
  end
  return set
end

local function inheritCheckpoint(record, previous, importing)
  local original = previous or (importing and record or nil)
  if not previous or previous.projectPath ~= record.projectPath then
    local imported = not previous and original and Checkpoint.verified(original)
    record.checkpoint = nil
    record.checkpointSource = { scope = Checkpoint.newRevision(), cuts = {} }
    if imported then
      record.checkpoint = clone(imported)
      record.checkpoint.revision = Checkpoint.newRevision()
      record.checkpoint.scope = record.checkpointSource.scope
      record.checkpoint.sourceRevision = record.checkpointSource.scope
      record.checkpointSource.published = record.checkpoint.revision
    end
    return
  end

  -- The disk record, never the cached or imported copy, owns publication state.
  local source = Checkpoint.source(previous)
  if not source then
    record.checkpoint, record.checkpointSource = nil, { scope = Checkpoint.newRevision(), cuts = {} }
    return
  end
  local firstChanged = Checkpoint.commonPrefix(previous.messages, record.messages) + 1
  local oldCount = type(previous.messages) == "table" and #previous.messages or 0
  if firstChanged <= oldCount then
    source = clone(source)
    while #source.cuts > 0 and source.cuts[#source.cuts].from >= firstChanged do
      table.remove(source.cuts)
    end
    source.cuts[#source.cuts + 1] = { from = firstChanged, revision = Checkpoint.newRevision() }
    record.checkpointSource = source
  else
    record.checkpointSource = clone(previous.checkpointSource)
  end
  local checkpoint = previous.checkpoint
  record.checkpoint = Checkpoint.validRevision(checkpoint, record, source) and clone(checkpoint) or nil
end

--- 按记录持久化：每个会话一个 KV 记录 + 重写元数据索引。
--- removedIds 会删记录文件；createdIds 是这次新出现、磁盘索引里还没有的 id。
local function persistConversationsLocked(value, removedIds, createdIds, migrating, reassociating)
  if loadError and not migrating then return false, loadError end
  if not ensureKV() then return false end
  local root = KV.nsPath(CONV_KV_NS)
  local removedSet = idSet(removedIds)
  local createdSet = idSet(createdIds)
  local disk, diskError = readDiskIndex()
  if not disk and diskError ~= "index_missing" then return false, diskError end
  for _, entry in ipairs(disk and disk.entries or {}) do
    maxSeq = math.max(maxSeq, tonumber(entry.seq) or 0)
  end
  local kept = {}
  local seen = {}
  for _, record in ipairs(value) do
    local id = tostring(record.id)
    if not removedSet[id] and not seen[id] and (migrating or reassociating or createdSet[id]) then
      local position = disk and disk.byId[id]
      -- 索引还留着、记录文件已经没了：这是一次没写完的删除，不要从内存恢复。
      if createdSet[id] and position and not migrating then return false, "record_id_conflict:" .. id end
      local previous, readError
      if position then previous, readError = readRecord(id) end
      if readError then return false, readError end
      if previous or createdSet[id] then
        inheritCheckpoint(record, previous, migrating)
        seen[id] = true
        kept[#kept + 1] = record
      end
    end
  end

  local preserved = {}
  local preservedEntries = {}
  for _, entry in ipairs(disk and disk.entries or {}) do
    local id = tostring(entry.id)
    if not seen[id] and not removedSet[id] then
      local record, readError = readRecord(id)
      if readError then return false, readError end
      if record then
        preserved[#preserved + 1] = record
        preservedEntries[#preservedEntries + 1] = entry
      end
    end
  end

  local indexEntries = {}
  for _, record in ipairs(kept) do
    if record.seq == nil then
      maxSeq = maxSeq + 1
      record.seq = maxSeq
    end
    if record.seq > maxSeq then maxSeq = record.seq end
    indexEntries[#indexEntries + 1] = indexEntry(record)
  end
  for _, entry in ipairs(preservedEntries) do indexEntries[#indexEntries + 1] = entry end
  local encodedIndex = encode(indexEntries)
  if type(encodedIndex) ~= "string" or encodedIndex == "" then return false, "index_encode_failed" end
  for _, record in ipairs(kept) do
    if not KV.set(CONV_KV_NS, record.id, record) then return false, "record_write_failed:" .. record.id end
  end
  -- 记录文件还在时不能先改索引，否则列表里没了、json 还留在目录里。
  for _, id in ipairs(removedIds or {}) do
    if not KV.delete(CONV_KV_NS, tostring(id)) then
      return false, "record_delete_failed:" .. tostring(id)
    end
  end
  if not KV.writeAtomic(root .. "/_index.json", encodedIndex) then return false, "index_write_failed" end
  for _, record in ipairs(preserved) do
    kept[#kept + 1] = record
  end
  table.sort(kept, function(a, b) return (tonumber(a.seq) or 0) < (tonumber(b.seq) or 0) end)
  cacheRecords(kept)
  return true
end

local function persistCurrentMap(value)
  local encoded = encode(value)
  if not encoded or not setData(CURRENT_BY_PROJECT_KEY, encoded) then return false end
  currentByProject = value
  return true
end

local function recordById(id, path, list)
  if not id or id == "" then return nil, 0 end
  local expectedPath = path and projectPath(path) or nil
  id = tostring(id)
  for index, record in ipairs(list) do
    if record.id == id and (not expectedPath or record.projectPath == expectedPath) then
      return record, index
    end
  end
  return nil, 0
end

local function loadCurrentMap()
  local raw = getData(CURRENT_BY_PROJECT_KEY, "")
  local decoded = raw ~= "" and decode(raw) or nil
  if type(decoded) ~= "table" then return {} end

  local result = {}
  for path, id in pairs(decoded) do
    if type(path) == "string" and id ~= nil and tostring(id) ~= "" then
      local normalized = projectPath(path)
      if normalized ~= "" then result[normalized] = tostring(id) end
    end
  end
  return result
end

local function migrateLegacySelection(list, map)
  local changed = false
  local function remember(id)
    local record = recordById(id, nil, list)
    if record and record.projectPath ~= "" and map[record.projectPath] ~= record.id then
      map[record.projectPath] = record.id
      changed = true
    end
  end

  local storedId = getData(CURRENT_ID_KEY, "")
  if storedId and storedId ~= "" then remember(storedId) end

  local storedIndex = tonumber(getData(LEGACY_CURRENT_INDEX_KEY, "0")) or 0
  if storedIndex >= 1 and storedIndex <= #list then
    local record = list[storedIndex]
    if record and record.projectPath ~= "" and map[record.projectPath] == nil then
      map[record.projectPath] = record.id
      changed = true
    end
  end
  return changed
end

function _M.configure(options)
  config = options or {}
  _M.invalidate()
end

--- 是否已被宿主配置过（首页等只读方避免重复 configure 清缓存）
function _M.isConfigured()
  return cfg().getData ~= nil
end

function _M.invalidate()
  conversations = nil
  knownProjects = {}
  currentByProject = nil
  loadError = nil
  checkpointBases = setmetatable({}, { __mode = "k" })
end

local function loadRecordsLocked(force, legacyRaw)
  local source = {}
  local fromLegacy = false
  loadError = nil
  local disk, diskError = readDiskIndex()
  legacyRaw = legacyRaw or legacyHistory()
  -- Until the source has been cleared, ALWAYS retry the entire legacy batch.
  -- An index from a previous interrupted attempt is not a completion marker.
  if legacyRaw then
    local decoded = decode(legacyRaw)
    if type(decoded) ~= "table" then loadError = "legacy_corrupt"; return {}, loadError end
    source = decoded.id and { decoded } or decoded
    local count = 0
    for key, value in pairs(source) do
      if type(key) ~= "number" or key < 1 or key % 1 ~= 0 or type(value) ~= "table"
          or (value.messages ~= nil and not validMessages(value.messages)) then
        loadError = "legacy_corrupt"; return {}, loadError
      end
      count = count + 1
    end
    if count ~= #source then loadError = "legacy_corrupt"; return {}, loadError end
    fromLegacy = true
  elseif not disk and diskError ~= "index_missing" then
    loadError = diskError
    return {}, loadError
  elseif disk then
    for _, entry in ipairs(disk.entries) do
      local id = tostring(entry.id)
      local record, readError = readRecord(id)
      if record then
        source[#source + 1] = record
      elseif readError then
        loadError = readError
        return {}, loadError
      end -- Missing records are interrupted deletions, never resurrect them.
    end
  end

  local fallbackProject = projectPath(nil)
  local used = {}
  local normalized = {}
  local migrated = fromLegacy
  for _, value in ipairs(source) do
    local record, changed = normalizeRecord(value, fallbackProject, used)
    if record then
      normalized[#normalized + 1] = record
      if changed then migrated = true end
    else
      migrated = true
    end
  end

  -- 稳定顺序：seq 缺失按位置补齐后排序，保持旧数组语义
  for index, record in ipairs(normalized) do
    local position = not fromLegacy and disk and disk.byId[record.id]
    local entry = position and disk.entries[position]
    record.seq = tonumber(record.seq) or (entry and tonumber(entry.seq)) or position or index
  end
  table.sort(normalized, function(a, b) return (a.seq or 0) < (b.seq or 0) end)
  maxSeq = 0
  for _, record in ipairs(normalized) do
    if (record.seq or 0) > maxSeq then maxSeq = record.seq end
  end

  if fromLegacy then
    -- Persist normalized IDs before any record writes, so retries/restarts cannot
    -- generate different IDs for legacy rows which did not have one.
    local journal = KV.get(CONV_KV_NS, "_legacy_migration")
    if (journal == nil and KV.exists(CONV_KV_NS, "_legacy_migration"))
        or (journal and (type(journal) ~= "table" or type(journal.records) ~= "table")) then
      loadError = "legacy_journal_corrupt"
    elseif journal and journal.source == legacyRaw then
      local ids, count, valid = {}, 0, #journal.records == #source
      for key, record in pairs(journal.records) do
        count = count + 1
        if type(key) ~= "number" or key < 1 or key % 1 ~= 0 or type(record) ~= "table"
            or not validId(record.id) or ids[record.id]
            or not validMessages(record.messages) or type(record.projectPath) ~= "string" then
          valid = false
        elseif record then ids[record.id] = true end
      end
      if count ~= #source then valid = false end
      if valid then normalized = journal.records else loadError = "legacy_journal_corrupt" end
    elseif not KV.set(CONV_KV_NS, "_legacy_migration", { source = legacyRaw, records = normalized }) then
      loadError = "legacy_journal_write_failed"
    end
  end

  cacheRecords(normalized)
  if not currentByProject or force or fromLegacy then
    currentByProject = loadCurrentMap()
    if migrateLegacySelection(conversations, currentByProject) then
      persistCurrentMap(currentByProject)
    end
  end
  if (migrated or fromLegacy) and not loadError then
    -- 规范化时新分配的 id 还不在磁盘索引里，要明确标成新建，避免被当成“别的界面已删除”。
    local created = nil
    local diskNow = readDiskIndex()
    if fromLegacy then
      -- Every source row must be written, even if an interrupted/older migration
      -- left an index entry without its record. This is not a stale editor save.
      created = {}
      for _, record in ipairs(normalized) do created[#created + 1] = record.id end
    elseif diskNow then
      created = {}
      for _, record in ipairs(normalized) do
        if not diskNow.byId[tostring(record.id)] then
          created[#created + 1] = record.id
        end
      end
    end
    local saved, saveError = persistConversationsLocked(normalized, nil, created, true)
    if not saved then loadError = saveError or (fromLegacy and "legacy_persist_failed" or "normalization_persist_failed") end
  end
  if fromLegacy and not loadError then
    -- 记录已落 KV，清除 SharedData 旧整包（迁移完成标记）
    if not setData(CONVERSATIONS_KEY, nil) then
      loadError = "legacy_cleanup_failed"
    else
      -- A leftover journal is harmless: it is used only with the matching source.
      KV.delete(CONV_KV_NS, "_legacy_migration")
    end
  end
  return conversations, loadError
end

local function loadRecords(force)
  if conversations and not force and not loadError then return conversations end
  return withStoreLock(loadRecordsLocked, force)
end

function _M.load(force)
  local records, err = loadRecords(force)
  return clone(records), err
end

--- 轻量索引：仅提取记录的标量元数据，不深拷贝 messages。
--- 会话列表渲染（首页会话 tab）只需要元信息，全量 load 的深克隆
--- 在会话较多时是列表卡顿的主因。
function _M.loadIndex(force)
  if legacyHistory() then
    local _, migrationError = loadRecords(true)
    if migrationError then return {}, migrationError end
  end
  -- Do not call load() on the ordinary path, including force=true: the index
  -- already contains all list metadata, and message bodies need not be opened.
  local disk, diskError = withStoreLock(readDiskIndex)
  if not disk then
    if diskError == "index_missing" then return {} end
    return {}, diskError
  end
  local result = {}
  local ordered = {}
  for i = 1, #disk.entries do ordered[i] = i end
  table.sort(ordered, function(a, b)
    local seqA = tonumber(disk.entries[a].seq) or a
    local seqB = tonumber(disk.entries[b].seq) or b
    return seqA < seqB or (seqA == seqB and a < b)
  end)
  for _, position in ipairs(ordered) do
    local record = disk.entries[position]
    local usage = type(record.usage) == "table" and clone(record.usage) or nil
    result[#result + 1] = {
      id = record.id,
      name = record.name,
      projectPath = record.projectPath,
      createdAt = record.createdAt,
      updatedAt = record.updatedAt,
      usage = usage,
      messageCount = tonumber(record.messageCount) or 0,
      runPending = record.runPending == true or nil,
    }
  end
  return result
end

--- Idempotent path reassociation, not an all-files transaction. Message bodies
--- and IDs are unchanged. On failure old source data must be kept by the caller.
local function reassociateProject(oldPath, newPath)
  oldPath, newPath = projectPath(oldPath), projectPath(newPath)
  if oldPath == "" or newPath == "" then return false, "invalid_project_path" end
  if oldPath == newPath then return true end
  local function moved(path)
    path = tostring(path or "")
    if path == oldPath or path:sub(1, #oldPath + 1) == oldPath .. "/" then
      return newPath .. path:sub(#oldPath + 1)
    end
    return path
  end
  local records, err = _M.load(true)
  if err then return false, err end
  local rawMap = getData(CURRENT_BY_PROJECT_KEY, "")
  if rawMap ~= "" and type(decode(rawMap)) ~= "table" then return false, "current_map_corrupt" end
  local map = loadCurrentMap()
  local updated = clone(map)
  for path, id in pairs(map) do
    local target = moved(path)
    if target ~= path then
      if updated[target] and updated[target] ~= id then return false, "current_project_conflict" end
      updated[target], updated[path] = id, nil
    end
  end
  local backupKey = oldPath .. "\n" .. newPath
  local backup = KV.get("conversation_project_backups", backupKey)
  if backup ~= nil then
    if type(backup) ~= "table" or type(backup.records) ~= "table" or type(backup.current) ~= "table" then
      return false, "conversation_backup_corrupt"
    end
  elseif KV.exists("conversation_project_backups", backupKey) then
    return false, "conversation_backup_corrupt"
  elseif not KV.set("conversation_project_backups", backupKey, { records = records, current = map }) then
    return false, "conversation_backup_write_failed"
  end
  local changed = false
  for _, record in ipairs(records) do
    local path = moved(record.projectPath)
    if path ~= record.projectPath then record.projectPath = path; changed = true end
  end
  -- Also repair an index left behind after record writes in an earlier attempt.
  if changed or #records > 0 then
    local saved, saveError = persistConversationsLocked(records, nil, nil, false, true)
    if not saved then return false, saveError or "conversation_reassociate_failed" end
  end
  if not persistCurrentMap(updated) then return false, "current_map_write_failed" end
  return true
end

function _M.reassociateProject(oldPath, newPath)
  return withStoreLock(reassociateProject, oldPath, newPath)
end

function _M.list(path, force)
  local expectedPath = projectPath(path)
  local result = {}
  for index, record in ipairs(loadRecords(force)) do
    if record.projectPath == expectedPath then
      result[#result + 1] = {
        conversation = clone(record),
        index = index,
        id = record.id,
      }
    end
  end
  return result
end

function _M.get(id, path)
  local record = recordById(id, path, (loadRecords()))
  return record and clone(record) or nil
end

local function scopedCheckpointRecord(id, path)
  if type(id) ~= "string" or id == "" or type(path) ~= "string" or path == "" then
    return nil, "invalid_checkpoint_scope"
  end
  if legacyHistory() then return nil, "legacy_history_pending" end
  local disk, err = readDiskIndex()
  if not disk then return nil, err end
  local entry = disk.entries[disk.byId[id]]
  if not entry or entry.projectPath ~= path then return nil, "checkpoint_scope_changed" end

  local rename, renameError = require("mods.project.ProjectPersistence").pendingRename()
  if renameError then return nil, "checkpoint_project_rename_pending" end
  if rename then
    local contains = require("mods.project.ProjectContext").contains
    if contains(path, rename.oldPath) or contains(path, rename.newPath) then
      return nil, "checkpoint_project_rename_pending"
    end
  end
  local record, readError = KV.peek(CONV_KV_NS, id)
  if type(record) ~= "table" or record.id ~= id or record.projectPath ~= path then
    return nil, readError or "checkpoint_scope_changed"
  end
  return record
end

local function captureCheckpointBasis(id, path, messages)
  local record, err = scopedCheckpointRecord(id, path)
  if not record then return nil, err end
  local source = Checkpoint.source(record)
  local through = Checkpoint.commonPrefix(record.messages, messages)
  if not source or through == 0 then return nil, "checkpoint_history_unavailable" end

  local original = {}
  for index = 1, through do original[index] = clone(record.messages[index]) end
  local boundary = messages[through + 1]
  if type(boundary) == "table" then
    -- Only the role is needed beyond the durable prefix, even if a request
    -- copy decorated its newest user message with temporary editor context.
    original[through + 1] = { role = boundary.role, compressed_summary = boundary.compressed_summary }
  end
  local basis = {}
  checkpointBases[basis] = {
    root = KV.rootPath(), id = id, path = path, through = through,
    source = clone(source), messages = original,
  }
  return basis
end

--- Capture before dispatching the summary request. The handle freezes the
--- shared durable/workset prefix, source revisions, and current publication.
function _M.captureCheckpointBasis(id, path, messages)
  return withStoreLock(captureCheckpointBasis, id, path, messages)
end

local function saveCheckpoint(id, path, candidate, basis, currentMessages)
  if not Checkpoint.isCandidate(candidate) then return false, "invalid_checkpoint" end
  local captured = checkpointBases[basis]
  local through = candidate.through
  if not captured or captured.id ~= id or captured.path ~= path or captured.root ~= KV.rootPath()
      or through > captured.through or not Checkpoint.validCoverage(captured.messages, through) then
    return false, "invalid_checkpoint_basis"
  end
  local record, err = scopedCheckpointRecord(id, path)
  if not record then return false, err end
  local source = Checkpoint.source(record)
  if not source or source.scope ~= captured.source.scope then return false, "checkpoint_scope_changed" end
  if source.published ~= captured.source.published then return false, "checkpoint_superseded" end
  local revision = Checkpoint.sourceRevision(source, through)
  if revision ~= Checkpoint.sourceRevision(captured.source, through)
      or not Checkpoint.validCoverage(record.messages, through)
      or not Checkpoint.validCoverage(currentMessages, through)
      or Checkpoint.commonPrefix(captured.messages, record.messages, through) ~= through
      or Checkpoint.commonPrefix(captured.messages, currentMessages, through) ~= through then
    return false, "checkpoint_history_changed"
  end
  local previous = record.checkpoint
  if Checkpoint.isCandidate(previous) and previous.through >= through and Checkpoint.verified(record) then
    return false, "checkpoint_coverage_not_extended"
  end
  local fingerprint = Checkpoint.fingerprint(record.messages, through)
  if not fingerprint then return false, "checkpoint_evidence_unavailable" end
  local nextCheckpoint = {
    version = Checkpoint.VERSION, id = id, projectPath = path, scope = source.scope,
    revision = Checkpoint.newRevision(), sourceRevision = revision, fingerprint = fingerprint,
    summary = candidate.summary, through = through,
    facts = Checkpoint.confirmedFacts(record.messages, through, path, candidate.facts),
  }
  record = clone(record)
  record.checkpoint = nextCheckpoint
  record.checkpointSource = clone(source)
  record.checkpointSource.published = nextCheckpoint.revision
  -- No index write is needed: publication changes neither history nor list
  -- metadata, and the old checkpoint remains on any failed record replacement.
  if not KV.set(CONV_KV_NS, id, record) then return false, "checkpoint_write_failed" end
  for index, cached in ipairs(conversations or {}) do
    if cached.id == id then conversations[index] = record; break end
  end
  return true, clone(nextCheckpoint)
end

function _M.saveCheckpoint(id, path, candidate, basis, currentMessages)
  return withStoreLock(saveCheckpoint, id, path, candidate, basis, currentMessages)
end

local function getCheckpoint(id, path, currentMessages)
  local record = scopedCheckpointRecord(id, path)
  if not record then return nil end
  local checkpoint = Checkpoint.verified(record)
  if not checkpoint then return nil end
  if currentMessages ~= nil and (not Checkpoint.validCoverage(currentMessages, checkpoint.through)
      or Checkpoint.commonPrefix(record.messages, currentMessages, checkpoint.through) ~= checkpoint.through) then
    return nil
  end
  return checkpoint
end

--- Always consult the scoped on-disk record, even when a view has cached it.
function _M.getCheckpoint(id, path, currentMessages)
  return withStoreLock(getCheckpoint, id, path, currentMessages)
end

function _M.current(path)
  local expectedPath = projectPath(path)
  local records = loadRecords()
  local map = currentByProject or loadCurrentMap()
  local selectedId = map[expectedPath]
  local selected, selectedIndex = recordById(selectedId, expectedPath, records)
  if not selected then
    for index = #records, 1, -1 do
      if records[index].projectPath == expectedPath then
        selected, selectedIndex = records[index], index
        break
      end
    end
    if not selected then return nil, 0 end
    map = clone(map)
    map[expectedPath] = selected.id
    currentByProject = map
    persistCurrentMap(map)
  end
  setData(CURRENT_ID_KEY, selected.id)
  setData(LEGACY_CURRENT_INDEX_KEY, tostring(selectedIndex))
  return clone(selected), selectedIndex
end

function _M.setCurrent(id, path)
  local expectedPath = projectPath(path)
  local record, index = recordById(id, expectedPath, (loadRecords()))
  if not record then return nil, 0 end
  local map = clone(currentByProject or loadCurrentMap())
  map[expectedPath] = record.id
  if not persistCurrentMap(map) then return nil, 0 end
  setData(CURRENT_ID_KEY, record.id)
  setData(LEGACY_CURRENT_INDEX_KEY, tostring(index))
  return clone(record), index
end

local function create(name, path)
  local expectedPath = projectPath(path)
  local current = _M.load()
  local candidate = clone(current)
  local used = {}
  for _, record in ipairs(candidate) do used[record.id] = true end
  local disk = readDiskIndex()
  for id in pairs(disk and disk.byId or {}) do used[id] = true end

  local record = {
    id = makeId(used),
    name = tostring(name or ""),
    projectPath = expectedPath,
    messages = {},
    createdAt = now(),
    updatedAt = now(),
  }
  candidate[#candidate + 1] = record
  if not persistConversationsLocked(candidate, nil, { record.id }) then return nil, 0 end

  local _, index = recordById(record.id, expectedPath, (loadRecords()))
  _M.setCurrent(record.id, expectedPath)
  return clone(record), index
end

function _M.create(name, path)
  return withStoreLock(create, name, path)
end

local function skipStaleEdit(id, expectedPath, reason)
  -- A callback for a previously loaded conversation can arrive after another
  -- Activity deletes or moves it. Keep the established successful no-op.
  if expectedPath ~= nil and knownProjects[id] == expectedPath then return true end
  return false, reason .. ":" .. id
end

local function editConversation(id, path, update, ...)
  if not id or id == "" then return false end
  id = tostring(id)

  local legacy = legacyHistory()
  if legacy then
    local _, migrationError = loadRecordsLocked(true, legacy)
    if migrationError then return false, migrationError end
  end

  -- The index does not version other records (checkpoint writes do not touch
  -- it), so refresh the full cache lazily when a reader needs those records.
  conversations = nil
  local disk, indexError = readDiskIndex()
  if not disk then return false, indexError end
  local expectedPath = path and projectPath(path) or knownProjects[id]
  local position = disk.byId[id]
  if not position then return skipStaleEdit(id, expectedPath, "record_missing") end
  local entry = disk.entries[position]
  local previous, readError, livePath = readIndexedRecord(id, entry)
  if not previous then return false, readError end
  if expectedPath and expectedPath ~= livePath then
    return skipStaleEdit(id, expectedPath, "record_scope_changed")
  end

  -- Start from the live record so a stale workset cannot roll back its title,
  -- metadata or checkpoint. Only fields supplied by the edit are copied again.
  local target = {}
  for key, value in pairs(previous) do target[key] = value end
  target.id, target.projectPath = id, livePath
  normalizeMetadata(target)
  local seq = tonumber(previous.seq) or tonumber(entry.seq) or position
  if not update(target, ...) then return false end
  target.seq = tonumber(target.seq) or seq
  target.updatedAt = now()
  inheritCheckpoint(target, previous)

  disk.entries[position] = indexEntry(target)
  local encodedIndex = encode(disk.entries)
  if type(encodedIndex) ~= "string" or encodedIndex == "" then return false, "index_encode_failed" end

  if not KV.set(CONV_KV_NS, id, target) then return false, "record_write_failed:" .. id end
  if not KV.writeAtomic(KV.nsPath(CONV_KV_NS) .. "/_index.json", encodedIndex) then
    return false, "index_write_failed"
  end
  knownProjects[id] = livePath
  return true
end

local function updateHistory(target, messages, updates)
  if not validMessages(messages) then return false end
  local nextMessages = messages
  local allowEmpty = type(updates) == "table" and updates.__allow_empty == true
  -- A stale lifecycle callback can reach the store with the module's initial
  -- empty table. Never let that erase a previously persisted conversation.
  if #nextMessages == 0 and type(target.messages) == "table"
      and #target.messages > 0 and not allowEmpty then
    return false
  end
  target.messages = clone(nextMessages)
  if type(updates) == "table" then
    for key, value in pairs(updates) do
      if key ~= "id" and key ~= "projectPath" and key ~= "messages" and key ~= "__allow_empty"
          and key ~= "checkpoint" and key ~= "checkpointSource" then
        target[key] = clone(value)
      end
    end
  end
  if target.name == "" or target.name == "新对话" then
    for _, message in ipairs(target.messages) do
      if type(message) == "table" and message.role == "user" and message.content and tostring(message.content) ~= "" then
        target.name = TextUtil.utf8Cap(tostring(message.content):gsub("\n", " "), 30)
        break
      end
    end
  end
  return true
end

function _M.save(id, messages, path, updates)
  return withStoreLock(editConversation, id, path, updateHistory, messages, updates)
end

function _M.clear(id, path)
  return _M.save(id, {}, path, { __allow_empty = true, todos = {} })
end

local function updateTitle(target, name)
  target.name = name
  return true
end

function _M.rename(id, name, path)
  local cleanName = trim(name)
  if cleanName == "" then return false end
  return withStoreLock(editConversation, id, path, updateTitle, cleanName)
end

local function delete(id, path)
  local expectedPath = projectPath(path)
  local current, historyError = loadRecords()
  if historyError then return false, historyError end
  local record = recordById(id, expectedPath, current)
  if not record then return false end

  local disk, indexError = readDiskIndex()
  if not disk then return false, indexError end
  local live, readError, livePath = readIndexedRecord(record.id, disk.entries[disk.byId[record.id]])
  if not live or livePath ~= expectedPath then
    conversations = nil
    return false, readError or ("record_scope_changed:" .. record.id)
  end

  local selected = _M.current(expectedPath)
  local selectedId = selected and selected.id or nil
  local saved, saveError = persistConversationsLocked({}, { record.id })
  if not saved then
    conversations = nil
    return false, saveError
  end

  if selectedId == record.id then
    local replacement, replacementIndex
    for itemIndex = #conversations, 1, -1 do
      if conversations[itemIndex].projectPath == expectedPath then
        replacement, replacementIndex = conversations[itemIndex], itemIndex
        break
      end
    end
    local map = clone(currentByProject or loadCurrentMap())
    if replacement then map[expectedPath] = replacement.id else map[expectedPath] = nil end
    currentByProject = map
    persistCurrentMap(map)
    if replacement then
      setData(CURRENT_ID_KEY, replacement.id)
      setData(LEGACY_CURRENT_INDEX_KEY, tostring(replacementIndex))
    else
      local currId = getData(CURRENT_ID_KEY, "")
      if currId == record.id then
        setData(CURRENT_ID_KEY, "")
        setData(LEGACY_CURRENT_INDEX_KEY, "0")
      end
    end
  end
  return true
end

function _M.delete(id, path)
  return withStoreLock(delete, id, path)
end

function _M.getCurrentId(path, index)
  if type(index) == "table" then
    local expected = projectPath(path)
    local selected = loadCurrentMap()[expected]
    local fallback
    for _, record in ipairs(index) do
      if projectPath(record.projectPath) == expected then
        if record.id == selected then return selected end
        fallback = record.id
      end
    end
    return fallback
  end
  local record = _M.current(path)
  return record and record.id or nil
end

return _M
