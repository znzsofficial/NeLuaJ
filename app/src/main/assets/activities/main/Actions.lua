--- 主界面菜单 / 功能栏动作
import "java.io.File"
import "android.content.Intent"
import "android.content.ComponentName"
import "androidx.appcompat.widget.PopupMenu"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"

import "mods.utils.EditorUtil"
import "mods.utils.ActivityUtil"

local RunLauncher = require "mods.project.RunLauncher"
local ProjectContext = require "mods.project.ProjectContext"
local LayoutDraftStore = require "activities.layouthelper.LayoutDraftStore"
local Session = require "mods.editor.EditorSession"
local RunKeyConfig = require "mods.utils.RunKeyConfig"

local VISIBLE = 0
local GONE = 8

local Actions = {}

local BUILDER_PACKAGE = "com.nekolaska.Builder"
local BUILDER_ACTIVITY = "com.nekolaska.MainActivity"
local BUILDER_OPEN_PROJECT = "com.nekolaska.Builder.action.OPEN_PROJECT"
local BUILDER_PROJECT_PATH = "com.nekolaska.Builder.extra.PROJECT_PATH"
local layoutLaunch, pendingLayoutRefresh
local reloadPublishedLayout

local function snack(msg)
  MainActivity.Public.snack(msg)
end

local function showCompileResult(title, message)
  MaterialAlertDialogBuilder(activity)
    .setTitle(title)
    .setMessage(message)
    .setPositiveButton(android.R.string.ok, nil)
    .show()
end

local function requireOpenFile()
  local EditorUtil = package.loaded["mods.utils.EditorUtil"]
  local shown = EditorUtil and EditorUtil.currentFile and EditorUtil.currentFile() or ""
  if shown == "" then
    snack(res.string.no_file)
    return false
  end
  return true
end

function Actions.snack(msg)
  snack(msg)
end

function Actions.openLogs()
  ActivityUtil.showLog(activity, snack)
end

function Actions.requireOpenFile()
  return requireOpenFile()
end

local function savedForUse()
  if EditorUtil.currentFile() == "" then return true end
  local ok, saved = pcall(EditorUtil.save)
  if ok and (saved == true or saved == "same") then return true end
  snack(res.string.save_fail)
  return false
end

local function editorProjectRoot()
  local editorRoot = ProjectContext.projectKeyOf(EditorUtil.currentFile())
  if editorRoot and File(editorRoot).isDirectory() then return editorRoot end
  local browserRoot = ProjectContext.snapshot().projectRoot
  if browserRoot and File(browserRoot).isDirectory() then return browserRoot end
end

function Actions.saveCurrentFile()
  if not requireOpenFile() then return end
  switch EditorUtil.save()
   case "same"
    snack(res.string.save_same)
   case true
    snack(res.string.save_success)
   default
    snack(res.string.save_fail)
  end
end

function Actions.restoreExternalDraftCurrentFile()
  if not requireOpenFile() then return end
  local path = EditorUtil.currentFile()
  local called, drafts = pcall(EditorUtil.listExternalDrafts, path)
  if not called then snack(tostring(drafts)); return end
  if not drafts or #drafts == 0 then snack(res.string.ai_draft_empty); return end
  local labels = {}
  for index, draft in ipairs(drafts) do
    labels[index] = tostring(draft.createdAt or draft.id) .. " · " .. tostring(draft.path or path)
  end
  MaterialAlertDialogBuilder(activity)
    .setTitle(res.string.ai_restore_draft)
    .setItems(labels, function(_, which)
      if EditorUtil.currentFile() ~= path then return end
      local ok, restored, err = pcall(EditorUtil.restoreExternalDraft, drafts[which + 1].id)
      if ok and restored then snack(res.string.ai_draft_restored)
      else snack(tostring(ok and err or restored)) end
    end)
    .setNegativeButton(android.R.string.cancel, nil)
    .show()
end

