--- Both editor bars and their settings use real sp values.
local M = { min = 12, max = 24 }
local DEFAULT = 14

function M.read(key)
  local value = tonumber(this.getSharedData(key))
  if not value or value ~= value then return DEFAULT end
  local size = math.floor(value + 0.5)
  -- Older defaults and compact presets relied on the loader scaling the value twice.
  if size < M.min then return DEFAULT end
  return math.min(size, M.max)
end

return M
