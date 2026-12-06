return {
  id = "form", version = 1,
  titleKey = "template_form_title", descriptionKey = "template_form_description",
  scenario = "A validated name input, themed icon button and greeting feedback.",
  themeFamilies = { "m3", "dynamic" },
  defaults = { useInternet = false, debugMode = true },
  requiredPermissions = {}, optionalCapabilities = { "internet", "debug", "modules" },
  files = {
    { source = "main.lua.tpl", path = "main.lua" },
    { source = "res/layout/main.lua.tpl", path = "res/layout/main.lua" },
    { source = "README.md.tpl", path = "README.md" },
    { source = "templates/shared/screen.lua.tpl", path = "app/screen.lua" },
    { source = "res/string/init.lua", path = "res/string/init.lua", raw = true },
    { source = "res/string/zh.lua", path = "res/string/zh.lua", raw = true },
  },
}
