-- Run via tests/Run from the repository root, with a new, empty output directory.
local root = assert(os.getenv('NELUAJ_TEMPLATE_FIXTURES'))
package.path = (os.getenv('NELUAJ_ASSETS') or 'legacy/app/src/main/assets') .. '/?.lua;' .. package.path
local generator = require('mods.project.templates.Generator').new {}
local theme = require('mods.utils.ProjectTheme').DEFAULT
local all = os.getenv('NELUAJ_RUNTIME_MATRIX') == '1'
local ids = all and require('mods.project.templates.Registry').IDS or { 'empty', 'list', 'file_transfer' }
local stage = all and 'R1' or 'R0'
for _, id in ipairs(ids) do
  local result = generator.generate {
    templateId = id, appName = stage .. '_' .. id, packageName = 'com.neluaj.qa.' .. stage:lower() .. '.' .. id,
    rootPath = root, themeName = theme,
  }
  assert(result.ok, result.error)
  print(result.projectPath, #result.files)
end
