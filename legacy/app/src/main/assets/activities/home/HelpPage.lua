--- 首页「帮助」tab；目录和编辑器「帮助」共用实现。
local M = {}
local DocList = require "mods.help.DocList"
local state = {}
local built, release

function M.build()
  if not built then
    built, release = DocList.build(res.string.home_tab_help or res.string.help, state)
  end
  return built
end

function M.dispose()
  if release then release() end
  built, release = nil, nil
end

return M
