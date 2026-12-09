--- Native project home: IO-only scans, retained results, recycled searchable rows.
local M = {}
local File = luajava.bindClass("java.io.File")
local View = luajava.bindClass("android.view.View")
local GradientDrawable = luajava.bindClass("android.graphics.drawable.GradientDrawable")
local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local MaterialTextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local EditText = luajava.bindClass("androidx.appcompat.widget.AppCompatEditText")
local UI = require "mods.ui.Components"
local ImageView = luajava.bindClass("androidx.appcompat.widget.AppCompatImageView")
local RecyclerView = luajava.bindClass("androidx.recyclerview.widget.RecyclerView")
local LinearLayoutManager = luajava.bindClass("androidx.recyclerview.widget.LinearLayoutManager")
local LuaRecyclerAdapter = luajava.bindClass("com.androlua.adapter.LuaRecyclerAdapter")
local Dialog = luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")
local Snackbar = luajava.bindClass("com.google.android.material.snackbar.Snackbar")
local ActivityUtil = require "mods.utils.ActivityUtil"
local Data = require "mods.project.HomeProjects"
local Recent = require "mods.project.RecentProjects"
local Style = require "activities.home.HomeStyle"
local Rows = require "activities.home.HomeRows"
local S, colors = res.string, this.themeUtil
local built, adapter, job, directoryJob, directoryDialog, loadingReveal
local views, projects, adapterData = {}, {}, {}
local generation, directoryGeneration = 0, 0
local state, query, disposed = "loading", "", false
local onSurface, secondary
local rowUpdates, renderedRecent, renderedHistory
local recent, recentExpanded, recentFailed = {}, false, false
local hasLoaded = false
local projectFields = { "path", "name", "appName", "pkg", "icon", "mtime" }
local recentFields = { "path", "name", "appName" }

local function snack(message)
  if built and not disposed then Snackbar.make(built, tostring(message), Snackbar.LENGTH_LONG).show() end
end
local function permission()
  return this.checkStoragePermission()
end
local function requestPermission()
  if _G.__homeUi and _G.__homeUi.requestStoragePermission then
    _G.__homeUi.requestStoragePermission()
  else
    this.requestStoragePermission()
  end
end
local function alive(token)
  return not disposed and generation == token and not activity.isFinishing() and not activity.isDestroyed()
end
local function openProject(path)
  if not permission() then requestPermission() return false end
  if not File(path).isDirectory() then snack(S.home_invalid_project) return false end
  local ok, opened = pcall(ActivityUtil.open, "editor", path)
  if not ok or opened == false then snack(S.home_open_failed) return false end
  pcall(function() xTask(function() return Recent.record(path) end, nil, "io") end)
  return true
end

local function isSearching() return query:find("%S") ~= nil end

