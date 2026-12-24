local ASSETS = ASSETS or "legacy/app/src/main/assets/"
package.preload["mods.agent.ToolRegistry"] = assert(loadfile(ASSETS .. "mods/agent/ToolRegistry.lua"))

-- ConversationStore.loadIndex + getData 回退 + InitReader.readFields 行为测试
package.preload["mods.agent.ConversationStore"] = assert(loadfile(ASSETS .. "mods/agent/ConversationStore.lua"))
package.preload["mods.utils.LuaKV"] = assert(loadfile(ASSETS .. "mods/utils/LuaKV.lua"))
package.preload["mods.utils.TextUtil"] = assert(loadfile(ASSETS .. "mods/utils/TextUtil.lua"))
local LuaKV = require("mods.utils.LuaKV")
local CS = assert(loadfile(ASSETS .. "mods/agent/ConversationStore.lua"))()
local readCount = 0
package.loaded["mods.project.InitLuaUtil"] = { summary = function(path)
  readCount = readCount + 1
  if path ~= "/project" then return { ok = false } end
  return { ok = true, values = { app_name = "我的应用", package_name = "com.demo.app", ver_code = 11, debug_mode = false } }
end }
local IR = assert(loadfile(ASSETS .. "mods/project/InitReader.lua"))()
IR.hasConfig = function() return false end

