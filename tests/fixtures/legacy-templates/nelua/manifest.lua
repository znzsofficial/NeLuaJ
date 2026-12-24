return {
  id = "nelua", version = 2,
  titleKey = "template_nelua_title", descriptionKey = "template_nelua_description",
  scenario = "A NeLua counter with a separate declarative layout and a click handler.",
  themeFamilies = { "m3", "dynamic", "mc", "compat" },
  defaults = { useInternet = true, debugMode = false },
  requiredPermissions = { "INTERNET" }, optionalCapabilities = {},
  files = {
    { source = "main.lua.tpl", path = "main.lua" },
    { source = "layout.lua.tpl", path = "res/layout/main.lua" },
    { source = "nelua.json.tpl", path = "nelua.json" },
    { source = "README.md.tpl", path = "README.md" },
  },
}
