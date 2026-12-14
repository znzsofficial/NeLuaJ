-- Run the actual read/constructor boundary with LuaJ++ multi-return semantics.
-- Stop before Android class enumeration, which requires the device class loader.
local f = assert(io.open(ASSETS .. "activities/fix/FixActivity.lua", "rb"))
local body = f:read("*a")
f:close()
local readLexer = assert(body:match("local function fixImport%(%)%s*(.-)%s*local names, previous"))
local sample = [=[print(type(json.decode([[
{
"1":{}
}
]])."1"))
print(tointeger("0xffffffffffffffff"))
😃💩😊]=]
local input, closed, calls = sample, false, 0
local env = {
  assert = assert,
  io = { open = function()
    return { read = function() return input, input == nil and "read failed" or nil end,
      close = function() closed = true end }
  end },
  LuaLexer = function(...)
    assert(closed and select("#", ...) == 1, "LuaLexer expects only the source")
    calls = calls + 1
    return (...)
  end,
}
local run = assert(load(readLexer .. "\nreturn lexer", "@import-reader", "t", env))
assert(run() == sample)
input, closed = "", false
assert(run() == "")
input, closed = nil, false
local ok, err = pcall(run)
assert(not ok and tostring(err):find("read failed") and closed and calls == 2)
print("ALL-PASS import lexer argument count and read failures")