function Actions.backupCurrentProject()
  if not requireOpenFile() then return end
  if Bean.Project.this_project == "" then
    snack(res.string.noProject)
    return
  end
  local projectDir = Bean.Path.app_root_pro_dir .. "/" .. Bean.Project.this_project
  local reader = require "mods.project.InitReader"
  local name = reader.readField(projectDir, "app_name") or Bean.Project.this_project
  local zipName = name:gsub("[/\\]", "_") .. "-" .. os.date("%Y-%m-%d-%H-%M-%S") .. ".zip"
  LuaFileUtil.compress(projectDir, Bean.Path.app_root_dir .. "/Backup", zipName)
  snack(res.string.backup .. ": " .. zipName)
end

--- 复制 vConsole.lua 到工程根，并将 require 行放入剪贴板（不改 main.lua）
function Actions.injectVConsole()
  if Bean.Project.this_project == "" then
    snack(res.string.noProject)
    return
  end
  local projectDir = Bean.Path.app_root_pro_dir .. "/" .. Bean.Project.this_project
  local dest = projectDir .. "/vConsole.lua"
  -- vConsole.lua 在脚本根；编辑器环境的 getLuaDir 锚在 activities/main 子目录
  local src = ActivityUtil.assetsRoot() .. "/vConsole.lua"
  if not src or src == "" or not File(src).isFile() then
    snack(res.string.vconsole_inject_no_src)
    return
  end

  LuaFileUtil.copyFile(src, dest)
  if not File(dest).isFile() then
    snack(res.string.vconsole_inject_copy_fail)
    return
  end

  local requireLine = 'require "vConsole"'
  local ClipData = luajava.bindClass "android.content.ClipData"
  local Context = luajava.bindClass "android.content.Context"
  local cm = activity.getSystemService(Context.CLIPBOARD_SERVICE)
  cm.setPrimaryClip(ClipData.newPlainText("vConsole", requireLine))
  MainActivity.RecyclerView.update()

  snack(res.string.vconsole_inject_ok)
end

function Actions.formatCode()
  if not requireOpenFile() then return end
  EditorUtil.adapter().format(function() snack(res.string.editor_format_skipped) end)
end

--- 切换当前编辑器支持的块注释
function Actions.toggleBlockComment()
  if not requireOpenFile() then return end
  if EditorUtil.toggleBlockComment(mLuaEditor) == false and mLuaEditor.caretOffset then
    snack(res.string.not_supported)
  end
end

function Actions.undo()
  if not requireOpenFile() then return end
  EditorUtil.adapter().undo()
end

function Actions.redo()
  if not requireOpenFile() then return end
  EditorUtil.adapter().redo()
end

local function isNeLua()
  local file = EditorUtil.currentFile() or ""
  return EditorUtil.bufferText and file:match("%.lua$") and luajava.bindClass("com.nekolaska.language.NeLuaSource").enabled(EditorUtil.bufferText())
end

