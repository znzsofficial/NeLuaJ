return {
  id = "file_transfer", version = 1,
  titleKey = "template_file_transfer_title", descriptionKey = "template_file_transfer_description",
  scenario = "Open, validate and preview a JSON document, then save a copy using the system file picker.",
  themeFamilies = { "m3", "dynamic" },
  defaults = { useInternet = false, debugMode = true },
  requiredPermissions = {}, optionalCapabilities = { "debug", "modules" },
  files = {
    { source = "main.lua.tpl", path = "main.lua" },
    { source = "app/document_io.lua.tpl", path = "app/document_io.lua" },
    { source = "app/json_preview.lua.tpl", path = "app/json_preview.lua" },
    { source = "res/layout/main.lua.tpl", path = "res/layout/main.lua" },
    { source = "res/raw/sample.json", path = "res/raw/sample.json", raw = true },
    { source = "res/string/init.lua", path = "res/string/init.lua", raw = true },
    { source = "res/string/zh.lua", path = "res/string/zh.lua", raw = true },
    { source = "README.md.tpl", path = "README.md" },
    { source = "templates/shared/screen.lua.tpl", path = "app/screen.lua" },
  },
}
