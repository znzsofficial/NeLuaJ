return {
  id = "empty", version = 1,
  titleKey = "template_empty_title", descriptionKey = "template_empty_description",
  scenario = "Standalone project with a direct setContentView call and an empty layout.",
  themeFamilies = { "m3", "dynamic", "mc", "compat" },
  defaults = { useInternet = false, debugMode = true },
  requiredPermissions = {}, optionalCapabilities = { "internet", "debug", "modules" },
  files = {
    { source = "main.lua.tpl", path = "main.lua" },
    { source = "res/layout/main.lua.tpl", path = "res/layout/main.lua" },
    { source = "README.md.tpl", path = "README.md" },
  },
}