function Actions.checkError()
  if not requireOpenFile() then return end
  EditorUtil.adapter().checkSyntax(function(checked, message, items, jump)
    if not checked then return snack(res.string.editor_syntax_unavailable) end
    if not items or #items == 0 then return print(message or res.string.no_error) end
    local labels = {}
    for i, item in ipairs(items) do labels[i] = item.label end
    local dialog = MaterialAlertDialogBuilder(activity)
      .setTitle(res.string.check_error .. " (" .. #items .. ")")
      .setItems(labels, function(_, which)
        if not jump(which + 1) then snack(res.string.local_stale) end
      end)
      .setNegativeButton(android.R.string.cancel, nil)
    if message then
      dialog.setNeutralButton(EditorUtil.currentFile():match("%.json$") and "JSON" or (isNeLua() and "NeLua" or "LuaJ++"), function()
        showCompileResult(res.string.check_error, message)
      end)
    end
    dialog.show()
  end)
end

local modernJobs
local function jobs()
  if not modernJobs then
    modernJobs = luajava.newInstance("com.nekolaska.editor.NeLuaEditorTasks", activity)
  end
  return modernJobs
end

local function consumer(fn)
  return luajava.createProxy("java.util.function.Consumer", { accept = fn })
end

-- The experimental dialect only previews a copy. Never send its source to dumpFile.
local function previewNeLua()
  local editor = EditorUtil.adapter()
  local snapshot = editor.snapshot()
  local original = snapshot.text
  jobs().preview(original, consumer(function(result)
    if not editor.isCurrent(snapshot) then return snack(res.string.local_stale) end
    if not result or not result.code then
      return showCompileResult("NeLua", result and result.error or res.string.editor_syntax_unavailable)
    end
    local code = tostring(result.code)
    local dialog = MaterialAlertDialogBuilder(activity)
      .setTitle(res.string.nelua_preview)
      .setMessage(code)
      .setNegativeButton(android.R.string.cancel, nil)
      .setPositiveButton(res.string.copy, function()
        local ClipData = luajava.bindClass "android.content.ClipData"
        activity.getSystemService(this.CLIPBOARD_SERVICE).setPrimaryClip(ClipData.newPlainText("Lua", code))
      end)
    local path = EditorUtil.currentFile()
    local root = ProjectContext.projectKeyOf(path)
    if root then
      dialog.setNeutralButton(res.string.nelua_project, function()
        if not editor.isCurrent(snapshot) then return snack(res.string.local_stale) end
        jobs().check(root, path, original, consumer(function(report)
          if not editor.isCurrent(snapshot) or ProjectContext.projectKeyOf(path) ~= root then
            return snack(res.string.local_stale)
          end
          showCompileResult(res.string.nelua_project, report or res.string.editor_syntax_unavailable)
        end))
      end)
    end
    dialog.show()
  end))
end

function Actions.compileCurrentFile()
  if not requireOpenFile() then return end
  if isNeLua() then return previewNeLua() end
  local path = EditorUtil.currentFile()
  local saved = EditorUtil.save()
  if saved ~= true and saved ~= "same" then
    showCompileResult(res.string.compile_failed, res.string.compile_save_failed)
    return
  end

  local output = path .. "c"
  local called, result = pcall(function() return this.dumpFile(path, output) end)
  if called and result and result.ok then
    MainActivity.RecyclerView.update()
    showCompileResult(res.string.compile_success, res.string.compile_output:format(output))
    return
  end

  local message = called and result and tostring(result.error or "") or ""
  if message == "" then message = res.string.compile_failed end
  local line = called and result and tonumber(result.line)
  if line and line > 0 then
    pcall(function() mLuaEditor.gotoLine(line) end)
    message = res.string.compile_error_line:format(line, message)
  end
  showCompileResult(res.string.compile_failed, message)
end

local definitions
local function navigateDefinition(action, filter)
  if not requireOpenFile() then return end
  if not definitions then
    local native = luajava.bindClass('com.nekolaska.editor.LuaDefinitions')
    local refs = luajava.bindClass('com.nekolaska.editor.LuaReferences')
    local outline = luajava.bindClass('com.nekolaska.editor.LuaOutline')
    local members = luajava.bindClass('com.nekolaska.editor.LuaMembers')
    definitions = require('mods.editor.DefinitionNavigation').new {
      editor = EditorUtil.adapter, current = EditorUtil.currentFile,
      root = ProjectContext.projectKeyOf, load = EditorUtil.load,
      message = function(key) snack(res.string[key]) end,
      valid = function(root, path) return native.inProject(root, path) end,
      locate = function(root, path, text, offset) return native.locate(root, path, text, offset) end,
      references = function(root, path, text, offset) return refs.search(root, path, text, offset) end,
      confirm = function(list, target, root, path) return refs.confirm(root, path, list, target) end,
      diagnose = function(root, path, text) return members.diagnose(root, path, text) end,
      validIssue = function(root, path, hit) return members.valid(root, path, hit) end,
      issueTitle = res.string.compile_error_line,
      issueMessage = res.string.module_call_missing_detail,
      outline = function(text, filter) return outline.list(text, filter) end,
      showOutline = function(list, select)
        local labels = {}
        for i, item in ipairs(list) do labels[i] = item.label end
        MaterialAlertDialogBuilder(activity)
          .setTitle(res.string.file_outline .. " (" .. #list .. (list.partial and "+)" or ")"))
          .setItems(labels, function(_, which) select(which + 1) end)
          .setNegativeButton(android.R.string.cancel, nil)
          .show()
      end,
      show = function(list, select, checks)
        local labels, title = {}
        if checks then
          title = list.partial and res.string.module_calls_missing_partial or res.string.module_calls_missing
          for i, hit in ipairs(list) do
            labels[i] = hit.line .. ':' .. hit.column .. '  ' .. hit.relative .. ' · ' .. hit.symbol .. '()'
          end
        else
          local roles = {D = res.string.ref_declare, R = res.string.ref_read,
            W = res.string.ref_write, ["R/W"] = res.string.ref_read_write}
          for i, hit in ipairs(list) do
            local detail = roles[hit.role] or ""
            if hit.type then detail = detail .. " · " .. hit.type end
            if hit.source then detail = detail .. " ← " .. hit.source end
            labels[i] = hit.role and (detail .. "  " .. hit.label) or hit.label
          end
          title = (list.partial and res.string.references_partial or res.string.find_references) .. ' · ' .. list.symbol
        end
        MaterialAlertDialogBuilder(activity)
          .setTitle(title .. ' (' .. #list .. ')')
          .setItems(labels, function(_, which) select(which + 1) end)
          .setNegativeButton(android.R.string.cancel, nil)
          .show()
      end,
      run = function(work, done) xTask(work, done, 'io') end,
    }
  end
  if action == 'outline' then definitions.outline(filter)
  elseif action == 'references' then definitions.references()
  elseif action == 'diagnose' then definitions.diagnose()
  else definitions.jump(action == 'back') end
end

-- A card may only start a preview. The adapter rechecks the entire buffer
-- and its revision at confirmation and performs one native undoable replace.
function Actions.renameLocal(binding, original, caret, name)
  local pane = mLuaEditor
  local function current()
    return pane == mLuaEditor and Session.isBinding(binding)
      and Session.observeText(EditorUtil.bufferText()) == binding.bufferRevision
  end
  local ids = {}
  local form = loadlayout(res.layout.dialog_fileinput, ids)
  ids.file_name.setHint(res.string.local_name_hint)
  ids.file_name.setText(name)
  local native = luajava.bindClass('com.nekolaska.editor.LuaLocalEdits')
  MaterialAlertDialogBuilder(activity)
    .setTitle(res.string.rename)
    .setView(form)
    .setNegativeButton(android.R.string.cancel, nil)
    .setPositiveButton(res.string.local_preview, function()
      local nextName = tostring(ids.file_name.text)
      if nextName == name then return end
      if not current() then return snack(res.string.local_stale) end
      xTask(function() return native.preview(original, caret, nextName) end, function(plan)
        if not current() then return snack(res.string.local_stale) end
        if not plan then return snack(res.string.local_unsafe) end
        MaterialAlertDialogBuilder(activity)
          .setTitle(name .. " → " .. nextName)
          .setMessage(res.string.local_changes:format(plan.count, plan.lines))
          .setNegativeButton(android.R.string.cancel, nil)
          .setPositiveButton(res.string.rename, function()
            if not current() or not pane.isEditable() or not EditorUtil.replaceBufferRange(binding,
                original, plan.start, plan.length, plan.replacement, plan.caret) then
              snack(res.string.local_stale)
            end
          end)
          .show()
      end, 'io')
    end)
    .show()
end

function Actions.showOutline(filter)
  Actions.hideSearchBar(function() navigateDefinition('outline', filter) end)
end
function Actions.goToDefinition() navigateDefinition('definition') end
function Actions.findReferences() navigateDefinition('references') end
function Actions.checkModuleCalls() navigateDefinition('diagnose') end
function Actions.goBackToSource() navigateDefinition('back') end
function Actions.clearModuleDiagnostics()
  if definitions then definitions.clearDiagnostics() end
end
function Actions.clearDefinitionHistory()
  if definitions then definitions.dispose() end
end

function Actions.showSearchBar()
  if not requireOpenFile() then return end
  editorFunctionRow.setVisibility(GONE)
  mSearch.setVisibility(VISIBLE)
  require("mods.functions.SearchCode").refresh()
  pcall(function()
    mSearchEdit.requestFocus()
    local imm = activity.getSystemService(activity.INPUT_METHOD_SERVICE)
    if imm then imm.showSoftInput(mSearchEdit, 0) end
  end)
end

function Actions.hideSearchBar(onEnd)
  pcall(function()
    local imm = activity.getSystemService(activity.INPUT_METHOD_SERVICE)
    if imm then imm.hideSoftInputFromWindow(mSearchEdit.getWindowToken(), 0) end
  end)
  mSearch.setVisibility(GONE)
  editorFunctionRow.setVisibility(VISIBLE)
  require("mods.functions.SearchCode").clear()
  if onEnd then onEnd() end
end

function Actions.openApi()
  ActivityUtil.open("api")
end

function Actions.openHelp()
  ActivityUtil.open("help")
end

function Actions.openResource()
  ActivityUtil.open("resource")
end

function Actions.openMedia()
  ActivityUtil.open("media")
end

function Actions.openJavaAnalysis()
  if not requireOpenFile() then return end
  if not savedForUse() then return end
  ActivityUtil.open("fix", EditorUtil.currentFile())
end

function Actions.openBuild()
  local scope = ProjectContext.snapshot()
  local path = EditorUtil.currentFile()
  local projectDir
  if path ~= "" then
    projectDir = ProjectContext.projectKeyOf(path)
    if not projectDir then
      snack(res.string.editor_build_outside_projects)
      return
    end
  else
    projectDir = scope.projectRoot
  end
  if not projectDir then
    local outside = scope.directory ~= "" and scope.directory ~= scope.projectsRoot
    snack(outside and res.string.editor_build_outside_projects or res.string.noProject)
    return
  end

  local project = File(projectDir)
  if not project.isDirectory() then
    snack(res.string.noProject)
    return
  end
  local canonical, projectPath = pcall(function()
    local root = File(scope.projectsRoot).getCanonicalFile()
    local target = project.getCanonicalFile()
    if tostring(target.getParent()) == tostring(root.getPath()) then return tostring(target.getPath()) end
  end)
  if not canonical or not projectPath then
    snack(res.string.editor_build_outside_projects)
    return
  end
  if not File(projectPath .. "/init.lua").isFile() then
    snack(res.string.project_no_init)
    return
  end
  if not savedForUse() then return end

  local intent = Intent()
  intent.setComponent(ComponentName(BUILDER_PACKAGE, BUILDER_ACTIVITY))
  intent.setAction(BUILDER_OPEN_PROJECT)
  intent.putExtra(BUILDER_PROJECT_PATH, projectPath)
  intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
  intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

  local launched = pcall(function() this.startActivity(intent) end)
  if not launched then
    snack(res.string.no_builder)
  end
end

function Actions.createProject()
  MainActivity.Public.createProject()
end

function Actions.openProjectSettings(projectDir)
  local dir = projectDir
  if type(dir) ~= "string" or dir == "" then
    if Bean.Project.this_project == "" then
      snack(res.string.noProject)
      return
    end
    dir = Bean.Path.app_root_pro_dir .. "/" .. Bean.Project.this_project
  end
  if not File(dir).isDirectory() then
    snack(res.string.noProject)
    return
  end
  local current = EditorUtil.currentFile()
  if current:match("/init%.lua$") and File(current).getCanonicalPath() == File(dir .. "/init.lua").getCanonicalPath()
      and not savedForUse() then
    return
  end
  ActivityUtil.open("project_settings", dir, true)
end

function Actions.openMcpConnection()
  local projectRoot = ProjectContext.snapshot().projectRoot
  require("mods.mcp.ServerUi").show({ projectRoot = projectRoot })
end

function Actions.openAgentCenter()
  local scope = ProjectContext.snapshot()
  ActivityUtil.open("agent_center", scope.scopePath)
end

function Actions.isLayoutFile(path)
  path = path:lower()
  local name = path:match("[^/]+$") or ""
  if name:match("%.aly$") then return true end
  if not name:match("%.lua$") then return false end
  return path:find("/layout/", 1, true) ~= nil or name == "layout.lua"
    or path:match("/layout%-[^/]+/") ~= nil
    or name:match("^layout[_%-]") ~= nil or name:match("[_%-]layout%.lua$") ~= nil
end

function Actions.openLayoutHelper()
  if not requireOpenFile() then return end
  if isNeLua() then
    local preview = luajava.bindClass("com.nekolaska.editor.NeLuaLayoutPreview")
    local message = preview.show(activity, EditorUtil.bufferText())
    if message then showCompileResult("NeLua", tostring(message)) end
    return
  end
  if pendingLayoutRefresh then
    if Session.isBinding(pendingLayoutRefresh.snapshot) then
      reloadPublishedLayout(pendingLayoutRefresh)
      return
    end
    pendingLayoutRefresh = nil
  end
  local saved = savedForUse()
  local snapshot = saved and EditorUtil.captureLayoutEdit()
  local path = snapshot and snapshot.path or EditorUtil.currentFile()
  if not snapshot then
    if saved then snack(res.string.layout_helper_source_changed) end
    -- A stale editor can still open the workspace to copy a retained draft.
    local ok, draft = pcall(function() return LayoutDraftStore.open(activity, path).read() end)
    if not ok or not draft then return end
  end
  local projectDir = ProjectContext.projectKeyOf(path)
  if not projectDir then
    local parent = File(path).getParentFile()
    local directory = parent
    while directory and not File(directory, "init.lua").isFile() do directory = directory.getParentFile() end
    projectDir = tostring((directory or parent).getPath())
  end
  local ticket = snapshot and tostring(luajava.bindClass("java.util.UUID").randomUUID()) or nil
  local ok, opened = pcall(ActivityUtil.open, "layouthelper", path, projectDir, ticket)
  if ok and opened then
    layoutLaunch = snapshot and { snapshot = snapshot, ticket = ticket, projectDir = projectDir } or nil
  else
    snack(res.string.layout_helper_wrong_format)
  end
end

local function matchingLayoutLaunch(path, ticket)
  local launch = layoutLaunch
  if launch and ticket == launch.ticket and path == launch.snapshot.path then
    return launch
  end
end

local function readLayoutDelivery(path, ticket, version, text)
  local store = LayoutDraftStore.open(activity, path, ticket)
  local record = store.read(true)
  if record and record.ticket == ticket and record.session.version == version and record.session.text == text then
    return store, record
  end
end

local function showLayoutIssue(text, detail, actionLabel, action)
  local dialog = MaterialAlertDialogBuilder(activity)
    .setTitle(res.string.layout_helper)
    .setMessage(detail)
    .setNegativeButton(android.R.string.cancel, nil)
  if text then
    dialog.setPositiveButton(res.string.layout_helper_copy_candidate, function()
      local ClipData = luajava.bindClass "android.content.ClipData"
      activity.getSystemService(this.CLIPBOARD_SERVICE).setPrimaryClip(ClipData.newPlainText(res.string.layout_helper, text))
      snack(res.string.copy_success)
    end)
  end
  if action then dialog.setNeutralButton(actionLabel, action) end
  dialog.show()
end

reloadPublishedLayout = function(pending, text, successMessage)
  local S = res.string
  local function reload(acceptNewer)
    if pendingLayoutRefresh ~= pending then return end
    if not Session.isBinding(pending.snapshot) then
      pendingLayoutRefresh = nil
      showLayoutIssue(text, S.layout_helper_source_changed)
      return
    end
    local ok, loaded, reason, code = pcall(EditorUtil.reloadLayoutEdit, pending.snapshot, pending.version, acceptNewer)
    if ok and loaded then
      pendingLayoutRefresh = nil
      snack(acceptNewer and S.layout_helper_reloaded_latest or successMessage or S.layout_helper_applied)
    else
      local newer = acceptNewer or code == "version_changed"
      local message = code == "version_changed" and S.layout_helper_disk_changed or tostring(ok and reason or loaded)
      showLayoutIssue(text, message, newer and S.layout_helper_reload_latest or S.layout_helper_reload_editor,
        function() reload(newer) end)
    end
  end
  showLayoutIssue(text, S.layout_helper_published_reload, S.layout_helper_reload_editor, function() reload(false) end)
end

function Actions.applyLayoutEdit(name, path, ticket, version, text)
  if name ~= ActivityUtil.path("layouthelper") or type(path) ~= "string" or path == ""
      or type(ticket) ~= "string" or ticket == "" or type(version) ~= "string" or version == ""
      or type(text) ~= "string" or #text > 128 * 1024 then return true end
  local launch = matchingLayoutLaunch(path, ticket)
  if launch then
    if launch.received then return true end
    launch.received = true
  end

  local function apply()
    local read, store, record = pcall(readLayoutDelivery, path, ticket, version, text)
    local retained = read and record ~= nil
    if not launch or layoutLaunch ~= launch then
      showLayoutIssue(text, retained and res.string.layout_helper_apply_conflict_draft or res.string.layout_helper_source_changed)
      return
    end
    if not retained then
      showLayoutIssue(text, res.string.layout_helper_draft_unavailable)
      return
    end

    local ok, applied, status, publishedVersion = pcall(EditorUtil.applyLayoutEdit, launch.snapshot, version, text)
    if ok and applied == true then
      local cleared, deleted = pcall(store.clear, record)
      local message = cleared and deleted and res.string.layout_helper_applied or res.string.layout_helper_draft_clear_failed
      if status == "refresh_pending" then
        pendingLayoutRefresh = { snapshot = launch.snapshot, version = publishedVersion }
        if not (cleared and deleted) then snack(message) end
        reloadPublishedLayout(pendingLayoutRefresh, text, message)
      else
        snack(message)
      end
    elseif ok and status == "busy" then
      local used = false
      showLayoutIssue(text, res.string.file_ops_busy, res.string.layout_helper_retry_apply, function()
        if used then return end
        used = true
        apply()
      end)
    else
      showLayoutIssue(text, ok and status == "stale" and res.string.layout_helper_apply_conflict_draft
        or res.string.layout_helper_apply_failed_draft)
    end
  end
  apply()
  return true
end

function Actions.openLayoutSource(name, path, ticket, version, line)
  if name ~= ActivityUtil.path("layouthelper") then return true end
  local launch = matchingLayoutLaunch(path, ticket)
  if launch and launch.received then return true end
  if launch then
    launch.received = true
    local row = type(line) == "string" and line:match("^%d+$") and tonumber(line)
    local ok, selected = pcall(EditorUtil.openLayoutSource, launch.snapshot, version, row)
    if ok and selected == true then return true end
  end
  snack(res.string.layout_helper_source_location_stale)
  return true
end

function Actions.openLayoutString(name, path, ticket, version, key, language, displayed)
  if name ~= ActivityUtil.path("layouthelper") then return true end
  local launch = matchingLayoutLaunch(path, ticket)
  if launch and launch.received then return true end
  local reason
  if launch and type(key) == "string" and type(language) == "string" and type(displayed) == "string"
      and #displayed <= 16 * 1024 then
    launch.received = true
    local ok, opened, why = pcall(EditorUtil.openLayoutString, launch.snapshot, version,
      launch.projectDir, language, key, displayed)
    if ok and opened then return true end
    if ok then reason = why end
  end
  snack(reason == "missing" and res.string.layout_helper_string_missing or res.string.layout_helper_source_location_stale)
  return true
end

local function runTargets()
  return RunKeyConfig.targets(RunKeyConfig.getMode(this), EditorUtil.currentFile(), editorProjectRoot(),
    this.getSharedData("debug_app", nil))
end

local function runLabel(target, includeEntry)
  if target.kind == "file" then
    local tabs = package.loaded["mods.utils.TabUtil"]
    local name = tabs and tabs.label and tabs.label(target.path) or target.path:match("[^/]+$")
    return res.string.run_code, name
  end
  local name = target.root:match("[^/]+$")
  if includeEntry then name = name .. "/main.lua" end
  if target.kind == "debug" then return res.string.run_on_debug_app, name .. " · " .. target.packageName end
  return res.string.run_project, name
end

local function launchTarget(target)
  if not File(target.path).isFile() then
    if target.root then
      snack(res.string.project_no_main .. ": " .. target.path)
    else
      snack(res.string.navigation_file_missing)
    end
    return false
  end
  if not savedForUse() then return false end
  local ok, launched
  if target.kind == "debug" then
    ok, launched = pcall(RunLauncher.launchDebugApp, this, target.packageName, target.path)
  else
    ok, launched = pcall(RunLauncher.launchScript, this, target.path, { snack = snack })
  end
  if ok and launched then return true end
  snack(res.string.editor_run_failed:format(target.path))
  return false
end

function Actions.runButtonText()
  local targets = runTargets()
  if targets.menu then
    return res.string.run_code .. "…", res.string.run_code .. "…", true
  end
  local target = targets.direct
  if not target then return res.string.run_code, res.string.run_code, false end
  local action, name = runLabel(target)
  local _, detail = runLabel(target, true)
  return action .. "\n" .. name, action .. ": " .. detail, true
end

local function runNeLua(root, pack)
  local path = EditorUtil.currentFile()
  if ProjectContext.projectKeyOf(path) ~= root or not isNeLua() then return snack(res.string.editor_run_target_changed) end
  local editor = EditorUtil.adapter()
  local snapshot = editor.snapshot()
  local runner = luajava.bindClass("com.nekolaska.editor.NeLuaRun")
  local function current()
    return editor.isCurrent(snapshot) and ProjectContext.projectKeyOf(path) == root
  end
  jobs().prepare(root, path, snapshot.text, consumer(function(plan)
    if not plan then return snack(res.string.compile_failed) end
    if not current() then plan.discard() return snack(res.string.local_stale) end
    if plan.error then return showCompileResult("NeLua", plan.error) end
    local reply = consumer(function(message)
      if not current() then return snack(res.string.local_stale) end
      local hit = plan.locate(tostring(message))
      local dialog = MaterialAlertDialogBuilder(activity)
        .setTitle(runner.embedded() and res.string.nelua_embedded or "NeLua Runner")
        .setMessage(tostring(message))
        .setNegativeButton(android.R.string.cancel, nil)
      if hit then
        dialog.setPositiveButton(res.string.nelua_locate, function()
          if not current() then return snack(res.string.local_stale) end
          if hit.path ~= path and (not hit.version or not EditorUtil.load(hit.path, hit.version)) then
            return snack(res.string.local_stale)
          end
          mLuaEditor.gotoLine(hit.line)
        end)
      end
      dialog.show()
    end)
    if not runner.launch(activity, plan, pack, reply) then
      snack(pack and res.string.nelua_builder_missing or (runner.embedded() and res.string.compile_failed or res.string.nelua_missing))
    end
  end))
end

function Actions.pressRun(anchor)
  local targets = runTargets()
  local modern = isNeLua() and ProjectContext.projectKeyOf(EditorUtil.currentFile())
  if not modern and not targets.menu then
    if targets.direct then return launchTarget(targets.direct) end
    return requireOpenFile()
  end

  local popup = PopupMenu(activity, anchor)
  local menu = popup.getMenu()
  if modern then
    local embedded = luajava.bindClass("com.nekolaska.editor.NeLuaRun").embedded()
    menu.add(embedded and res.string.nelua_embedded or res.string.nelua_run).onMenuItemClick = function()
      if embedded then
        MaterialAlertDialogBuilder(activity)
          .setTitle(res.string.nelua_embedded)
          .setMessage(modern .. "\n\n" .. res.string.nelua_trust)
          .setNegativeButton(android.R.string.cancel, nil)
          .setPositiveButton(res.string.nelua_trust_run, function() runNeLua(modern, false) end)
          .show()
      else
        runNeLua(modern, false)
      end
      return true
    end
    menu.add(res.string.nelua_pack).onMenuItemClick = function()
      runNeLua(modern, true)
      return true
    end
  end
  for _, kind in ipairs({ "file", "project", "debug" }) do
    local target = targets[kind]
    if target then
      local action, name = runLabel(target, true)
      menu.add(action .. ": " .. name).onMenuItemClick = function()
        local current = runTargets()[kind]
        if not current or current.path ~= target.path or current.packageName ~= target.packageName then
          snack(res.string.editor_run_target_changed)
          return true
        end
        launchTarget(current)
        return true
      end
    end
  end
  popup.show()
end

function Actions.pickRunKeyMode()
  RunKeyConfig.showPicker(this, function()
    require("activities.main.Init").syncEditorChrome()
  end)
end

function Actions.runProject(projectDir)
  local targets = projectDir and RunKeyConfig.targets(RunKeyConfig.MODE_PROJECT, nil, projectDir) or runTargets()
  if targets.project then return launchTarget(targets.project) end
  snack(res.string.noProject)
  return false
end

function Actions.openAiChat()
  local ChatUI = require("mods.agent.ChatUI")
  ChatUI.show()
end

return Actions
