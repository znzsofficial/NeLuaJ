local M = {}
local fileName = "[%w][%w_.+%-]*"

local function root()
  return activity.getLuaPath("res/doc")
end

function M.resolve(path, projectPath)
  if not path or path:sub(1, 1) == "/" then return projectPath end

  -- The explicit bundled name must never fall back to a same-named project file.
  local bundled = path:match("^res/doc/(" .. fileName .. ")$")
  if bundled then return root() .. "/" .. bundled end
  if file.exists(projectPath) then return projectPath end

  -- Keep the existing fallback for a single bare filename, with project files first.
  local luaDir = activity.getLuaDir()
  local localPath = luaDir and luaDir .. "/" .. path
  if localPath and localPath ~= projectPath and file.exists(localPath) then return localPath end
  if path:match("^" .. fileName .. "$") then
    local candidate = root() .. "/" .. path
    if file.exists(candidate) then return candidate end
  end
  return projectPath
end

local function canonicalName(path)
  local ok, name = pcall(function()
    local File = luajava.bindClass("java.io.File")
    local target = File(path)
    if not target.isFile() then return nil end
    local prefix = tostring(File(root()).getCanonicalPath()) .. "/"
    local actual = tostring(target.getCanonicalPath())
    if actual:sub(1, #prefix) == prefix then return actual:sub(#prefix + 1) end
  end)
  return ok and name or nil
end

function M.isTrusted(path)
  return canonicalName(path) ~= nil
end

function M.isSandboxGuide(path)
  local file = path:match("([^/]+)$")
  if file ~= "sandbox_zh.html" and file ~= "sandbox_en.html" then return false end
  return canonicalName(path) == file
end

return M
