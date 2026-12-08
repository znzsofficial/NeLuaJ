import "java.io.File"
import "android.content.Intent"
import "android.webkit.MimeTypeMap"
import "android.net.Uri"
import "androidx.core.view.GravityCompat"
import "com.google.android.material.snackbar.Snackbar"
import "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local BottomSheetDialog = bindClass "com.google.android.material.bottomsheet.BottomSheetDialog"
local BottomSheetBehavior = bindClass "com.google.android.material.bottomsheet.BottomSheetBehavior"
local TabUtil = require "mods.utils.TabUtil"
local BrowserFileOps = require "mods.files.BrowserFileOps"
local ProjectContext = require "mods.project.ProjectContext"
import "mods.utils.EditorUtil"
local res = res

local _M = {}

-- 部分机型 BottomSheet 停在半展开，需手动上拉。
-- 在 OnShowListener 里拿 design_bottom_sheet 再设 Behavior，比 content.post 更稳。
local function resolveSheetContainer(dialog, content)
  local sheet
  pcall(function()
    local mid = activity.getResources().getIdentifier(
      "design_bottom_sheet", "id", activity.getPackageName())
    if mid == 0 then
      mid = activity.getResources().getIdentifier(
        "design_bottom_sheet", "id", "com.google.android.material")
    end
    if mid ~= 0 then sheet = dialog.findViewById(mid) end
  end)
  if not sheet and content then
    pcall(function() sheet = content.getParent() end)
  end
  return sheet
end

local function expandBottomSheet(dialog, content)
  if not dialog then return end
  local sheet = resolveSheetContainer(dialog, content)
  if not sheet then return end

  -- wrap_content：按内容高度撑开，避免固定半屏
  local lp = sheet.getLayoutParams()
  if lp then
    lp.height = -2 -- WRAP_CONTENT
    sheet.setLayoutParams(lp)
  end

  local behavior
  pcall(function() behavior = dialog.getBehavior() end)
  if not behavior then
    behavior = BottomSheetBehavior.from(sheet)
  end
  if not behavior then return end

  -- 这些 setter 随 Material 版本才有。缺一个就跳过，不能让弹层因此打不开。
  pcall(function() behavior.setFitToContents(true) end)
  pcall(function() behavior.setSkipCollapsed(true) end)
  pcall(function() behavior.setDraggable(true) end)
  pcall(function() behavior.setHalfExpandedRatio(0.92) end)
  pcall(function() behavior.setExpandedOffset(0) end)

  local h = content and content.getMeasuredHeight() or 0
  if (not h or h <= 0) and sheet.getMeasuredHeight then
    h = sheet.getMeasuredHeight()
  end
  if not h or h <= 0 then
    local dm = activity.getResources().getDisplayMetrics()
    h = math.floor(dm.heightPixels * 0.7)
  end
  pcall(function() behavior.setPeekHeight(h) end)
  behavior.setState(BottomSheetBehavior.STATE_EXPANDED)
end

local function showBottomSheet(dialog, content)
  pcall(function() dialog.dismissWithAnimation = true end)
  dialog.setContentView(content)
  -- show 之后系统可能把 state 改回 collapsed/half；用 OnShow 再强制一次
  dialog.setOnShowListener(function()
    expandBottomSheet(dialog, content)
    if content then
      content.post(function()
        expandBottomSheet(dialog, content)
      end)
    end
  end)
  dialog.show()
  -- 无 OnShow 回调的兼容路径
  expandBottomSheet(dialog, content)
  return dialog
end

-- public method
function _M.snack(arg)
    if coordinatorLayout then
        return Snackbar.make(coordinatorLayout, tostring(arg), Snackbar.LENGTH_SHORT)
                       .setAnimationMode(Snackbar.ANIMATION_MODE_SLIDE)
                       .setAnchorView(ps_bar)
                       .show();
    end
end

function _M.openEditorFile(path)
    if not File(path).isFile() then
        _M.snack(res.string.navigation_file_missing)
        return false
    end
    EditorUtil.fromRecy = true
    local ok, opened, reason = pcall(EditorUtil.load, path)
    if not ok or not opened or EditorUtil.currentFile() ~= path then
        EditorUtil.fromRecy = false
        _M.snack(reason == "save_failed" and res.string.save_fail or res.string.navigation_file_failed)
        return false
    end
    if not require("activities.main.Init").isTabletMode() then drawer.closeDrawer(GravityCompat.START) end
    return true
