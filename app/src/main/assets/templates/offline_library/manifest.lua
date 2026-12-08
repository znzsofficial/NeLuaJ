return {
  id = "offline_library", version = 1,
  titleKey = "template_offline_library_title", descriptionKey = "template_offline_library_description",
  scenario = "An offline collection with an inline editor, search, and a versioned SQLite database.",
  themeFamilies = { "m3", "dynamic" },
  defaults = { useInternet = false, debugMode = true },
  requiredPermissions = {}, optionalCapabilities = { "debug", "modules" },
  files = {
    { source = "main.lua.tpl", path = "main.lua" },
    { source = "app/repository.lua.tpl", path = "app/repository.lua" },
    { source = "res/layout/main.lua.tpl", path = "res/layout/main.lua" },
    { source = "res/layout/record_row.lua.tpl", path = "res/layout/record_row.lua" },
    { source = "README.md.tpl", path = "README.md" },
    { source = "templates/shared/screen.lua.tpl", path = "app/screen.lua" },
    { source = "res/string/init.lua", path = "res/string/init.lua", raw = true },
    { source = "res/string/zh.lua", path = "res/string/zh.lua", raw = true },
  },
}
