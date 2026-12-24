local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local Controller = require "activities.projectcreate.Controller"
local function harness()
  local h = { jobs = {}, completions = {}, events = 0, alive = true, writes = 0 }
  local function result(options)
    return { ok = true, config = options, projectPath = "/Projects/" .. options.appName,
      files = { { path = "main.lua" } }, permissions = {} }
  end
  h.state = Controller.new {
    alive = function() return h.alive end,
    changed = function() h.events = h.events + 1 end,
    task = function(work, callback, dispatcher)
      assert(dispatcher == "io")
      if h.launchFailure then error("cannot launch") end
      h.jobs[#h.jobs + 1] = { work = work, callback = callback }
      return { cancel = function() error("writer must not be cancelled") end }
    end,
    generator = {
      preview = function(options)
        if h.previewFailure then return { ok = false, phase = "validate", message = "invalid" } end
        return result(options)
      end,
      generate = function(options)
        h.writes = h.writes + 1
        if h.throwGenerate then error("write failed") end
        if h.generateFailure then return { ok = false, phase = "write", stagingPath = "/stage", cleanupError = "cleanup" } end
        return result(options)
      end,
    },
    complete = function(value, openAfter) h.completions[#h.completions + 1] = { value, openAfter } end,
  }
  function h.run()
    local job = table.remove(h.jobs, 1)
    assert(job)
    job.result = job.work()
    job.callback(job.result)
    return job
  end
  return h
end
local function options()
  return { appName = "demo", templateId = "form", modules = { "time" } }
end
local function selected()
  local h = harness()
  assert(h.state.page == "templates")
  assert(h.state.select({ id = "form" }))
  assert(h.state.page == "configuration")
  return h
end
-- Preview and generation capture detached config; duplicate callbacks are inert.
local h = selected()
local input = options()
h.state.review(input, true)
input.appName, input.modules[1] = "changed", "array"
assert(h.state.busy and #h.jobs == 1)
h.state.review(input, false)
assert(#h.jobs == 1)
assert(not h.state.select({ id = "blank" }))
local previewJob = h.run()
assert(h.state.page == "review")
assert(h.state.preview.config.appName == "demo")
assert(h.state.options.modules[1] == "time")
local events = h.events
previewJob.callback(previewJob.result)
assert(h.events == events)
h.state.create()
h.state.create()
assert(#h.jobs == 1)
local writeJob = h.run()
assert(h.writes == 1 and #h.completions == 1 and h.completions[1][2] == true)
assert(h.completions[1][1].config.appName == "demo" and h.completions[1][1].config.modules[1] == "time")
writeJob.callback(writeJob.result)
assert(#h.completions == 1)

-- Back returns through configuration; another confirmation needs a fresh preview.
h = selected()
h.state.review(options(), false)
h.run()
assert(h.state.page == "review" and h.state.preview and not h.state.edit())
assert(h.state.back() and h.state.page == "configuration" and not h.state.preview)
h.state.create()
assert(#h.jobs == 0)
assert(h.state.back() and h.state.page == "templates")
assert(not h.state.back())
assert(h.state.select({ id = "webview" }))
assert(not h.state.preview)

-- Navigate away while preview runs; late delivery must not overwrite the new page.
h = selected()
h.state.review(options(), false)
assert(h.state.back())
assert(not h.state.busy and h.state.page == "templates")
h.state.select({ id = "blank" })
events = h.events
h.run()
assert(h.events == events and h.state.template.id == "blank" and not h.state.preview)

-- Finishing/destroyed hosts suppress UI effects while the write still completes.
for _, detached in ipairs({ "destroyed", "finishing" }) do
  h = selected()
  h.state.review(options(), false)
  h.run()
  h.state.create()
  assert(not h.state.back(), "Back exits a running writer without cancelling it")
  if detached == "destroyed" then h.state.dispose() else h.alive = false end
  events = h.events
  h.run()
  assert(h.writes == 1 and #h.completions == 0 and events == h.events)
end

-- Failures return to the editable configuration and keep structured cleanup details.
h = selected()
h.previewFailure = true
h.state.review(options(), false)
h.run()
assert(h.state.page == "configuration" and not h.state.busy and h.state.error.phase == "validate" and not h.state.preview)
h.previewFailure = false
h.state.review(options(), false)
h.run()
h.generateFailure = true
h.state.create()
h.run()
assert(h.state.page == "configuration" and not h.state.busy and h.state.error.cleanupError == "cleanup" and not h.state.preview)
h.generateFailure = false
h.state.review(options(), false)
h.run()
h.throwGenerate = true
h.state.create()
h.run()
assert(not h.state.busy and tostring(h.state.error):find("write failed"))
h.launchFailure = true
h.state.review(options(), false)
assert(not h.state.busy and tostring(h.state.error):find("cannot launch"))

-- Default-name lookup has the same lifecycle guard.
h = harness()
local applied = false
h.state.initialize(function() return "demo2" end, function() applied = true end)
h.state.dispose()
h.run()
assert(not applied)
h = selected()
h.state.review(options(), false)
h.run()
h.state.create()
h.run()
assert(h.completions[1][2] == false)

-- Legacy callers keep show(deps), but no function crosses the Activity boundary.
local route, arguments, mode
package.loaded["mods.utils.ActivityUtil"] = { open = function(name, ...)
  route, arguments, mode = name, select("#", ...), (...)
  return true
end }
assert(require("activities.main.CreateProject").show({ openProject = function() error("local callback") end }))
assert(route == "project_create" and arguments == 0)
assert(require("activities.main.CreateProject").show({ openConversation = true }))
assert(route == "project_create" and arguments == 1 and mode == "conversation")

-- Assemble the real Activity and layout with host doubles and drive the UI handlers.
local views, jobs, returned, finished, tree = {}, {}, nil, false, nil
local reviewed, previewFailure, generateFailure, back, focused, title, subtitle, toast
local keyboardHides, orientation, writes = 0, 1, 0
local delayedActions = {}
local motionEnabled = true
local function field(node)
  local view = { text = node.text or "", checked = node.checked == true,
    visibility = node.visibility == "gone" and 8 or 0, scrollY = 0, icon = node.icon,
    imeOptions = node.imeOptions }
  function view.setText(text)
    view.text = text
    if view.watcher then view.watcher.afterTextChanged(text) end
  end
  function view.setChecked(value)
    if view.checked == value then return end
    view.checked = value
    if view.listener then view.listener(view, value) end
  end
  function view.isChecked() return view.checked end
  function view.setVisibility(value) view.visibility = value end
  function view.getVisibility() return view.visibility end
  function view.setEnabled(value) view.enabled = value end
  function view.setError(value) view.error = value end
  function view.setIcon(value) view.icon = value end
  function view.setContentDescription(value) view.description = value end
  function view.setOnCheckedChangeListener(fn) view.listener = fn end
  function view.setAdapter(adapter) view.adapter = adapter end
  function view.setSelection(position)
    view.position = position
    if view.selectionListener then view.selectionListener.onItemSelected(view, nil, position, position) end
  end
  function view.getSelectedItemPosition() return view.position or -1 end
  function view.setOnItemSelectedListener(listener) view.selectionListener = listener end
  function view.addTextChangedListener(watcher) view.watcher = watcher end
  function view.post(fn) fn() end
  function view.postDelayed(fn, ms)
    assert(ms > 0 and ms <= 350)
    delayedActions[#delayedActions + 1] = fn
  end
  function view.getScrollY() return view.scrollY end
  function view.scrollTo(x, y) assert(x == 0) view.scrollY = y end
  function view.getTop() return node.id == "project_packageName" and 128 or 48 end
  function view.getEditText() return view end
  function view.requestFocus() focused = view end
  function view.getWindowToken() return "creation_window" end
  function view.getLayoutDirection() return 0 end
  function view.setAlpha(value) view.alpha = value end
  function view.setTranslationX(value) view.translationX = value end
  function view.animate()
    local animation = {}
    function animation.cancel() end
    function animation.translationX(value) animation.endX = value return animation end
    function animation.alpha(value) animation.endAlpha = value return animation end
    function animation.setDuration() return animation end
    function animation.setInterpolator() return animation end
    function animation.start()
      view.enteredFrom = view.translationX
      view.translationX, view.alpha = animation.endX, animation.endAlpha
    end
    return animation
  end
  view.onClick = node.onClick
  return view
end
local ids = setmetatable({}, { __index = function(_, key) return key end })
local fakeR = { style = ids, attr = ids }
luajava = { bindClass = function(name)
  if name:match("%.R$") then return fakeR end
  if name == "android.animation.ValueAnimator" then
    return { areAnimatorsEnabled = function() return motionEnabled end }
  end
  if name == "android.view.animation.DecelerateInterpolator" then return function() return {} end end
  if name == "android.text.TextWatcher" or name == "android.graphics.drawable.ColorDrawable" then
    return function(value) return value end
  end
  if name == "android.graphics.drawable.GradientDrawable" then
    return function()
      local shape = {}
      function shape.setCornerRadius(radius) shape.radius = radius end
      function shape.setColor(color) shape.color = color end
      function shape.setStroke(width, color) shape.stroke = { width, color } end
      return shape
    end
  end
  if name == "java.io.File" then return function() return { exists = function() return false end } end end
  if name == "android.widget.Toast" then
    return { LENGTH_SHORT = 0, LENGTH_LONG = 1,
      makeText = function(_, text, _) return { show = function() toast = text end } end }
  end
  if name == "android.widget.ArrayAdapter" then
    return function(_, resource)
      assert(resource == "simple_spinner_item")
      local adapter = { items = {} }
      function adapter.add(text) adapter.items[#adapter.items + 1] = text end
      function adapter.setDropDownViewResource(value)
        assert(value == "simple_spinner_dropdown_item")
        adapter.dropdownResource = value
      end
      return adapter
    end
  end
  return name
end }
_G["import"] = function(name) _G[name:match("([^%.]+)$")] = name end
for _, name in ipairs({ "android.widget.LinearLayout", "android.widget.ScrollView", "android.widget.Spinner",
    "com.google.android.material.textview.MaterialTextView", "com.google.android.material.chip.Chip",
    "com.google.android.material.card.MaterialCardView", "com.google.android.material.chip.ChipGroup",
    "com.google.android.material.materialswitch.MaterialSwitch" }) do
  local class = name
  package.preload[class] = function() return class end
end
local colors = setmetatable({}, { __index = function() return function() return 1 end end })
activity = { themeUtil = colors, dpToPx = function(value) return value end,
  isFinishing = function() return finished end, isDestroyed = function() return false end,
  setTheme = function() end, dynamicColor = function() end,
  setTitle = function(value) title = value end,
  setContentView = function() end,
  getResources = function() return { getConfiguration = function() return { orientation = orientation } end } end,
  getCurrentFocus = function() return focused end,
  getSystemService = function(name)
    assert(name == "input_method")
    return { hideSoftInputFromWindow = function(token)
      assert(token == "creation_window")
      keyboardHides = keyboardHides + 1
    end }
  end,
  getSupportActionBar = function()
    return { setElevation = function() end, setBackgroundDrawable = function() end,
      setDisplayShowTitleEnabled = function() end, setDisplayHomeAsUpEnabled = function() end,
      setSubtitle = function(value) subtitle = value end }
  end,
  addOnBackPressedCallback = function(callback) back = callback end,
  finish = function() finished = true end,
  getWindow = function() return { setSoftInputMode = function() end } end,
}
this, Bean = activity, { Path = { app_root_pro_dir = "/Projects" } }
android = { R = { id = { home = 1 }, layout = ids } }
res = { string = setmetatable({ project_create_step = "Step %d of %d" }, getmetatable(ids)), layout = {}, drawable = function(name)
  assert(name == "s_down" or name == "s_up")
  return name
end }
package.loaded["mods.bootstrap"] = true
package.loaded["mods.utils.SystemBars"] = { apply = function() end }
package.loaded["mods.utils.ActivityUtil"] = { finishWith = function(action, path) returned = { action, path } end }
local Registry = require "mods.project.templates.Registry"
local Validator = require "mods.project.templates.Validator"
package.loaded["mods.project.templates.Generator"] = {
  preview = function(options)
    reviewed = options
    if previewFailure then return previewFailure end
    local ok, config = pcall(Validator.validate, options, Registry.get(options.templateId))
    if not ok then return { ok = false, phase = "validate", message = config } end
    return { ok = true, config = config, projectPath = config.projectPath,
      files = { { path = "main.lua" }, { path = "README.md" } }, permissions = config.permissions }
  end,
  generate = function(options)
    writes = writes + 1
    if generateFailure then return generateFailure end
    return { ok = true, config = options, projectPath = "/Projects/" .. options.appName }
  end,
}
res.layout.new_project = assert(loadfile(assets .. "res/layout/new_project.lua"))()
loadlayout = function(layout, binding)
  tree = layout
  local function walk(node, parent)
    if node.id then
      local view = field(node)
      view.parentType = parent and parent[1]
      binding[node.id] = view
    end
    for _, child in ipairs(node) do if type(child) == "table" then walk(child, node) end end
  end
  walk(layout)
  views = binding
  return {}
end
xTask = function(work, callback, dispatcher)
  assert(dispatcher == "io")
  jobs[#jobs + 1] = function() callback(work()) end
end
local launchCreator = assert(loadfile(assets .. "activities/projectcreate/CreateProjectActivity.lua"))
local function runJob()
  assert(#jobs == 1)
  table.remove(jobs, 1)()
end
local function finishTapGuard()
  local due = delayedActions
  delayedActions = {}
  for _, callback in ipairs(due) do callback() end
end
local function configurationChanged(newOrientation, width, fontScale)
  orientation = newOrientation
  onConfigurationChanged({ orientation = orientation, screenWidthDp = width, fontScale = fontScale })
end
launchCreator()
runJob()
assert(views.templates.visibility == 0 and views.footer.visibility == 8 and title == "create_project")
assert(subtitle == "Step 1 of 3")
assert(views.project_appName.imeOptions == "actionNext|flagNoFullscreen")
assert(views.project_packageName.imeOptions == "actionDone|flagNoFullscreen")
local choices = {}
local function findChoices(node)
  assert(node[1] ~= "android.widget.ImageView", "Use actual View previews, not illustrations")
  assert(node.text ~= "project_use_template", "The whole card is the action")
  if node.contentDescription and node.onClick then choices[#choices + 1] = node end
  for _, child in ipairs(node) do if type(child) == "table" then findChoices(child) end end
end
findChoices(tree)
assert(#choices == #Registry.IDS)
assert(choices[1].id == "project_template_empty" and choices[2].id == "project_template_blank")
assert(choices[1][2][2][3].text == "template_empty_description" and choices[2][2][2][3].text == "template_blank_description")
configurationChanged(1, 320, 1)
assert(views.template_sample_empty.visibility == 8 and views.template_sample_blank.visibility == 8)
configurationChanged(1, 410, 1.4)
assert(views.template_sample_empty.visibility == 8)
configurationChanged(1, 410, 1)
assert(views.template_sample_empty.visibility == 0 and views.template_sample_blank.visibility == 0)
local ProjectTheme = require "mods.utils.ProjectTheme"
for _, option in ipairs(ProjectTheme.CREATE_CHIPS) do assert(not views[option.chip]) end
assert(views.module_time and views.module_vconsole, "Module Chips remain available")
assert(#views.project_theme_family.adapter.items == 4 and #views.project_titlebar.adapter.items == 2)
local card = "com.google.android.material.card.MaterialCardView"
assert(views.project_theme_family.parentType == card and views.project_titlebar.parentType == card)
local function noninteractive(node)
  assert(not node.onClick and not node.focusable and not node.clickable)
  assert(node.backgroundColor == nil and node[1] ~= card, "A preview should not add nested blocks or cards")
  if node.background then assert(node.background.radius > 0, "Tinted preview details use rounded shapes") end
  for _, child in ipairs(node) do
    if type(child) == "table" then noninteractive(child) end
  end
end
for _, choice in ipairs(choices) do
  assert(choice[1] == card and choice.radius == "16dp")
  local panel
  for _, child in ipairs(choice[2]) do
    if type(child) == "table" and child.importantForAccessibility == 4 then
      assert(not panel, "Each template has one preview")
      panel = child
    end
  end
  assert(panel and panel[1] == "android.widget.LinearLayout" and #panel >= 2)
  noninteractive(panel)
end
choices[1].onClick()
assert(views.project_template_summary.text == "template_empty_title" and views.primary_review.enabled)
assert(subtitle == "Step 2 of 3")
assert(views.configuration.enteredFrom > 0 and views.configuration.translationX == 0)
views.primary_review.onClick()
runJob()
assert(views.review.visibility == 0 and reviewed.templateId == "empty")
assert(subtitle == "Step 3 of 3" and views.primary_create.text == "project_create_and_open")
back()
assert(views.configuration.enteredFrom < 0 and views.review.alpha == 1)
finishTapGuard()
motionEnabled = false
back()
assert(views.templates.visibility == 0 and views.templates.enteredFrom == nil)
motionEnabled = true

views.module_time.setChecked(true)
views.project_template_nelua.onClick()
assert(views.project_theme_options.visibility == 8 and views.project_advanced_toggle.visibility == 8)
views.primary_review.onClick()
runJob()
assert(views.review.visibility == 0 and reviewed.templateId == "nelua" and reviewed.debugMode == nil)
assert(views.review_theme_group.visibility == 8 and #reviewed.modules == 0)
back()
finishTapGuard()
back()
assert(views.module_time.isChecked())
views.module_time.setChecked(false)

-- Exercise every dropdown combination on the blank template: exact legacy
-- theme values and generator flags must survive the new presentation.
views.project_template_blank.onClick()
assert(views.project_theme_options.visibility == 0 and views.project_advanced_toggle.visibility == 0)
assert(views.project_template_summary.text == "template_blank_title")
assert(views.project_advanced.visibility == 8 and views.primary_review.enabled)
for family = 0, 3 do
  for titlebar = 0, 1 do
    if family == 0 and titlebar == 1 then views.project_advanced_toggle.onClick() end
    views.project_theme_family.setSelection(family)
    views.project_titlebar.setSelection(titlebar)
    assert(views.review.visibility == 8, "Theme controls are part of configuration")
    views.primary_review.onClick()
    assert(#jobs == 1 and not views.project_theme_family.enabled and not views.project_titlebar.enabled)
    runJob()
    assert(reviewed.themeName == ProjectTheme.CREATE_CHIPS[family * 2 + titlebar + 1].value)
    assert(ProjectTheme.hasSystemActionBar(reviewed.themeName) == (titlebar == 1))
    assert(ProjectTheme.isDynamic(reviewed.themeName) == (family == 1))
    assert(ProjectTheme.isMaterialComponent(reviewed.themeName) == (family == 2))
    assert(ProjectTheme.isCompat(reviewed.themeName) == (family == 3))
    -- Android may deliver the initial/same-position callback after setup.
    views.project_theme_family.setSelection(family)
    views.project_titlebar.setSelection(titlebar)
    assert(views.review.visibility == 0, "Repeated selection callbacks must preserve the review")
    assert(views.configuration.visibility == 8 and title == "project_review")
    back()
    finishTapGuard()
    assert(not views.primary_create.enabled, "An old timer cannot enable the action after Back")
    assert(views.review.visibility == 8 and views.configuration.visibility == 0 and title == "create_project")
  end
end

views.project_appName.setText("Class")
assert(Validator.packageName(views.project_packageName.text), "automatic package names must avoid reserved segments")
views.project_appName.setText("_Demo")
assert(views.project_packageName.text == "com.neluaj.a_demo")
views.project_appName.setText("7Demo")
assert(views.project_packageName.text == "com.neluaj.a7demo")
views.project_appName.setText("My App")
assert(views.project_packageName.text == "com.neluaj.myapp")
views.project_packageName.setText("com.example.manual")
views.project_appName.setText("Edited App")
assert(views.project_packageName.text == "com.example.manual")
views.project_internet.setChecked(true)
views.project_open_after.setChecked(false)
views.module_time.setChecked(true)
assert(onOptionsItemSelected({ getItemId = function() return android.R.id.home end }))
assert(views.templates.visibility == 0 and not finished)
views.project_template_network_data.onClick()
assert(views.project_internet.checked and not views.project_internet.enabled)
back()
views.project_template_file_transfer.onClick()
assert(not views.project_internet.checked and not views.project_internet.enabled)
back()
views.project_template_form.onClick()
assert(views.configuration.visibility == 0 and views.templates.visibility == 8)
assert(views.project_internet.checked and views.project_internet.enabled)
assert(views.project_appName.text == "Edited App" and views.project_packageName.text == "com.example.manual")
assert(views.project_theme_family.getSelectedItemPosition() == 3 and views.project_titlebar.getSelectedItemPosition() == 1)
assert(not views.primary_review.enabled and views.project_theme_compatibility.text == "project_theme_incompatible")
assert(views.project_theme_compatibility.visibility == 0 and views.project_error.visibility == 8)
views.primary_review.onClick()
assert(#jobs == 0, "Incompatible themes cannot start a preview")
views.project_theme_family.setSelection(0)
assert(views.project_theme_compatibility.visibility == 8 and views.primary_review.enabled)
views.project_packageName.requestFocus()
views.configuration.scrollTo(0, 96)
local previousKeyboardHides = keyboardHides
views.primary_review.onClick()
assert(not views.primary_review.enabled and views.progress.visibility == 0)
assert(keyboardHides == previousKeyboardHides + 1)
configurationChanged(2) -- Rotation during preview keeps the draft and the pending review.
runJob()
assert(views.primary_review.visibility == 8 and views.primary_create.visibility == 0 and views.review.visibility == 0)
-- Deliver the preview between taps. Both a queued click on the old View and a
-- second tap at the same screen position must leave the write queue empty.
views.primary_review.onClick()
views.primary_create.onClick()
assert(#jobs == 0 and not views.primary_create.enabled)
finishTapGuard()
assert(views.primary_create.enabled and views.primary_create.text == "create_project")
assert(views.review_name.text == "Edited App" and views.review_package.text == "com.example.manual"
  and views.review_template.text == "template_form_title")
assert(views.review_path.text == "/Projects/Edited App")
assert(views.review_theme.text == "project_theme_family_m3 · project_titlebar_system")
assert(views.review_permissions.text == "INTERNET" and reviewed.modules[1] == "time")
assert(views.review_files.visibility == 8 and views.review_files_toggle.icon == "s_down")
views.review_files_toggle.onClick()
assert(views.review_files.visibility == 0 and views.review_files.text == "main.lua\nREADME.md")
assert(views.review_files_toggle.checked and views.review_files_toggle.icon == "s_up")
views.review_files_toggle.onClick()
assert(views.review_files.visibility == 8 and not views.review_files_toggle.checked)
back()
assert(views.review.visibility == 8 and views.primary_review.visibility == 0 and views.primary_create.visibility == 8)
assert(views.configuration.scrollY == 96 and focused == views.project_packageName)
assert(views.project_advanced.visibility == 0 and not views.project_open_after.checked)

for _, invalid in ipairs({ "invalid", "_com.example", "com._example", "com.7example" }) do
  views.project_packageName.setText(invalid)
  views.primary_review.onClick()
  runJob()
  assert(views.configuration.visibility == 0 and views.project_packageName.error == "project_package_invalid")
  assert(focused == views.project_packageName and views.configuration.scrollY == views.project_packageName.getTop())
end
views.project_packageName.setText("com.example.manual")
assert(not views.project_packageName.error)
previewFailure = { ok = false, phase = "target", config = { rootPath = "/Projects" },
  message = "project root is not a writable directory: /Projects" }
views.primary_review.onClick()
runJob()
assert(views.configuration.visibility == 0 and views.project_error.text == "project_root_not_writable")
assert(views.project_error_details.text == "project_path_label\n/Projects" and views.primary_review.enabled)
assert(not views.project_appName.error and not views.project_packageName.error)
previewFailure = nil
views.primary_review.onClick()
runJob()
finishTapGuard()
generateFailure = { ok = false, phase = "publish", message = "target appeared during generation",
  cleanupError = "temporary files remain", stagingPath = "/Projects/.stage" }
views.primary_create.onClick()
views.primary_create.onClick()
assert(not views.primary_create.enabled and views.status.text == "project_creating")
runJob()
assert(not finished and views.configuration.visibility == 0 and views.review.visibility == 8)
assert(views.project_appName.error == "project_exists" and focused == views.project_appName)
assert(views.project_error_details.text == "project_staging_path\n/Projects/.stage")
assert(views.project_appName.text == "Edited App" and views.project_packageName.text == "com.example.manual")
generateFailure = nil
views.project_appName.setText("edited")
views.project_open_after.setChecked(true)
views.primary_review.onClick()
configurationChanged(1)
runJob()
finishTapGuard()
views.primary_create.onClick()
configurationChanged(1) -- A configuration update without rotation preserves open-after.
runJob()
assert(finished and returned[1] == "open_project" and returned[2] == "/Projects/edited")
assert(toast == "create_success")

finished, returned, focused = false, nil, nil
launchCreator()
runJob()
views.project_template_form.onClick()
assert(views.project_open_after.checked)
views.primary_review.onClick()
runJob()
finishTapGuard()
local beforeRotation = writes
views.primary_create.onClick()
configurationChanged(2)
assert(#jobs == 1 and not finished and not views.primary_create.enabled)
runJob()
assert(writes == beforeRotation + 1 and finished)
assert(returned[1] == "project_created" and returned[2] == "/Projects/demo1")

finished, returned, focused = false, nil, nil
launchCreator("conversation")
runJob()
views.project_template_empty.onClick()
assert(views.project_open_after_label.text == "project_open_conversation_after")
views.primary_review.onClick()
runJob()
finishTapGuard()
assert(views.primary_create.text == "project_create_and_start_chat")
views.primary_create.onClick()
runJob()
assert(finished and returned[1] == "open_agent_new" and returned[2] == "/Projects/demo1")
print("ALL-PASS TestCreateProject")