end

function _M.closeRemovedTabs(paths)
    if #paths == 0 then return end
    local current = EditorUtil.currentFile()
    for _, path in ipairs(paths) do
        if ProjectContext.contains(current, path) then
            -- Close the old binding before TabLayout selects another tab and tries to save it.
            EditorUtil.enterEmptyState()
            break
        end
    end
    for _, path in ipairs(paths) do TabUtil.removeUnder(path) end

    local project = Bean.Project and Bean.Project.this_project
    if type(project) == "string" and project ~= "" then
        local root = Bean.Path.app_root_pro_dir .. "/" .. project
        for _, path in ipairs(paths) do
            if ProjectContext.contains(root, path) and not File(root).exists() then
                Bean.Project.this_project = ""
                activity.setTitle("NeLuaJ+")
                break
            end
        end
    end
end

function _M.deleteFiles(paths)
    local removed, failed = BrowserFileOps.withWriteToken("browser-delete", function()
        return BrowserFileOps.delete(paths, LuaFileUtil)
    end)
    if not removed then
        local message = failed == "busy" and res.string.file_ops_busy
            or string.format(res.string.media_delete_result or "Deleted %d · failed %d", 0, #paths)
        _M.snack(message)
        return false
    end
    _M.closeRemovedTabs(removed)
    -- Rebuild on the normal refresh path so a pending directory scan cannot
    -- interleave an item-range update with a complete dataset replacement.
    MainActivity.RecyclerView.update()
    if failed > 0 then
        _M.snack(string.format(res.string.media_delete_result or "Deleted %d · failed %d", #removed, failed))
    else
        _M.snack(string.format(res.string.media_deleted_n or "Deleted %d items", #removed))
    end
    return failed == 0
end

function _M.deleteFile(path)
    return _M.deleteFiles({ path })
end

local function nameResult(result)
    return tostring(result or "failed")
end

local function checkActionPath(validate, path, parent)
    if not validate or (validate(path) and (not parent or validate(parent))) then return true end
    _M.snack(res.string.editor_folder_missing)
    return false
end

local function confirmDelete(path, name, validate)
    MaterialAlertDialogBuilder(activity)
        .setTitle(name)
        .setMessage(res.string.sure_to_delete .. "\n" .. path)
        .setPositiveButton(res.string.delete, function()
            if checkActionPath(validate, path) then _M.deleteFile(path) end
        end)
        .setNegativeButton(android.R.string.cancel, nil)
        .show()
end

function _M.promptCreate(directory, isDir, validate)
    local layout = {}
    local title = isDir and res.string.new_dir or res.string.new_file
    local content = loadlayout(res.layout.dialog_fileinput, layout)
    layout.file_name.setHint(title)
    MaterialAlertDialogBuilder(activity)
        .setTitle(title)
        .setMessage(res.string.editor_file_destination:format(directory))
        .setView(content)
        .setPositiveButton(res.string.editor_file_create_action, function()
            if not checkActionPath(validate, directory) then return end
            if validate and not File(directory).isDirectory() then
                _M.snack(res.string.editor_folder_missing)
                return
            end
            local text = layout.file_name.text
            local result
            if isDir then
                result = nameResult(LuaFileUtil.mkdirChild(directory, text))
            else
                result = nameResult(LuaFileUtil.createChild(directory, text, ""))
            end
            if result == "exists" then
                _M.snack(res.string.have_same_name)
                return
            end
            if result ~= "ok" then
                _M.snack(res.string.editor_file_create_failed)
                return
            end
            -- The tree can show the destination even when it isn't this_dir.
            if validate or Bean.Path.this_dir == directory then
                MainActivity.RecyclerView.update()
            end
            _M.snack(res.string.editor_file_created)
        end)
        .setNegativeButton(android.R.string.cancel, nil)
        .show()
end

local function saveBeforeRename()
    local ok, saved = pcall(EditorUtil.save)
    if ok and (saved == true or saved == "same") then return true end
    _M.snack(res.string.save_fail)
    return false
end

function _M.createProject(name)
    require("activities.main.CreateProject").show({
        snack = function(msg) _M.snack(msg) end,
    })
    return _M
end

function _M.fileMenu(path, name, options)
    local layout = {}
    local sublayout = {}
    local parent = tostring(File(path).getParent())
    local validate = options and options.validate
    local validateCreate
    if validate then
        validateCreate = function(directory) return validate(path) and validate(directory) end
    end
    -- 顺便把name传进来，省得再获取一次
    local fileDialog = BottomSheetDialog(activity)
    local fileContent = loadlayout(res.layout.file_menu, layout)
    showBottomSheet(fileDialog, fileContent)
    layout.pathText.setText(path)
    layout.nameText.setText(name)
    layout.button_copy.onClick = function()
        fileDialog.dismiss()
        if not checkActionPath(validate, path) then return end
        MainActivity.RecyclerView.copyPaths({ path }, options and options.sourceRoot)
    end
    layout.button_cut.onClick = function()
        fileDialog.dismiss()
        if not checkActionPath(validate, path) then return end
        MainActivity.RecyclerView.cutPaths({ path }, options and options.sourceRoot)
    end
    layout.button_delete.onClick = function()
        fileDialog.dismiss()
        confirmDelete(path, name, validate)
    end
    layout.button_rename.onClick = function()
        fileDialog.dismiss()
        MaterialAlertDialogBuilder(activity)
                .setTitle(res.string.file_name)
                .setView(loadlayout(res.layout.dialog_fileinput, sublayout))
                .setPositiveButton(android.R.string.ok, function()
            if not checkActionPath(validate, path, parent) then return end
            local text = sublayout.file_name.text
            local new_path = LuaFileUtil.child(parent, text)
            if not new_path then
                _M.snack(res.string.rename_fail)
                return
            end
            if new_path == path then return end
            local wasCurrent = EditorUtil.currentFile() == path
            if wasCurrent then
                if not saveBeforeRename() or not checkActionPath(validate, path, parent) then return end
            end
            local result = nameResult(LuaFileUtil.renameWithin(path, text))
            if result == "same" then return end
            if result == "exists" then
                _M.snack(res.string.have_same_name)
                return
            end
            if result ~= "ok" then
                _M.snack(res.string.rename_fail)
                return
            end
            swipeRefresh.setRefreshing(true)
            if wasCurrent then
                EditorUtil.rebindPath(new_path)
                TabUtil.add(new_path, { select = false })
            end
            TabUtil.remove(path)
            if wasCurrent then
                local entry = TabUtil.Table[new_path]
                if entry and entry.obj then entry.obj.select() end
            end
            MainActivity.RecyclerView.update()
        end)
                .setNegativeButton(android.R.string.cancel, nil)
                .show();
        sublayout.file_name.setHint(res.string.rename)
        sublayout.file_name.setText(name)
    end
    layout.button_cdir.onClick = function()
        fileDialog.dismiss()
        _M.promptCreate(parent, true, validateCreate)
    end
    layout.button_cfile.onClick = function()
        fileDialog.dismiss()
        _M.promptCreate(parent, false, validateCreate)
    end
end

local function isProjectFolder(path)
    local f = File(path)
    local parent = f.getParent()
    if not parent or parent ~= Bean.Path.app_root_pro_dir then
        return false
    end
    return File(path .. "/init.lua").isFile() or File(path .. "/main.lua").isFile()
end

function _M.projectMenu(path, name)
    require("mods.project.ProjectMenu").show(path, name, {
        snack = function(msg) _M.snack(msg) end,
        parentDir = Bean.Path.this_dir,
        open = function(projectPath)
            MainActivity.RecyclerView.openDirectory(projectPath)
        end,
        openSettings = function(projectPath)
            pcall(function()
                local Init = require "activities.main.Init"
                if Init.Actions and Init.Actions.openProjectSettings then
                    Init.Actions.openProjectSettings(projectPath)
                else
                    require("mods.utils.ActivityUtil").open("project_settings", projectPath, true)
                end
            end)
        end,
        openInit = function(initPath, line)
            if _M.openEditorFile(initPath) and line then EditorUtil.goToSourceLine(line) end
        end,
        run = function(projectPath)
            require("activities.main.Actions").runProject(projectPath)
        end,
        beforeRename = function()
            swipeRefresh.setRefreshing(true)
        end,
        renameFailed = function()
            swipeRefresh.setRefreshing(false)
        end,
        afterRename = function()
            MainActivity.RecyclerView.update()
            TabUtil.checkAll()
        end,
        delete = function(projectPath)
            _M.deleteFile(projectPath)
        end,
    })
end

function _M.dirMenu(path, name, options)
    local validate = options and options.validate
    local paste = options and options.paste
    if not validate and not paste and isProjectFolder(path) then
        return _M.projectMenu(path, name)
    end

    local layout = {}
    local sublayout = {}
    local dirDialog = BottomSheetDialog(activity)
    local dirContent = loadlayout(res.layout.dir_menu, layout)
    layout.pathText.setText(path)
    layout.nameText.setText(name)
    layout.button_copy.onClick = function()
        dirDialog.dismiss()
        if not checkActionPath(validate, path) then return end
        MainActivity.RecyclerView.copyPaths({ path }, options and options.sourceRoot)
    end
    layout.button_cut.onClick = function()
        dirDialog.dismiss()
        if not checkActionPath(validate, path) then return end
        MainActivity.RecyclerView.cutPaths({ path }, options and options.sourceRoot)
    end
    if paste then
        layout.button_paste_here.setVisibility(0)
        layout.button_paste_here.onClick = function()
            dirDialog.dismiss()
            if checkActionPath(validate, path) then paste(path) end
        end
    end
    layout.button_delete.onClick = function()
        dirDialog.dismiss()
        confirmDelete(path, name, validate)
    end
    layout.button_rename.onClick = function()
        dirDialog.dismiss()
        MaterialAlertDialogBuilder(activity)
                .setTitle(res.string.dir_name)
                .setView(loadlayout(res.layout.dialog_fileinput, sublayout))
                .setPositiveButton(android.R.string.ok, function()
            local text = sublayout.file_name.text
            if validate then
                local parent = tostring(File(path).getParent())
                if not checkActionPath(validate, path, parent) then return end
                local current = EditorUtil.currentFile()
                if ProjectContext.contains(current, path) then
                    local target = LuaFileUtil.child(parent, text)
                    if not target then
                        _M.snack(res.string.rename_fail)
                        return
                    end
                    if target == path then return end
                    -- Keep edits before checkAll closes tabs under the old directory.
                    if not checkActionPath(validate, current) or not saveBeforeRename() then return end
                    if not checkActionPath(validate, path, parent) then return end
                end
            end
            local result = nameResult(LuaFileUtil.renameWithin(path, text))
            if result == "same" then return end
            if result == "exists" then
                _M.snack(res.string.have_same_name)
                return
            end
            if result ~= "ok" then
                _M.snack(res.string.rename_fail)
                return
            end
            swipeRefresh.setRefreshing(true)
            MainActivity.RecyclerView.update()
            TabUtil.checkAll()
        end)
                .setNegativeButton(android.R.string.cancel, nil)
                .show();
        sublayout.file_name.setHint(res.string.rename)
        sublayout.file_name.setText(name)
    end
    layout.button_cdir.onClick = function()
        dirDialog.dismiss()
        _M.promptCreate(path, true, validate)
    end
    layout.button_cfile.onClick = function()
        dirDialog.dismiss()
        _M.promptCreate(path, false, validate)
    end
    showBottomSheet(dirDialog, dirContent)
end

function _M.dexDialog(path)
    local file = File(path)
    local dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(file.name)
            .setMessage(res.string.select_action)
    -- 分析类：跳转到 API 页面，传入 dex 路径
    dialog.setPositiveButton(res.string.api_title, function()
        -- 路由锚定脚本根：编辑器环境的 getLuaPath 会锚到 activities/main
        local ActivityUtil = require "mods.utils.ActivityUtil"
        activity.newActivity(
            ActivityUtil.path("api"),
            { "dex:" .. path }
        )
    end)
    dialog.setNeutralButton(res.string.open, function()
        this.openFile(path, function()
            MainActivity.Public.snack(res.string.NoSupport)
        end)
    end)
    dialog.setNegativeButton(android.R.string.cancel, nil)
    dialog.show()
end

function _M.InstallApk(filePath)
    local intent = Intent(Intent.ACTION_VIEW)
    intent.addCategory("android.intent.category.DEFAULT")
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    local uri = activity.getUriForPath(filePath)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.setDataAndType(uri, "application/vnd.android.package-archive")
    activity.startActivity(intent)
end

return _M