local function renderStatus()
  local search = isSearching()
  local permitted = state ~= "permission"
  local coldRead = state == "loading" and not hasLoaded
  local text
  if not permitted then text = S.need_manage_permission
  elseif state == "error" then text = hasLoaded and S.home_scan_failed or S.home_projects_unreadable
  elseif state == "root_not_directory" then text = S.home_root_not_directory
  elseif state == "rename_pending" then text = S.home_rename_pending
  elseif not coldRead and #adapterData == 0 then text = search and S.home_no_search_results or S.home_no_projects end

  local historyMessage
  if permitted and not search and recentFailed then
    historyMessage = #recent > 0 and S.home_recent_read_failed_retained or S.home_recent_read_failed
  end
  views.status.setText(text or "")
  views.status.setVisibility(text and 0 or 8)
  views.historyStatus.setText(historyMessage or "")
  views.historyStatus.setVisibility(historyMessage and 0 or 8)
  views.statusBlock.setVisibility((text or historyMessage) and 0 or 8)
  local recovery = historyMessage or not permitted or state == "error" or state == "root_not_directory" or state == "rename_pending"
  views.retry.setVisibility(recovery and 0 or 8)
  views.retry.setText(not permitted and S.home_grant_storage or S.home_retry)
  views.retry.setEnabled(state ~= "loading")
  views.clear.setVisibility(query == "" and 8 or 0)
  views.recentBlock.setVisibility(permitted and not search and #recent > 0 and 0 or 8)
  local showLoading = views.loadingRows.getVisibility() == 0
  views.allProjects.setVisibility(permitted and (showLoading or not search and #adapterData > 0) and 0 or 8)
  views.allProjects.setContentDescription(showLoading and S.home_loading or nil)
  local count = search and hasLoaded and permitted
  views.resultCount.setVisibility(count and 0 or 8)
  views.resultCount.setText(count and S.home_project_results:format(#adapterData) or "")
  if state ~= "loading" and _G.__homeUi and _G.__homeUi.pageContentReady then
    _G.__homeUi.pageContentReady("projects")
  end
end

local function clearLoading()
  if loadingReveal then
    views.loadingRows.removeCallbacks(loadingReveal)
    loadingReveal = nil
  end
  if views.loadingRows then views.loadingRows.setVisibility(8) end
end

local function showLoadingIfSlow(token)
  local reveal = luajava.createProxy("java.lang.Runnable", { run = function()
    if not alive(token) or state ~= "loading" or hasLoaded then return end
    loadingReveal = nil
    views.loadingRows.setVisibility(0)
    renderStatus()
  end })
  if views.loadingRows.postDelayed(reveal, 180) then loadingReveal = reveal end
end

local function showProjectMenu(project)
  if not permission() then requestPermission() return end
  if not File(project.path).isDirectory() then snack(S.home_invalid_project) return end
  require("mods.project.ProjectMenu").show(project.path, project.name, {
    snack = snack,
    open = openProject,
    refresh = function() M.refresh() end,
    renameFailed = function(detail)
      -- Rejected requests (live editor/name conflict) did not start a migration.
      -- ProjectMenu already presents their specific failure message.
      if not detail or not detail.retryable then return end
      if not disposed then
        state = "rename_pending"
        renderStatus()
      end
    end,
  })
end

local function projectActions(project)
  local open = function() openProject(project.path) end
  local menu = function() showProjectMenu(project) end
  return open, menu, function() menu() return true end
end

local function rowData(project)
  local title = project.appName or project.name
  local packageName = project.pkg or ""
  local metadata = packageName
  if project.name ~= title then
    metadata = project.name .. (packageName ~= "" and (" · " .. packageName) or "")
  end
  local open, menu, longClick = projectActions(project)
  return {
    title = title,
    metadata = { text = metadata, visibility = metadata == "" and 8 or 0 },
    icon = project.icon or res.drawable("android_studio", secondary),
    projectRow = {
      contentDescription = title .. "\n" .. project.path,
      onClick = open,
      onLongClick = longClick,
    },
    projectMore = { onClick = menu },
  }
end

local function renderList()
  rowUpdates.submit(state == "permission" and {} or Data.filter(projects, query))
  renderStatus()
end

local function projectMore(id, onClick)
  return { ImageView, id = id, styleAttr = "?attr/actionOverflowButtonStyle", iconTint = secondary,
    layout_width = "48dp", layout_height = "48dp", clickable = true, focusable = true,
    contentDescription = S.more, tooltipText = S.more, onClick = onClick }
end

local function renderHistoryRows()
  views.recentToggle.setChecked(recentExpanded)
  views.recentToggle.setIcon(res.drawable(recentExpanded and "s_up" or "s_down"))
  views.recentRow.setVisibility(recentExpanded and 0 or 8)
  if not recentExpanded or renderedHistory == renderedRecent then return end
  renderedHistory = renderedRecent
  views.recentRow.removeAllViews()
  local historyColor = colors.getColorSurfaceContainerLow()
  for i = 2, #recent do
    local project = recent[i]
    local title = project.appName or project.name
    local open, menu, longClick = projectActions(project)
    local row = Style.card {
      CardBackgroundColor = historyColor, minHeight = "48dp", layout_marginTop = "8dp",
      focusable = true, clickable = true, longClickable = true, contentDescription = title .. "\n" .. project.path,
      onClick = open, onLongClick = longClick,
      { LinearLayout, orientation = "horizontal", gravity = "center_vertical", layout_gravity = "center_vertical",
        layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "4dp",
        { MaterialTextView, text = title, textSize = "14sp", textColor = onSurface, layout_marginEnd = "8dp",
          layout_width = "0dp", layout_weight = 1, layout_height = "wrap", maxLines = 2, ellipsize = "end" },
        projectMore(nil, menu),
      },
    }
    views.recentRow.addView(loadlayout(row, {}, LinearLayout.LayoutParams))
  end
end

local function renderRecent()
  local equal = renderedRecent and #renderedRecent == #recent
  if equal then
    for i, project in ipairs(recent) do
      if not Rows.same(renderedRecent[i], project, recentFields) then equal = false break end
    end
  end
  if equal then return end
  renderedRecent = recent
  local project = recent[1]
  if project then
    local title = project.appName or project.name
    local open, menu, longClick = projectActions(project)
    views.continueName.setText(title)
    views.continueProject.setContentDescription(S.home_continue_project .. "\n" .. title)
    views.continueProject.onClick = open
    views.continueProject.onLongClick = longClick
    views.continueMore.onClick = menu
  end
  views.recentToggle.setVisibility(#recent > 1 and 0 or 8)
  renderHistoryRows()
end
function M.refresh()
  if not built or disposed then return end
  generation = generation + 1
  local token = generation
  clearLoading()
  if job then pcall(function() job.cancel() end) job = nil end
  if not permission() then state = "permission" renderList() return end
  local restoringAccess = state == "permission"
  state = "loading"
  if restoringAccess then renderList() else renderStatus() end
  if not hasLoaded then showLoadingIfSlow(token) end
  local root = tostring(Bean.Path.app_root_pro_dir)
  local ok, launched = pcall(function()
    return xTask(function() return Data.scan(root) end, function(result)
      if not alive(token) or root ~= tostring(Bean.Path.app_root_pro_dir) then return end
      job = nil
      clearLoading()
      if not permission() then state = "permission" renderList() return end
      result = type(result) == "table" and result or { status = "error" }
      state = result.status
      -- Never turn a failed refresh into a successful empty dataset.
      if result.projects then
        projects, hasLoaded = result.projects, true
        recentFailed = result.recentError ~= nil
        if result.recent then
          recent = result.recent
          renderRecent()
        end
        renderList()
      else renderStatus() end
    end, "io")
  end)
  if ok then job = launched else clearLoading() state = "error" renderStatus() end
end
local function openDirectoryDialog()
  if not permission() then requestPermission() return end
  local binding = {}
  -- Match the existing file/package dialogs: padded container + outlined field.
  local content = loadlayout({ LinearLayout, orientation = "vertical",
    layout_width = "match", layout_height = "wrap",
    paddingLeft = "20dp", paddingRight = "20dp", paddingTop = "12dp", paddingBottom = "4dp",
    focusable = true, focusableInTouchMode = true,
    UI.textField { id = "directoryInput", hint = S.home_directory_path,
      text = tostring(Bean.Path.app_root_pro_dir) },
  }, binding)
  local input = binding.directoryInput
  local dialog = Dialog(activity).setTitle(S.home_open_directory).setView(content)
    .setPositiveButton(S.open, nil).setNegativeButton(android.R.string.cancel, nil).create()
  dialog.setOnShowListener(function()
    local button = dialog.getButton(-1)
    button.onClick = function()
      directoryGeneration = directoryGeneration + 1
      local token, text = directoryGeneration, tostring(input.getText())
      input.setError(nil)
      if directoryJob then pcall(function() directoryJob.cancel() end) end
      button.setEnabled(false)
      directoryJob = xTask(function() return Data.chooseDirectory(text) end, function(path)
        if disposed or token ~= directoryGeneration or not dialog.isShowing() then return end
        directoryJob = nil
        button.setEnabled(true)
        if not path then input.setError(S.home_invalid_directory) return end
        if openProject(path) then dialog.dismiss() end
      end, "io")
    end
  end)
  directoryDialog = dialog
  dialog.show()
end
local function retryPendingRename()
  -- Recovery is deliberately explicit and synchronous: gate + backend cannot be
  -- separated by an IO job during which a new editor could acquire the old paths.
  local dialog = Dialog(activity).setTitle(S.rename).setMessage(S.home_rename_recovery_confirm)
    .setPositiveButton(S.home_retry, function()
      if disposed then return end
      local menu = require "mods.project.ProjectMenu"
      local called, complete, detail = pcall(menu.resumePendingRename)
      if not called or complete ~= true then
        if called and detail and detail.error == "project_in_use" then
          snack(S.project_rename_close_editor)
          return
        end
        state = "rename_pending"
        renderList()
        snack(S.home_rename_pending)
        return
      end
      M.refresh() -- one read-only refresh, never a recovery/refresh loop
    end).setNegativeButton(android.R.string.cancel, nil).create()
  directoryDialog = dialog
  dialog.show()
end
function M.pause()
  generation, directoryGeneration = generation + 1, directoryGeneration + 1
  clearLoading()
  if job then pcall(function() job.cancel() end) job = nil end
  if directoryJob then pcall(function() directoryJob.cancel() end) directoryJob = nil end
  if directoryDialog then pcall(function() directoryDialog.dismiss() end) directoryDialog = nil end
end
function M.dispose()
  M.pause()
  disposed = true
  built, adapter, views, adapterData = nil, nil, {}, {}
  rowUpdates, renderedRecent, renderedHistory = nil, nil, nil
end
M.onDispose = M.dispose

local function loadingRows()
  local tint = colors.getColorSurfaceVariant()
  local function block(width, height, radius, top)
    local shape = GradientDrawable()
    shape.setColor(tint)
    shape.setCornerRadius(this.dpToPx(radius))
    return { View, layout_width = width, layout_height = height, layout_marginTop = top, background = shape }
  end
  local panel = { LinearLayout, id = "loadingRows", orientation = "vertical",
    layout_width = "match", layout_height = "wrap", visibility = 8, importantForAccessibility = 4 }
  for _ = 1, 2 do
    panel[#panel + 1] = Style.card { layout_marginBottom = "12dp",
      { LinearLayout, orientation = "horizontal", gravity = "center_vertical", minHeight = "80dp",
        layout_width = "match", layout_height = "wrap", paddingStart = "16dp",
        block("44dp", "44dp", 12),
        { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
          layout_height = "wrap", layout_marginStart = "16dp",
          block("112dp", "12dp", 6), block("84dp", "8dp", 4, "6dp"),
        },
      },
    }
  end
  return panel
end

function M.build()
  if built then return built end
  disposed = false
  onSurface, secondary = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local create = Style.action("btnNew", S.home_create_project)
  local folder = Style.action("openDirectory", S.home_open_directory, "quiet")
  local clear = UI.iconButton { id = "clear", icon = res.drawable("close"), description = S.clear,
    props = { iconTint = secondary, visibility = 8 },
  }
  local allProjects = Style.section(S.home_all_projects)
  allProjects.id = "allProjects"
  allProjects.accessibilityLiveRegion = 1
  built = loadlayout(Style.listPage({ LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    backgroundColor = colors.getColorSurface(), paddingLeft = "20dp", paddingRight = "20dp",
    Style.header(S.home_tab_projects, create),
    Style.card {
      { LinearLayout, orientation = "horizontal", gravity = "center_vertical",
        layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "4dp",
        { ImageView, src = res.drawable("search", secondary), layout_width = "20dp", layout_height = "20dp",
          importantForAccessibility = 2 },
        { EditText, id = "search", hint = S.home_search_projects, contentDescription = S.home_search_projects,
          textSize = "14sp", singleLine = true, textColor = onSurface, hintTextColor = secondary,
          backgroundColor = 0, paddingStart = "12dp", paddingEnd = "8dp", minHeight = "56dp",
          layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
        clear,
      },
    },
    folder,
    { MaterialTextView, id = "resultCount", textSize = "14sp", textStyle = "bold", textColor = secondary,
      accessibilityLiveRegion = 1, layout_width = "match", layout_height = "wrap", paddingBottom = "8dp", visibility = 8 },
    { LinearLayout, orientation = "vertical", id = "recentBlock", visibility = 8,
      layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp",
      Style.card { id = "continueProject", minHeight = "64dp", clickable = true, focusable = true, longClickable = true,
        { LinearLayout, orientation = "horizontal", gravity = "center_vertical", layout_width = "match", layout_height = "wrap",
          paddingStart = "16dp", paddingEnd = "4dp", paddingTop = "8dp", paddingBottom = "8dp",
          { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
            { MaterialTextView, text = S.home_continue_project, textSize = "14sp", textColor = colors.getColorPrimary(),
              layout_width = "match", layout_height = "wrap" },
            { MaterialTextView, id = "continueName", textSize = "16sp", textStyle = "bold", textColor = onSurface,
              layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end" },
          },
          projectMore("continueMore"),
        },
      },
      UI.button { id = "recentToggle", text = S.home_recent_projects, variant = "text", props = { checkable = true } },
      { LinearLayout, id = "recentRow", orientation = "vertical", layout_width = "match", layout_height = "wrap", visibility = 8 },
    },
    { LinearLayout, id = "statusBlock", orientation = "vertical", layout_width = "match", layout_height = "wrap",
      visibility = 8,
      { MaterialTextView, id = "status", textSize = "14sp", textColor = secondary,
        accessibilityLiveRegion = 1, layout_width = "match", layout_height = "wrap", paddingTop = "8dp", paddingBottom = "8dp" },
      { MaterialTextView, id = "historyStatus", textSize = "14sp", textColor = secondary,
        accessibilityLiveRegion = 1, layout_width = "match", layout_height = "wrap", paddingTop = "8dp", paddingBottom = "8dp" },
      Style.action("retry", S.home_retry, "tonal"),
    },
    allProjects,
    loadingRows(),
  }, { RecyclerView, id = "projectList", layout_width = "match",
      clipToPadding = false, paddingBottom = "24dp" }), views)
  views.pageHeader.setId(0x00d0f002)
  local rowLayout = Style.card { id = "projectRow", minHeight = "80dp", layout_marginBottom = "12dp",
    clickable = true, focusable = true, longClickable = true,
    { LinearLayout, orientation = "horizontal", gravity = "center_vertical", layout_gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "4dp",
      paddingTop = "16dp", paddingBottom = "16dp",
      { ImageView, id = "icon", layout_width = "44dp", layout_height = "44dp", scaleType = "fitCenter", importantForAccessibility = 2 },
      { LinearLayout, orientation = "vertical", layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
        layout_marginStart = "16dp", layout_marginEnd = "8dp",
        { MaterialTextView, id = "title", textSize = "16sp", textStyle = "bold", textColor = onSurface,
          maxLines = 2, ellipsize = "end" },
        { MaterialTextView, id = "metadata", textSize = "12sp", textColor = secondary, maxLines = 2,
          ellipsize = "end", layout_marginTop = "4dp" },
      },
      projectMore("projectMore"),
    },
  }
  adapter = LuaRecyclerAdapter(activity, adapterData, rowLayout)
  rowUpdates = Rows.new(adapterData, adapter, function(row) return row.path end,
    function(a, b) return Rows.same(a, b, projectFields) end, rowData)
  views.projectList.setLayoutManager(LinearLayoutManager(activity))
  views.projectList.setAdapter(adapter) -- existing adapter's Coil loader decodes/caches icons off-thread
  -- loadlayout's generated IDs vary across Activity instances. This ID is deliberately
  -- outside the shell's per-page scroller range and lets Android restore text/selection.
  views.search.setId(0x00d0f001)
  views.search.setSaveEnabled(true)
  views.search.setFreezesText(true)
  views.search.addTextChangedListener(luajava.bindClass("android.text.TextWatcher")({
    beforeTextChanged = function() end, onTextChanged = function() end,
    afterTextChanged = function(text) query = tostring(text or "") renderList() end,
  }))
  views.clear.onClick = function() views.search.setText("") end
  views.recentToggle.onClick = function()
    recentExpanded = not recentExpanded
    renderHistoryRows()
  end
  views.retry.onClick = function()
    if not permission() then requestPermission()
    elseif state == "rename_pending" then retryPendingRename()
    else M.refresh() end
  end
  views.openDirectory.onClick = openDirectoryDialog
  views.btnNew.onClick = function()
    if not permission() then requestPermission() return end
    require("activities.main.CreateProject").show({ snack = snack })
  end
  state = permission() and "loading" or "permission"
  renderRecent()
  if query ~= "" then views.search.setText(query) else renderList() end
  -- Shell owns refresh scheduling, including the initial visible-page scan.
  return built
end
return M