-- LuaKV 根指向临时目录；编解码用可往返的 Lua 序列化器（桌面无 json 全局）
local kvRoot = ((os.getenv("TEMP") or "/tmp"):gsub("\\", "/")) .. "/test_luakv_" .. tostring(os.time()) .. "_" .. tostring(math.random(1000000))
local function kvSer(v)
  local t = type(v)
  if t == "string" then return string.format("%q", v) end
  if t == "number" or t == "boolean" or t == "nil" then return tostring(v) end
  if t == "table" then
    local parts = {}
    for k, item in pairs(v) do
      parts[#parts + 1] = "[" .. kvSer(k) .. "]=" .. kvSer(item)
    end
    return "{" .. table.concat(parts, ",") .. "}"
  end
  return "nil"
end
local function kvDeser(s)
  local f = loadstring("return " .. s)
  return f and f()
end
LuaKV.configure({
  root = function() return kvRoot end,
  encode = kvSer,
  decode = kvDeser,
})

local failures = 0
local function check(name, cond)
  if cond then
    print("PASS  " .. name)
  else
    failures = failures + 1
    print("FAIL  " .. name)
  end
end

-- ── 1. 未 configure 时的默认回退（this 不存在 → 返回空，不崩溃）──
local plain = CS.load()
check("unconfigured load returns empty table", type(plain) == "table" and #plain == 0)
local idx = CS.loadIndex()
check("unconfigured loadIndex returns empty table", type(idx) == "table" and #idx == 0)

-- ── 2. configure：encode/decode 用引用注册表旁路（真实环境为 json）──
local data = {}
local registry = {}
local nextRef = 0
CS.configure({
  getData = function(key, def) return data[key] ~= nil and data[key] or def end,
  setData = function(key, value) data[key] = value; return true end,
  encode = function(v)
    nextRef = nextRef + 1
    registry[nextRef] = v
    return "REF:" .. nextRef
  end,
  decode = function(s)
    local n = tonumber(tostring(s or ""):match("REF:(%d+)"))
    return n and registry[n] or nil
  end,
  getProjectPath = function() return "/sdcard/LuaJ/Projects/Demo" end,
  normalizeProjectPath = function(p) return tostring(p or ""):gsub("/+$", "") end,
})

local rec = CS.create("测试会话", "/sdcard/LuaJ/Projects/Demo")
check("create returns record", rec ~= nil and rec.id ~= nil)
check("create assigned path", rec.projectPath == "/sdcard/LuaJ/Projects/Demo")

CS.save(rec.id, { { role = "user", content = "你好" }, { role = "assistant", content = "在" } }, rec.projectPath)
CS.save(rec.id, { { role = "user", content = "你好" }, { role = "assistant", content = "在" }, { role = "user", content = "继续" } }, rec.projectPath, { usage = { tokens = 1234 } })

-- ── 3. loadIndex：仅元数据 + messageCount ──
local list = CS.load()
check("load returns full record with messages", list[1] ~= nil and type(list[1].messages) == "table" and #list[1].messages == 3)

local index = CS.loadIndex()
check("loadIndex returns one row", #index == 1)
check("loadIndex row has id", index[1].id == rec.id)
check("loadIndex row has name", index[1].name == "测试会话")
check("loadIndex row has projectPath", index[1].projectPath == "/sdcard/LuaJ/Projects/Demo")
check("loadIndex row has messageCount", index[1].messageCount == 3)
check("loadIndex row has no messages table", index[1].messages == nil)
check("loadIndex row keeps usage", type(index[1].usage) == "table" and tonumber(index[1].usage.tokens) == 1234)
check("indexed current selection requires no message bodies", CS.getCurrentId(rec.projectPath, index) == rec.id)
CS.save(rec.id, list[1].messages, rec.projectPath, { running = true })
check("index records an unsettled run", CS.loadIndex()[1].runPending == true)
CS.save(rec.id, list[1].messages, rec.projectPath, { running = false })
check("settlement clears the index badge", CS.loadIndex()[1].runPending == nil)

-- 深隔离：改 index 行不影响 store 内部
index[1].name = "被篡改"
check("loadIndex rows are isolated from store", CS.loadIndex()[1].name == "测试会话")

-- loadIndex(force) 与 load 一致
local index2 = CS.loadIndex(true)
check("loadIndex force returns same count", #index2 == 1 and index2[1].messageCount == 3)

-- ── 4. 多会话排序无关性 + rename 后 loadIndex 同步 ──
local rec2 = CS.create("第二个会话", "/sdcard/LuaJ/Projects/Other")
CS.save(rec2.id, { { role = "user", content = "hi" } }, rec2.projectPath)
local index3 = CS.loadIndex()
check("loadIndex two rows", #index3 == 2)
CS.rename(rec2.id, "改名后", rec2.projectPath)
local index4 = CS.loadIndex()
local found = false
for _, row in ipairs(index4) do
  if row.id == rec2.id then found = (row.name == "改名后") end
end
check("rename reflected in loadIndex", found)

-- 删除后 loadIndex 同步
CS.delete(rec.id, "/sdcard/LuaJ/Projects/Demo")
local index5 = CS.loadIndex()
check("delete reflected in loadIndex", #index5 == 1 and index5[1].id == rec2.id)

-- ── 5. InitReader.readFields 批量读取 ──
local fields = IR.readFields("/project", { "app_name", "package_name" })
check("readFields uses one static metadata read", readCount == 1)
check("readFields returns table", type(fields) == "table")
check("readFields app_name", fields.app_name == "我的应用")
check("readFields package_name", fields.package_name == "com.demo.app")
check("readFields omits unrequested keys", fields.version_code == nil)

local single = IR.readField("/project", "appname")
check("readField uses the normalized legacy alias", single == "我的应用")
check("readField preserves false and numeric values", IR.readField("/project", "debugmode") == "false"
  and IR.readField("/project", "version_code") == "11")
local missing = IR.readField("/project", "no_such_key")
check("readField missing key returns nil", missing == nil)
check("readFields missing file returns nil", IR.readFields("/missing", { "app_name" }) == nil)

-- ── 6. ToolSchemas 纯数据完整性 ──
local TS = assert(loadfile(ASSETS .. "mods/agent/ToolSchemas.lua"))()
check("ToolSchemas has 22 tools", type(TS) == "table" and #TS == 22)
local toolNames, dup = {}, false
for _, t in ipairs(TS) do
  local n = t["function"] and t["function"].name
  if not n or toolNames[n] then dup = true end
  toolNames[n] = true
end
check("ToolSchemas names unique", not dup)
check("ToolSchemas includes project/task tools",
  toolNames.run_subtask and toolNames.update_todos and toolNames.build_project and toolNames.run_project)

-- ── 7. LuaKV：读写/删除/键名编码 ──
local kvTestRoot = kvRoot .. "_unit"
LuaKV.configure({ root = function() return kvTestRoot end, encode = kvSer, decode = kvDeser })
check("kv set/get string", (function()
  LuaKV.set("ns", "k1", "hello")
  return LuaKV.get("ns", "k1") == "hello"
end)())
check("kv set/get table", (function()
  LuaKV.set("ns", "k2", { a = 1, b = "x" })
  local v = LuaKV.get("ns", "k2")
  return v and v.a == 1 and v.b == "x"
end)())
check("kv weird key encoded safely", (function()
  LuaKV.set("ns", "a/b c", "ok")
  return LuaKV.get("ns", "a/b c") == "ok"
end)())
check("kv missing key returns default", LuaKV.get("ns", "nope", "dft") == "dft")
check("kv delete removes", (function()
  LuaKV.delete("ns", "k1")
  return LuaKV.get("ns", "k1", "gone") == "gone"
end)())
check("kv delete does not restore a leftover bak", (function()
  local path = kvTestRoot .. "/ns/stuck.json"
  assert(LuaKV.writeAtomic(path, "main"))
  local bakFile = io.open(path .. ".bak", "wb")
  bakFile:write("backup")
  bakFile:close()
  local realRemove = os.remove
  os.remove = function(target)
    if target == path .. ".bak" then return nil, "busy" end
    return realRemove(target)
  end
  local deleted = LuaKV.delete("ns", "stuck")
  os.remove = realRemove
  local opened, main = pcall(io.open, path, "rb")
  local restored = opened and main ~= nil
  if restored then main:close() end
  local bakOpened, bak = pcall(io.open, path .. ".bak", "rb")
  local bakLeft = bakOpened and bak ~= nil
  if bakLeft then bak:close() end
  realRemove(path)
  realRemove(path .. ".bak")
  return deleted == false and not restored and bakLeft
end)())
check("kv no tmp residue", LuaKV.read(kvTestRoot .. "/ns/k1.json.tmp") == nil)
check("kv read restores a bak left by an interrupted replace", (function()
  local path = kvTestRoot .. "/ns/recover.json"
  assert(LuaKV.writeAtomic(path, "good"))
  assert(os.rename(path, path .. ".bak"))
  local first = LuaKV.read(path)
  local second = LuaKV.read(path)
  return first == "good" and second == "good"
end)())
check("kv encode failure does not throw", (function()
  local previous = {
    root = function() return kvTestRoot end,
    encode = kvSer,
    decode = kvDeser,
  }
  LuaKV.configure({
    root = previous.root,
    encode = function() error("boom") end,
    decode = kvDeser,
  })
  local ok, result = pcall(LuaKV.set, "ns", "explode", "x")
  LuaKV.configure(previous)
  return ok and result == false
end)())
check("kv read survives close EIO", (function()
  local realOpen = io.open
  io.open = function()
    return {
      read = function() return "kept" end,
      close = function() error("close failed: EIO") end,
    }
  end
  local ok, content = pcall(LuaKV.read, "ignored")
  io.open = realOpen
  return ok and content == "kept"
end)())
check("kv missing-file fallback preserves Java dot-call convention", (function()
  local realOpen, realBridge = io.open, luajava
  local calls = 0
  io.open = function() return nil, "unclassified read error" end
  luajava = {
    bindClass = function() error("constructor unavailable") end,
    newInstance = function(className, path)
      assert(className == "java.io.File" and type(path) == "string")
      return { exists = function(...)
        assert(select("#", ...) == 0, "Java method must not receive a Lua self argument")
        calls = calls + 1
        return false
      end }
    end,
  }
  local ok, content, err = pcall(LuaKV.read, "missing-fallback")
  io.open, luajava = realOpen, realBridge
  return ok and content == nil and err == "missing" and calls == 2
end)())

-- ── 8. 旧整包 → 按记录 KV 迁移（独立根 + 独立 Store 实例）──
local legacyRoot = kvRoot .. "_legacy"
LuaKV.configure({ root = function() return legacyRoot end, encode = kvSer, decode = kvDeser })
local legacyShared = {}
local CS2 = assert(loadfile(ASSETS .. "mods/agent/ConversationStore.lua"))()
local legacyRecord = {
  id = "conv_legacy",
  name = "旧会话",
  projectPath = "/sdcard/LuaJ/Projects/Demo",
  messages = {},
  createdAt = "01-01 00:00",
}
registry[#registry + 1] = legacyRecord
legacyShared.ai_conversations = "REF:" .. #registry
CS2.configure({
  getData = function(k, d) return legacyShared[k] ~= nil and legacyShared[k] or d end,
  setData = function(k, v) legacyShared[k] = v; return true end,
  encode = function(v)
    registry[#registry + 1] = v
    return "REF:" .. #registry
  end,
  decode = function(s)
    local n = tonumber(tostring(s or ""):match("REF:(%d+)"))
    return n and registry[n] or nil
  end,
})
local migrated = CS2.load(true)
check("legacy blob migrates to store", #migrated == 1 and migrated[1].id == "conv_legacy")
check("legacy record written to KV", LuaKV.exists("conversations", "conv_legacy"))
check("index written", LuaKV.read(legacyRoot .. "/conversations/_index.json") ~= nil)
check("legacy SharedData cleared after migration", legacyShared.ai_conversations == nil)

if failures == 0 then
  print("ALL-PASS")
else
  print("FAILURES: " .. failures)
  os.exit(1)
end
