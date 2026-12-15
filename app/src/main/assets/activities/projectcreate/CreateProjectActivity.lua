---@diagnostic disable: undefined-global
require "mods.bootstrap"
local ValueAnimator = luajava.bindClass "android.animation.ValueAnimator"
local DecelerateInterpolator = luajava.bindClass "android.view.animation.DecelerateInterpolator"
local File = luajava.bindClass "java.io.File"
local ColorDrawable = luajava.bindClass "android.graphics.drawable.ColorDrawable"
local TextWatcher = luajava.bindClass "android.text.TextWatcher"
local Toast = luajava.bindClass "android.widget.Toast"
local ArrayAdapter = luajava.bindClass "android.widget.ArrayAdapter"
local R = luajava.bindClass "github.znzsofficial.neluaj.R"
local ActivityUtil = require "mods.utils.ActivityUtil"
local ProjectTheme = require "mods.utils.ProjectTheme"
local Registry = require "mods.project.templates.Registry"
local Generator = require "mods.project.templates.Generator"
local Validator = require "mods.project.templates.Validator"
local Controller = require "activities.projectcreate.Controller"
local Layout = require "activities.projectcreate.Layout"
local fromConversations = (...) == "conversation"

local host, S = this, res.string
host.setTheme(R.style.Theme_NeLuaJ_Material3_DynamicColors)
host.dynamicColor()
local colors = host.themeUtil
local detected, embedded = pcall(function()
  return luajava.bindClass("com.nekolaska.editor.NeLuaRun").embedded()
end)
local templates = Registry.list(detected and embedded and "nelua" or nil)
local modules = { "time", "array", "strings", "anim", "rxlua", "vconsole" }
local formControls = { "project_appName", "project_packageName", "project_theme_family", "project_titlebar",
  "project_internet", "project_debug_mode", "project_open_after", "project_advanced_toggle" }
for _, id in ipairs(modules) do formControls[#formControls + 1] = "module_" .. id end

local binding, flow, actionBar = {}, nil, nil
local shownPage, wasBusy, formPosition, armedReviewToken
local updating, autoPackage, internetChoice = false, true, nil
local createTapGuardMs = 300
local steps = { templates = 1, configuration = 2, review = 3 }
local stepInterpolator = DecelerateInterpolator()

-- Two controls select the same eight theme values used by generated projects.
local themeFamilies = { "m3", "dyn", "mc", "compat" }
local familyLabels = { S.project_theme_family_m3, S.project_theme_family_dyn,
  S.project_theme_family_mc, S.project_theme_family_compat }
local titlebarLabels = { S.project_titlebar_custom, S.project_titlebar_system }
local themeValues, themeLabels = {}, {}
for _, option in ipairs(ProjectTheme.CREATE_CHIPS) do themeValues[option.chip] = option.value end
for i, family in ipairs(themeFamilies) do
  themeLabels[themeValues["theme_" .. family]] = familyLabels[i] .. " · " .. titlebarLabels[1]
  themeLabels[themeValues["theme_" .. family .. "_ab"]] = familyLabels[i] .. " · " .. titlebarLabels[2]
end

local function selectedTheme()
  local family = themeFamilies[binding.project_theme_family.getSelectedItemPosition() + 1] or "m3"
  local suffix = binding.project_titlebar.getSelectedItemPosition() == 1 and "_ab" or ""
  return themeValues["theme_" .. family .. suffix]
end

local function alive() return not host.isFinishing() and not host.isDestroyed() end
local function trim(value) return tostring(value or ""):match("^%s*(.-)%s*$") end
local function hideKeyboard(focus)
  if not focus then return end
  local keyboard = host.getSystemService("input_method")
  if keyboard then keyboard.hideSoftInputFromWindow(focus.getWindowToken(), 0) end
end

local function status(view, text)
  view.setVisibility(text and 0 or 8)
  view.setText(text or "")
end

local function internetMode(template)
  for _, permission in ipairs(template.requiredPermissions) do
    if permission == "INTERNET" then return "required" end
  end
  for _, capability in ipairs(template.optionalCapabilities) do
    if capability == "internet" then return "optional" end
  end
  return "unavailable"
end

local function usesInternet(template)
  local mode = internetMode(template)
  if mode ~= "optional" then return mode == "required" end
  if internetChoice ~= nil then return internetChoice end
  return template.defaults.useInternet == true
end

-- The generator keeps technical diagnostics; name the editable fields for common validation failures.
local validationErrors = {
  ["application name is required"] = { "project_name_empty", "project_appName" },
  ["invalid application name"] = { "project_name_invalid", "project_appName" },
  ["reserved application name"] = { "project_name_invalid", "project_appName" },
  ["invalid package name"] = { "project_package_invalid", "project_packageName" },
}
local function failure(result)
  if not result then return end
  if type(result) ~= "table" then return S.project_create_failed end
  local reason = tostring(result.message or result.error or "")
  local message, errorField = S.project_create_failed, nil
  local paths = {}
  if result.phase == "validate" then
    for detail, field in pairs(validationErrors) do
      if reason:find(detail, 1, true) then
        message, errorField = S[field[1]], field[2]
        break
      end
    end
  elseif result.phase == "target" and reason:find("project root is not a writable directory:", 1, true) then
    message = S.project_root_not_writable
    if result.config and result.config.rootPath then
      paths[#paths + 1] = S.project_path_label .. "\n" .. result.config.rootPath
    end
  elseif (result.phase == "target" and reason:find("target already exists", 1, true))
      or (result.phase == "publish" and reason:find("target appeared during generation", 1, true)) then
    message, errorField = S.project_exists, "project_appName"
  end
  if result.partialPath then paths[#paths + 1] = S.project_path_label .. "\n" .. result.partialPath end
  if result.cleanupError and result.stagingPath then
    paths[#paths + 1] = S.project_staging_path .. "\n" .. result.stagingPath
  end
  return message, errorField, #paths > 0 and table.concat(paths, "\n") or nil
end

local function showFiles(expanded)
  binding.review_files.setVisibility(expanded and 0 or 8)
  binding.review_files_toggle.setChecked(expanded)
  binding.review_files_toggle.setIcon(res.drawable(expanded and "s_up" or "s_down"))
end

local function showReview(result, template)
  binding.review_name.setText(result.config.appName)
  binding.review_package.setText(result.config.packageName)
  binding.review_template.setText(S[template.titleKey])
  binding.review_path.setText(result.projectPath)
  binding.review_theme_group.setVisibility(template.id == "nelua" and 8 or 0)
  binding.review_theme.setText(themeLabels[result.config.themeName])
  binding.review_permissions.setText(#result.permissions == 0 and S.project_no_permissions
    or table.concat(result.permissions, "\n"))
  local files = {}
  for _, entry in ipairs(result.files) do files[#files + 1] = entry.path end
  binding.review_files.setText(table.concat(files, "\n"))
  showFiles(false)
  binding.review_body.requestFocus()
  binding.review.scrollTo(0, 0)
end

local function restoreForm(state, errorField, details)
  local position = formPosition
  local field = errorField and binding[errorField]
  local focus = field and field.getEditText() or position and position.focus or binding.configuration_body
  focus.requestFocus()
  local token = state.token
  binding.configuration.post(function()
    if state.disposed or state.token ~= token or not alive() then return end
    local y = position and position.scroll or 0
    if field then y = field.getTop() end
    if details then y = binding.project_error_details.getTop() end
    binding.configuration.scrollTo(0, y)
  end)
end

local function settleStep(view)
  view.animate().cancel()
  view.setAlpha(1)
  view.setTranslationX(0)
end

local function enterStep(previous, nextPage)
  if not previous then return end
  settleStep(binding[previous])
  if not ValueAnimator.areAnimatorsEnabled() then return end
  local view = binding[nextPage]
  local direction = steps[nextPage] > steps[previous] and 1 or -1
  if view.getLayoutDirection() == 1 then direction = -direction end
  view.setTranslationX(host.dpToPx(12) * direction)
  view.setAlpha(0.78)
  view.animate().translationX(0).alpha(1).setDuration(180).setInterpolator(stepInterpolator).start()
end

local advanced = false
local function render(state)
  local configuring, reviewing = state.page == "configuration", state.page == "review"
  local previous = shownPage
  local changedPage, settled = previous ~= state.page, wasBusy and not state.busy
  shownPage, wasBusy = state.page, state.busy
  local compatible = configuring and Validator.themeFamily(state.template, selectedTheme()) ~= nil
  binding.templates.setVisibility(state.page == "templates" and 0 or 8)
  binding.configuration.setVisibility(configuring and 0 or 8)
  binding.review.setVisibility(reviewing and 0 or 8)
  binding.footer.setVisibility((state.page ~= "templates" or state.busy) and 0 or 8)
  binding.primary_review.setVisibility(configuring and 0 or 8)
  binding.primary_review.setEnabled(compatible and not state.busy)
  binding.primary_create.setVisibility(reviewing and 0 or 8)
  binding.primary_create.setEnabled(reviewing and not state.busy and armedReviewToken == state.token)
  binding.progress.setVisibility(state.busy and 0 or 8)
  status(binding.status, state.busy and (state.phase == "generate" and S.project_creating or S.project_preparing))
  local message, field, details = failure(state.error)
  status(binding.project_error, not field and message)

  if changedPage then
    host.setTitle(reviewing and S.project_review or S.create_project)
    actionBar.setSubtitle(S.project_create_step:format(steps[state.page], 3))
  end
  if configuring then
    local legacy = state.template.id ~= "nelua"
    binding.project_theme_options.setVisibility(legacy and 0 or 8)
    binding.project_advanced_toggle.setVisibility(legacy and 0 or 8)
    binding.project_advanced.setVisibility(legacy and advanced and 0 or 8)
    for _, id in ipairs(formControls) do binding[id].setEnabled(not state.busy) end
    binding.project_internet.setEnabled(not state.busy and internetMode(state.template) == "optional")
    binding.project_template_summary.setText(S[state.template.titleKey])
    status(binding.project_theme_compatibility, not compatible and S.project_theme_incompatible)
    binding.project_appName.setError(field == "project_appName" and message or nil)
    binding.project_packageName.setError(field == "project_packageName" and message or nil)
    status(binding.project_error_details, details)
    if changedPage or settled then restoreForm(state, field, details) end
  elseif reviewing then
    binding.review_files_toggle.setEnabled(not state.busy)
    if changedPage then
      showReview(state.preview, state.template)
      local openLabel = fromConversations and S.project_create_and_start_chat or S.project_create_and_open
      binding.primary_create.setText(state.openAfter and openLabel or S.create_project)
      -- A second tap at the same spot must not create a project as the page changes.
      local token = state.token
      binding.primary_create.postDelayed(function()
        if state.disposed or state.token ~= token or not alive() then return end
        armedReviewToken = token
        binding.primary_create.setEnabled(true)
      end, createTapGuardMs)
    end
  else
    for _, item in ipairs(templates) do binding["project_template_" .. item.id].setEnabled(not state.busy) end
    if changedPage and state.template then binding["project_template_" .. state.template.id].requestFocus() end
  end
  if changedPage then enterStep(previous, state.page) end
end

local function selectTemplate(template)
  if flow.busy or flow.page ~= "templates" or not alive() then return end
  updating = true
  -- Forced permission values should not replace the user's choice on optional templates.
  binding.project_internet.setChecked(usesInternet(template))
  if not flow.template and template.id ~= "nelua" then
    binding.project_debug_mode.setChecked(template.defaults.debugMode ~= false)
  end
  updating = false
  formPosition = nil
  flow.select(template)
end

host.setContentView(loadlayout(Layout.build(templates, selectTemplate), binding))
actionBar = host.getSupportActionBar()
actionBar.setElevation(0)
actionBar.setBackgroundDrawable(ColorDrawable(colors.getColorBackground()))
actionBar.setDisplayShowTitleEnabled(true)
actionBar.setDisplayHomeAsUpEnabled(true)
host.getWindow().setSoftInputMode(0x10)
require("mods.utils.SystemBars").apply(host.getWindow(), colors.getColorBackground(), colors.getColorSurface())

if fromConversations then
  binding.project_open_after_label.setText(S.project_open_conversation_after)
  binding.project_open_after.setContentDescription(S.project_open_conversation_after)
end

local function updateTemplatePreviews(config)
  local width = tonumber(config.screenWidthDp)
  local fontScale = tonumber(config.fontScale) or 1
  local show = (not width or width == 0 or width >= 360) and fontScale < 1.3
  for _, template in ipairs(templates) do binding["template_sample_" .. template.id].setVisibility(show and 0 or 8) end
end
local configuration = host.getResources().getConfiguration()
updateTemplatePreviews(configuration)

flow = Controller.new {
  alive = alive, task = xTask, generator = Generator, changed = render,
  complete = function(result, openAfter)
    local message, length = S.create_success, Toast.LENGTH_SHORT
    if result.cleanupError and result.stagingPath then
      message = message .. "\n" .. S.project_staging_path .. " " .. result.stagingPath
      length = Toast.LENGTH_LONG
    end
    Toast.makeText(host, message, length).show()
    local action = "project_created"
    if openAfter then action = fromConversations and "open_agent_new" or "open_project" end
    ActivityUtil.finishWith(action, result.projectPath)
    host.finish()
  end,
}

local function edited() if not updating then flow.edit() end end
local function setupSpinner(view, labels)
  local adapter = ArrayAdapter(host, android.R.layout.simple_spinner_item)
  for _, text in ipairs(labels) do adapter.add(text) end
  adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
  view.setAdapter(adapter)
  view.setSelection(0)
  local previous = 0
  view.setOnItemSelectedListener {
    onItemSelected = function(_, _, position)
      if position == previous then return end
      previous = position
      edited()
    end,
    onNothingSelected = function() end,
  }
end
setupSpinner(binding.project_theme_family, familyLabels)
setupSpinner(binding.project_titlebar, titlebarLabels)
local function setDefaultName(name)
  updating = true
  binding.project_appName.setText(name)
  binding.project_packageName.setText("com.neluaj." .. name)
  updating = false
end
setDefaultName("demo1")
binding.project_appName.addTextChangedListener(TextWatcher {
  beforeTextChanged = function() end, onTextChanged = function() end,
  afterTextChanged = function(value)
    if updating then return end
    if autoPackage then
      local segment = tostring(value or ""):lower():gsub("[^a-z0-9_]", "")
      if segment == "" then segment = "app" end
      if not segment:match("^[a-z]") then segment = "a" .. segment end
      local name = "com.neluaj." .. segment
      if not Validator.packageName(name) then name = name .. "_app" end
      updating = true
      binding.project_packageName.setText(name)
      updating = false
    end
    flow.edit()
  end,
})
binding.project_packageName.addTextChangedListener(TextWatcher {
  beforeTextChanged = function() end, onTextChanged = function() end,
  afterTextChanged = function()
    if updating then return end
    autoPackage = false
    flow.edit()
  end,
})
binding.project_internet.setOnCheckedChangeListener(function(_, checked)
  if updating or not flow.template or internetMode(flow.template) ~= "optional" then return end
  internetChoice = checked
  edited()
end)
for _, id in ipairs({ "project_debug_mode", "project_open_after" }) do
  binding[id].setOnCheckedChangeListener(edited)
end
for _, id in ipairs(modules) do binding["module_" .. id].setOnCheckedChangeListener(edited) end

binding.project_advanced_toggle.onClick = function()
  if flow.page ~= "configuration" or flow.busy then return end
  advanced = not advanced
  binding.project_advanced.setVisibility(advanced and 0 or 8)
  binding.project_advanced_toggle.setText(advanced and S.project_advanced_hide or S.project_advanced_show)
end
binding.review_files_toggle.onClick = function()
  if flow.page ~= "review" or flow.busy then return end
  showFiles(binding.review_files.getVisibility() ~= 0)
end
binding.primary_review.onClick = function()
  if flow.page ~= "configuration" or flow.busy or not alive() then return end
  local theme = selectedTheme()
  if not Validator.themeFamily(flow.template, theme) then return end
  local options = { templateId = flow.template.id, appName = trim(binding.project_appName.text),
    packageName = trim(binding.project_packageName.text), themeName = theme,
    rootPath = tostring(Bean.Path.app_root_pro_dir), useInternet = binding.project_internet.isChecked(),
    modules = {} }
  if flow.template.id ~= "nelua" then
    options.debugMode = binding.project_debug_mode.isChecked()
    for _, id in ipairs(modules) do
      if binding["module_" .. id].isChecked() then options.modules[#options.modules + 1] = id end
    end
  end
  formPosition = { focus = host.getCurrentFocus(), scroll = binding.configuration.getScrollY() }
  hideKeyboard(formPosition.focus)
  flow.review(options, binding.project_open_after.isChecked())
end
binding.primary_create.onClick = function()
  if armedReviewToken == flow.token then flow.create() end
end

local function goBack()
  if flow.page == "configuration" then hideKeyboard(host.getCurrentFocus()) end
  if not flow.back() then flow.dispose() host.finish() end
end
host.addOnBackPressedCallback(goBack)
function onOptionsItemSelected(item)
  if item.getItemId() ~= android.R.id.home then return false end
  goBack()
  return true
end
local orientation = configuration.orientation
function onConfigurationChanged(config)
  updateTemplatePreviews(config)
  if config.orientation == orientation then return end
  orientation = config.orientation
  flow.suppressOpenAfterWrite()
end
function onDestroy()
  if shownPage then settleStep(binding[shownPage]) end
  flow.dispose()
end

local root = tostring(Bean.Path.app_root_pro_dir)
flow.initialize(function()
  for i = 1, 1000 do if not File(root .. "/demo" .. i).exists() then return "demo" .. i end end
  return "demo1"
end, setDefaultName)
