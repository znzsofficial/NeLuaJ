local res = res
local TabUtil = require "mods.utils.TabUtil"
local Session = require "mods.editor.EditorSession"
local Minimap = require "mods.editor.EditorMinimap"
local Completion = require "mods.editor.EditorCompletion"
local Selection = require "mods.editor.EditorSelection"
local File = bindClass "java.io.File"
local Color = bindClass "android.graphics.Color"
local _M = {}
local loadedPath, loadedText, diskVersion
local saveFailed, shownSaveState
local ProjectContext = require "mods.project.ProjectContext"
local testStorage, native

-- Only a non-Android harness may explicitly supply storage. Binding failures in
-- production are errors, never permission to fall back to non-atomic writes.
function _M.setTestStorage(storage)
    assert(not luajava, "test storage is unavailable on Android")
    testStorage = storage
end

local function decode(value)
    if type(value) == "table" then return value end
    return require("json").decode(tostring(value))
end

local function storage()
    if testStorage then return testStorage end
    if not native then native = luajava.kotlinObject("com.nekolaska.io.FileMutationEngine") end
    return native
end

local function observe(path)
    local ok, value = pcall(function() return decode(storage().observe(path)) end)
    if ok and value and value.kind == "file" and type(value.text) == "string"
        and type(value.version) == "string" then return value end
    return nil, ok and "无法读取文本文件版本" or tostring(value)
end

local function draftFile(slot)
    local root = tostring(activity.getFilesDir()) .. "/editor-drafts"
    assert(File(root).isDirectory() or File(root).mkdirs(), "无法创建草稿目录")
    return root .. "/" .. slot .. ".json"
end

local function readDraftSlot(slot)
    if testStorage then return testStorage.readDraft(slot) end
    local f = io.open(draftFile(slot), "rb")
    if not f then return nil end
    local text = f:read("*a"); f:close()
    return decode(text)
end

function _M.listDrafts()
    local list = {}
    for slot = 1, 8 do
        local ok, draft = pcall(readDraftSlot, slot)
        if ok and draft then draft.slot = slot; list[#list + 1] = draft end
    end
    table.sort(list, function(a, b)
        if a.created ~= b.created then return a.created > b.created end
        return (a.order or 0) > (b.order or 0)
    end)
    return list
end

function _M.readDraft(slot)
    assert(type(slot) == "number" and slot >= 1 and slot <= 8 and slot % 1 == 0)
    local ok, draft = pcall(readDraftSlot, slot)
    if ok then return draft end
    return nil, tostring(draft)
end

function _M.listExternalDrafts(path)
    local list = {}
    for _, draft in ipairs(_M.listDrafts()) do
        if not path or draft.path == path then
            draft.id, draft.createdAt = draft.slot, draft.created
            list[#list + 1] = draft
        end
    end
    return list
end

--- getText() 返回的是文档对象，不是字符串。toString() 才是正文，并且不含内部 EOF。
local function editorText(editor)
    local text = editor.getText()
    if text == nil then return "" end
    -- Copy the document's text in one pass. Its length excludes the internal EOF.
    if text.subSequence then return tostring(text.subSequence(0, text.length())) end
    return tostring(text.toString())
end

function _M.bufferText()
    return editorText(mLuaEditor)
end

function _M.refreshBufferState(text)
    local path = Session.current()
    if not path or not mLuaEditor then return end
    local state
    if saveFailed then
        state = "save_fail"
    else
        text = text or _M.bufferText()
        state = path == loadedPath and text == loadedText and "editor_buffer_saved" or "editor_buffer_unsaved"
        if state == "editor_buffer_saved" and mLuaEditor.setEdited then mLuaEditor.setEdited(false) end
    end
    if editor_save_state and state ~= shownSaveState then
        local colors = this.themeUtil
        editor_save_state.setText(res.string[state])
        editor_save_state.setTextColor(saveFailed and colors.getColorError() or colors.getColorOnSurfaceVariant())
        shownSaveState = state
    end
    if editor_save_state then editor_save_state.setVisibility(0) end
end

local function preserveDraft(target, replacementText)
    local path, text = Session.current(), editorText(mLuaEditor)
    Session.observeText(text)
    if text == replacementText or (loadedPath == path and text == loadedText) then return true end
    local ok, err = pcall(function()
        assert(#text <= 1024 * 1024, "草稿超过 1 MiB 上限")
        local list, used, slot, order = _M.listDrafts(), {}, nil, 0
        for _, item in ipairs(list) do used[item.slot] = true; order = math.max(order, item.order or 0) end
        for index = 1, 8 do if not used[index] then slot = index; break end end
        slot = slot or list[#list].slot
        local draft = { path = target or path, originalPath = path, text = text, created = os.time(), order = order + 1,
            documentId = Session.identity().documentId, diskVersion = diskVersion,
            cursor = mLuaEditor.getSelectionEnd() }
        if testStorage then assert(testStorage.writeDraft(slot, draft)); return end
        assert(LuaFileUtil.replaceText(draftFile(slot), require("json").encode(draft)), "写入或同步草稿失败")
    end)
    if not ok then return false, "手动输入草稿保存失败，已保留当前编辑器内容: " .. tostring(err) end
    return true
end

function _M.restoreDraft(slot)
    local draft, err = _M.readDraft(slot)
    if not draft then return false, err or "草稿不存在" end
    if Session.current() ~= draft.path then return false, "请先打开草稿对应文件" end
    local ok, warning = preserveDraft(nil, draft.text)
    if not ok then return false, warning end
    local latest, readError = observe(draft.path)
    if not latest then return false, readError end
    loadedPath, loadedText, diskVersion = draft.path, latest.text, latest.version
    mLuaEditor.setText(draft.text)
    Session.observeText(draft.text)
    saveFailed = false
    if mLuaEditor.setEdited then mLuaEditor.setEdited(draft.text ~= latest.text) end
    _M.refreshBufferState(draft.text)
    return true
end

_M.restoreExternalDraft = _M.restoreDraft
_M.fromRecy = false

local function isSharedTruthy(value)
    return value == true or value == "true" or value == 1
end

local function parseSharedColor(data, key, fallback)
    local raw = data and data[key]
    if not raw then return fallback end
    local ok, c = pcall(Color.parseColor, raw)
    if ok then return c end
    return fallback
end

--- 选中区域切换 --[[ ... ]] 多行注释；无选区时注释当前行
function _M.toggleBlockComment(editor)
    if editor == nil then editor = mLuaEditor end
    local doc = editor.getText()
    local len = doc.length()
    if len <= 0 then return false end

    local a = editor.getSelectionStart()
    local b = editor.getSelectionEnd()
    if a > b then a, b = b, a end
    if a < 0 then a = 0 end
    if b > len then b = len end

    -- 无选区：整行（按 \n 边界）；setSelection(start, length)
    if a == b then
        local lineStart = a
        while lineStart > 0 and doc.charAt(lineStart - 1) ~= 10 do
            lineStart = lineStart - 1
        end
        local lineEnd = b
        while lineEnd < len and doc.charAt(lineEnd) ~= 10 do
            lineEnd = lineEnd + 1
        end
        a, b = lineStart, lineEnd
        if a == b then return false end
        editor.setSelection(a, b - a)
    end

    local selected = tostring(editor.getSelectedText())
    if selected == "" then return false end

    local JString = bindClass "java.lang.String"
    local out
    -- 解包：整段为 --[==[...]==]（含 0 个 =）
    local openEq, body = selected:match("^%-%-%[(=*)%[(.-)%]%1%]$")
    if openEq ~= nil then
        out = body
    else
        -- 内容含 ]] 时升级等号
        local n = 0
        while true do
            local close = "]" .. string.rep("=", n) .. "]"
            if not selected:find(close, 1, true) then break end
            n = n + 1
        end
        local eq = string.rep("=", n)
        out = "--[" .. eq .. "[" .. selected .. "]" .. eq .. "]"
    end

    editor.paste(out)
    local outLen = JString(out).length()
    local start = editor.getCaretPosition() - outLen
    if start < 0 then start = 0 end
    editor.setSelection(start, outLen)
    return true
end

function _M.refreshTabTitle()
    local path = _M.currentFile()
    pcall(function()
        activity.getSupportActionBar().setSubtitle(path ~= "" and TabUtil.label(path) or res.string.no_file)
    end)
end

local function resetPageTitle(path)
    local project = ProjectContext.projectKeyOf(path)
    if project then
        local name = project:match("[^/]+$")
        Bean.Project.this_project = name
        activity.setTitle(name)
    end
    _M.refreshTabTitle()
end

local function syncBindingUi()
    local Init = package.loaded["activities.main.Init"]
    if Init and Init.syncEditorEmptyState then Init.syncEditorEmptyState() end
    if Init and Init.syncEditorChrome then Init.syncEditorChrome() end
end

-- 程序自己拨回标签时置位，避免 onTabSelected 再 load 一次
local selectingQuietly = false

function _M.currentFile()
    return Session.current() or ""
end

local function commitFile(path)
    Session.setCurrent(path)
    PathManager.updateFile(path)
end

local function clearFile()
    Session.setCurrent(nil)
    PathManager.updateFile("")
end

--- 缓冲区还是原来的文本，只把绑定路径改到新位置。调用前必须已经把内容写进旧路径。
function _M.rebindPath(path)
    local previous = Session.current()
    if not previous or previous == "" or not path or path == "" or path == previous then
        return false
    end
    local cursor = Session.cursor(previous)
    commitFile(path)
    if loadedPath == previous then loadedPath = path end
    if type(cursor) == "number" then
        Session.setCursor(path, cursor)
    end
    Session.remember(path)
    resetPageTitle(path)
    syncBindingUi()
    return true
end

local function withQuietTabs(action, ...)
    local wasQuiet = selectingQuietly
    selectingQuietly = true
    local ok, err = pcall(action, ...)
    selectingQuietly = wasQuiet
    return ok, err
end

local function quietSelect(tab)
    if not tab then return true end
    return withQuietTabs(function() tab.select() end)
end

--- 读入编辑用文本。读失败时 LuaFileUtil.read 返回 ""，非空文件绝不当成空内容。
local function readFileForEdit(path)
    local value = observe(path)
    if value then return value.text, value.version end
end

--- 把已经读到的文本载入编辑器。失败时不改当前文件。
local function bindFile(path, text, version)
    if text == nil then return false end
    mLuaEditor.setText(text)
    commitFile(path)
    loadedPath, loadedText = path, text
    diskVersion = version
    saveFailed = false
    Session.observeText(text)
    mLuaEditor.setVisibility(0)
    resetPageTitle(path)
    _M.refreshBufferState(text)
    syncBindingUi()
    Minimap.noteEdit(60)
    return true
end

--- 关掉最后一个文件、或启动时还没有文件：清掉缓冲区，只留空状态。
--- 不清除工程名——人还在工程里，只是没打开文件。
function _M.enterEmptyState()
    loadedPath, loadedText, diskVersion = nil, nil, nil
    saveFailed, shownSaveState = false, nil
    if editor_save_state then editor_save_state.setVisibility(8) end
    clearFile()
    if mLuaEditor then
        mLuaEditor.setText("")
        mLuaEditor.setVisibility(4)
        mLuaEditor.clearFocus()
    end
    -- 窗口令牌还没生成时，这个调用会抛异常。键盘收不起来不能挡住空状态。
    pcall(function()
        local imm = activity.getSystemService(activity.INPUT_METHOD_SERVICE)
        if imm and mLuaEditor then
            imm.hideSoftInputFromWindow(mLuaEditor.getWindowToken(), 0)
        end
    end)
    if error_Text then
        local parent = error_Text.getParent()
        if parent then parent.setVisibility(8) end
    end
    local root = tostring(Bean.Path.app_root_pro_dir or ""):gsub("/+$", "")
    local dir = tostring(Bean.Path.this_dir or ""):gsub("/+$", "")
    local project = ""
    if root ~= "" and dir ~= root and dir:sub(1, #root) == root and dir:sub(#root + 1, #root + 1) == "/" then
        project = dir:sub(#root + 2):match("^([^/]+)") or ""
        if project ~= "" and not File(root .. "/" .. project).isDirectory() then
            project = ""
        end
    end
    if project ~= "" then
        Bean.Project.this_project = project
        activity.setTitle(project)
    else
        Bean.Project.this_project = ""
        activity.setTitle("NeLuaJ+")
    end
    _M.refreshTabTitle()
    syncBindingUi()
end

local function initTab()
    -- TabLayout.OnTabSelectedListener
    mTab.addOnTabSelectedListener({
        onTabUnselected = function(tab)
        end;
        onTabSelected = function(tab)
            if selectingQuietly then return end
            if not tab.tag or not tab.tag.path then return end
            local opened, reason = _M.load(tab.tag.path)
            if not opened then
                MainActivity.Public.snack(reason == "save_failed" and res.string.save_fail or res.string.navigation_file_failed)
            end
        end;
        onTabReselected = function(tab)
            --print"tab再次选择"
        end;
    })
end

function _M.setSelection(i, editor)
    editor = editor or mLuaEditor
    editor.setSelection(i)
end

local function backupPrevious(path, disk)
    pcall(function()
        checkBackup()
        local root = tostring(Bean.Path.app_root_pro_dir or "")
        local relative = path
        if root ~= "" and path:sub(1, #root) == root then
            relative = path:sub(#root + 1)
        end
        local backups = Bean.Path.backup_dir .. "/" .. os.date("%Y-%m-%d") .. "/" .. os.date("%H_%M") .. relative
        local backupFile = File(backups)
        -- 每分钟一份，内容是覆盖前的磁盘文本。备份失败不能挡住这次保存。
        if not backupFile.exists() then
            File(backupFile.getParent()).mkdirs()
            LuaFileUtil.create(backups, disk)
        end
    end)
end

local function writeText(path, text, expectedVersion, token)
    local ok, result = pcall(function()
        return decode(storage().saveText(token or "", path, text, expectedVersion))
    end)
    if not ok then return nil, tostring(result) end
    if type(result) ~= "table" then return nil, "save_rejected" end
    return result
end

local function committedVersion(result, path)
    -- This version belongs to the commit, independent of a subsequent read.
    local version = result.version
    for _, change in ipairs(result.changes or {}) do
        if change.path == path then version = change.afterVersion or change.version or (change.after and change.after.version) or version end
    end
    return version
end

local function rememberPosition(path, editor)
    local selectionEnd = editor.getSelectionEnd()
    Session.setCursor(path, selectionEnd)
    this.setSharedData("lastFile", path)
    this.setSharedData("lastSelect", selectionEnd)
end

local function failedSave(reason)
    saveFailed = true
    _M.refreshBufferState()
    return false, reason
end

--- 返回 nil（无法保存）、"same"（不用写）或写入是否成功。
--- 只写当前缓冲区对应的文件。非空文件读成空时拒绝覆盖。
function _M.save(path, str, editor, token)
    editor = editor or mLuaEditor
    path = path or Session.current()
    if not path or path == "" or not editor then
        return
    end
    if Session.current() ~= path then
        return
    end
    local writingBuffer = str == nil and editor == mLuaEditor
    if str == nil then
        if token == nil and editor == mLuaEditor and _M.refreshCleanInit() then
            rememberPosition(path, editor)
            return "same"
        end
        str = editorText(editor)
    else
        str = tostring(str)
    end

    Session.observeText(str)
    if loadedPath ~= path or not diskVersion then return failedSave("missing_baseline") end
    local result, reason = writeText(path, str, diskVersion, token)
    if not result then return failedSave(reason) end
    if result.outcome ~= "committed" and result.outcome ~= "unchanged" then
        return failedSave(result.error or "save_rejected")
    end
    local version = committedVersion(result, path)
    if not version then
        local value = observe(path)
        if value and value.text == str then version = value.version end
    end
    diskVersion = version
    loadedPath, loadedText = path, str
    saveFailed = false
    _M.refreshBufferState(writingBuffer and str or nil)
    rememberPosition(path, editor)
    if result.outcome == "unchanged" then return "same" end
    return true
end

--- Apply a validated UTF-16 range to the same live document in one undo batch.
function _M.replaceBufferRange(binding, original, start, length, replacement, caret)
    if not mLuaEditor or not Session.isBinding(binding) then return false, "stale" end
    local current = _M.bufferText()
    if current ~= original or Session.observeText(current) ~= binding.bufferRevision then return false, "stale" end
    local document = mLuaEditor.getText()
    local size = document.length()
    if start < 0 or length < 0 or start % 1 ~= 0 or length % 1 ~= 0 or start + length > size then
        return false, "range"
    end
    local selected = tostring(document.subSequence(start, length))
    if selected ~= replacement then
        -- The native undo stack can merge adjacent timed deletes across batches.
        -- A separate timestamp keeps this edit apart from preceding and subsequent typing.
        local isolated = luajava.bindClass("java.lang.Long").MIN_VALUE
        local chars = luajava.newInstance("java.lang.String", replacement).toCharArray()
        mLuaEditor.selectText(false)
        mLuaEditor.moveCaret(start) -- finish IME composition before changing document length
        if not Session.isBinding(binding) or _M.bufferText() ~= original then return false, "stale" end
        if document.isBatchEdit() then document.endBatchEdit() end
        document.beginBatchEdit()
        local ok = pcall(function()
            if length > 0 then document.deleteAt(start, length, isolated) end
            if replacement ~= "" then document.insertBefore(chars, start, isolated) end
        end)
        document.endBatchEdit()
        if not ok then
            if _M.bufferText() ~= original then mLuaEditor.undo() end
            return false, "editor"
        end
        mLuaEditor.setEdited(true)
        mLuaEditor.respan()
        mLuaEditor.invalidate()
        current = _M.bufferText()
        Session.observeText(current)
        _M.refreshBufferState(current)
        Minimap.noteEdit()
    end
    mLuaEditor.selectText(false)
    mLuaEditor.moveCaret(math.min(caret, mLuaEditor.getText().length()))
    return true
end

function _M.captureLayoutEdit()
    local path = Session.current()
    if not path or loadedPath ~= path or not diskVersion or not mLuaEditor then return nil end
    local text = editorText(mLuaEditor)
    if text ~= loadedText then return nil end
    local snapshot = Session.identity(text)
    snapshot.text, snapshot.diskVersion, snapshot.cursor = text, diskVersion, mLuaEditor.getSelectionEnd()
    return snapshot
end

local function layoutEditor(snapshot, version)
    local editor = mLuaEditor
    if not editor or not Session.isBinding(snapshot) or loadedPath ~= snapshot.path
        or type(version) ~= "string" or version ~= snapshot.diskVersion or diskVersion ~= version then
        return nil
    end
    local text = editorText(editor)
    local revision = Session.observeText(text)
    if text == snapshot.text and revision == snapshot.bufferRevision then return editor end
end

local function selectSourceLine(editor, source, line)
    if type(line) ~= "number" or line < 1 or line % 1 ~= 0 then return false end
    local start = 1
    for _ = 2, line do
        local at = source:find("[\r\n]", start)
        if not at then return false end
        local pair = source:sub(at, at + 1)
        start = at + ((pair == "\r\n" or pair == "\n\r") and 2 or 1)
    end
    local prefix = source:sub(1, start - 1)
    local _, continuationBytes = prefix:gsub("[\128-\191]", "")
    local _, supplementaryCharacters = prefix:gsub("[\240-\244]", "")
    _M.setSelection(#prefix - continuationBytes + supplementaryCharacters, editor)
    return true
end

function _M.goToSourceLine(line)
    if not mLuaEditor then return false end
    return selectSourceLine(mLuaEditor, editorText(mLuaEditor), line)
end

local function currentLayoutEditor(snapshot, version)
    local editor = layoutEditor(snapshot, version)
    if not editor then return nil end
    local actual = observe(snapshot.path)
    if actual and actual.version == version and actual.text == snapshot.text
        and layoutEditor(snapshot, version) == editor then return editor end
end

--- Jump to a one-based line in the launch source, using the editor's UTF-16 offset.
function _M.openLayoutSource(snapshot, version, line)
    local editor = currentLayoutEditor(snapshot, version)
    return editor ~= nil and selectSourceLine(editor, snapshot.text, line)
end

function _M.openLayoutString(snapshot, version, projectDir, language, key, displayed)
    local editor = currentLayoutEditor(snapshot, version)
    if not editor then return false, "stale" end
    local target = luajava.bindClass("com.androlua.layout.LayoutStringSource").locate(projectDir, language, key, displayed)
    if not target then return false, "missing" end
    if layoutEditor(snapshot, version) ~= editor then return false, "stale" end
    _M.load(target.path, target.version)
    if loadedPath ~= target.path or diskVersion ~= target.version then return false, "stale" end
    return _M.goToSourceLine(target.line)
end

--- Apply the reviewed source to the same saved binding. Never select another tab.
function _M.applyLayoutEdit(snapshot, version, text)
    local editor = layoutEditor(snapshot, version)
    if not editor or type(text) ~= "string" or #text > 128 * 1024 then return false, "stale" end
    local path, before = snapshot.path, snapshot.text
    if text == before then
        local actual = observe(path)
        if actual and actual.version == version and actual.text == before then return true end
        return false, "stale"
    end

    -- The candidate is not the editor buffer yet. A rejected write must leave its revision alone.
    local cursor = editor.getSelectionEnd()
    local result = writeText(path, text, version)
    if not result then return false, "save_failed" end
    local publishedVersion
    if result.outcome == "committed" or result.outcome == "unchanged" then
        publishedVersion = committedVersion(result, path)
    elseif result.outcome ~= "partial" then
        local code = type(result.error) == "table" and tostring(result.error.code):upper()
        if code == "CONFLICT" then return false, "stale" end
        if code == "LOCK_REQUIRED" or code == "BUSY" then return false, "busy" end
        return false, "save_failed"
    end

    -- The writer can report a late failure after its atomic move, or another writer can
    -- replace a committed file before the editor refresh. Check the actual source first.
    local actual = observe(path)
    if not actual then
        if publishedVersion then return true, "refresh_pending", publishedVersion end
        return false, "save_failed"
    end
    if actual.text ~= text or (publishedVersion and actual.version ~= publishedVersion) then return false, "stale" end

    -- replaceText is one undo batch in LuaEditor. Keep the caret and the tab.
    local ok, refreshed = pcall(function()
        if layoutEditor(snapshot, version) ~= editor then return false end
        pcall(function()
            -- The editor's range replacement first deletes any active selection.
            editor.selectText(false)
            editor.replaceText(0, editor.getText().length(), text)
        end)
        local shown = editorText(editor)
        if shown == before then
            editor.setText(text)
            shown = editorText(editor)
        end
        Session.observeText(shown)
        return shown == text
    end)
    if not ok or not refreshed then
        -- Keep a stale save baseline if the editor failed to adopt the committed source.
        -- Auto-save must not be able to overwrite it with the old buffer.
        return true, "refresh_pending", actual.version
    end
    loadedText, diskVersion = text, actual.version
    saveFailed = false
    _M.refreshBufferState(text)
    pcall(function() editor.setSelection(math.min(cursor, editor.getText().length())) end)
    if result.outcome ~= "unchanged" then pcall(rememberPosition, path, editor) end
    return true
end

local function canonical(path)
    return tostring(File(path).getCanonicalPath())
end

--- A settings/Builder save can change the open init.lua while this Activity is paused.
--- Only update a clean buffer in its existing tab. A dirty buffer retains its old write version.
function _M.refreshCleanInit()
    local path = Session.current()
    if not path or not path:match("/init%.lua$") or loadedPath ~= path or not mLuaEditor then return false end
    if editorText(mLuaEditor) ~= loadedText then return false end
    local text, version = readFileForEdit(path)
    if text == nil then return false end
    if version == diskVersion then
        saveFailed = false
        _M.refreshBufferState(text)
        return true
    end
    local cursor = mLuaEditor.getSelectionEnd()
    if not bindFile(path, text, version) then return false end
    mLuaEditor.setSelection(math.min(cursor, mLuaEditor.getText().length()))
    return true
end

--- Called on the UI thread immediately before an AI write, after approval.
function _M.prepareExternalWrite(path, token)
    local current = Session.current()
    if not current or current == "" or not mLuaEditor or canonical(current) ~= canonical(path) then
        return nil
    end
    local saved = _M.save(current, nil, nil, token)
    if saved ~= true and saved ~= "same" then
        error("当前编辑器内容无法保存或与磁盘冲突，AI 写入未执行")
    end
    local snapshot = Session.identity(editorText(mLuaEditor))
    snapshot.text, snapshot.cursor, snapshot.diskVersion = editorText(mLuaEditor), mLuaEditor.getSelectionEnd(), diskVersion
    return snapshot
end

local function ensureTab(path)
    if not (TabUtil.Table[path] and TabUtil.Table[path].obj) then TabUtil.add(path, { select = false }) end
    assert(TabUtil.Table[path] and TabUtil.Table[path].obj, "无法打开重命名后的标签页: " .. path)
end

--- Reload without load()'s save/same-file shortcuts; protect manual input before rebinding.
function _M.finishExternalWrite(snapshot, target, force, expectedVersion)
    if not snapshot or not Session.isBinding(snapshot) then return true end
    if not force and editorText(mLuaEditor) ~= snapshot.text then
        return false, "AI 已修改磁盘文件，但编辑期间又有手动修改；已保留编辑器内容，请合并后再保存。"
    end
    target = target or snapshot.path
    local text, version = readFileForEdit(target)
    if text == nil then return false, "AI 已写入，但编辑器无法重新读取文件: " .. target end
    if expectedVersion and version ~= expectedVersion then
        return false, "刷新前磁盘版本已变化，已保留编辑器内容: " .. target, "version_changed"
    end
    local preserved, warning = preserveDraft(target, text)
    if not preserved then return false, warning end
    if target ~= snapshot.path then
        local ready, reason = withQuietTabs(ensureTab, target)
        if not ready then return false, tostring(reason) end
    end
    bindFile(target, text, version)
    Session.remember(target)
    if type(snapshot.cursor) == "number" then Session.setCursor(target, snapshot.cursor) end
    if target ~= snapshot.path then
        local ok, err = withQuietTabs(TabUtil.remove, snapshot.path)
        if not ok then return false, tostring(err) end
    end
    local selected, err = quietSelect(TabUtil.Table[target] and TabUtil.Table[target].obj)
    if not selected then return false, tostring(err) end
    pcall(function() mLuaEditor.setSelection(snapshot.cursor or 0) end)
    return true
end

function _M.reloadLayoutEdit(snapshot, publishedVersion, acceptNewer)
    if not Session.isBinding(snapshot) or type(publishedVersion) ~= "string" then
        return false, res.string.layout_helper_source_changed
    end
    -- A later editor change must be preserved as a draft, and a newer disk version
    -- may only be loaded by the user's separate confirmation.
    local expectedVersion = publishedVersion
    if acceptNewer then expectedVersion = nil end
    return _M.finishExternalWrite(snapshot, nil, true, expectedVersion)
end

local function within(path, root)
    return path == root or path:sub(1, #root + 1) == root .. "/"
end

function _M.prepareFileOperation(name, args, token)
    if not args or not args.path then return nil end
    local root = canonical(args.path):gsub("/+$", "")
    local destination = name == "rename_file" and args.new_path and canonical(args.new_path) or nil
    local snapshot = { tabs = {}, root = root, destination = destination,
        scope = ProjectContext.snapshot() }
    for path, tab in pairs(TabUtil.Table) do
        local normalized = canonical(path)
        if within(normalized, root) then
            snapshot.tabs[#snapshot.tabs + 1] = { path = path, tab = tab,
                target = destination and (destination .. normalized:sub(#root + 1)) or path }
        end
    end
    local current = Session.current()
    if current and current ~= "" and within(canonical(current), root) then
        snapshot.editor = _M.prepareExternalWrite(current, token)
        snapshot.target = destination and (destination .. canonical(current):sub(#root + 1)) or current
    end
    return snapshot
end

-- Recovery captures UI ownership without saving an old buffer over recovered data.
function _M.captureRecovery(effects)
    if not mLuaEditor then return nil, "editor_unavailable" end
    local scope = ProjectContext.snapshot()
    if effects.scopeId ~= scope.scopePath then return nil, "scope_stale" end
    local snapshot = { scope = scope, tabs = {}, recovery = true }
    for path, tab in pairs(TabUtil.Table) do
        snapshot.tabs[#snapshot.tabs + 1] = { path = path, tab = tab, target = path }
    end
    local current = Session.current()
    if current and current ~= "" then
        snapshot.editor = Session.identity(editorText(mLuaEditor))
        snapshot.editor.cursor = mLuaEditor.getSelectionEnd()
    end
    return snapshot
end

function _M.finishFileOperation(snapshot, effects)
    if not snapshot then return true end
    if not mLuaEditor then return false, "editor_unavailable" end
    if not ProjectContext.isCurrent(snapshot.scope, "project") then return true end
    if not effects or (effects.outcome ~= "committed" and effects.outcome ~= "partial") then return true end
    local recoveryWarning
    if effects.outcome == "partial" then
        local unknown = {}
        for _, item in ipairs(effects.unknownPaths or {}) do
            unknown[#unknown + 1] = tostring(item.path or "?")
        end
        recoveryWarning = "文件操作仅部分完成；请恢复文件历史后重新载入编辑器。"
        if #unknown > 0 then
            recoveryWarning = recoveryWarning .. " 无法确认的路径（保留当前内容）: " .. table.concat(unknown, ", ")
        end
    end
    local function withRecoveryWarning(reason)
        if reason and recoveryWarning then return reason .. "\n" .. recoveryWarning end
        return reason or recoveryWarning
    end
    local changes = effects.changes or {}
    local replayVersions = {}
    if snapshot.recovery then
        for _, change in ipairs(changes) do
            local ok, observed = pcall(function() return decode(storage().observe(change.path)) end)
            if not ok then return false, tostring(observed) end
            replayVersions[change] = observed and type(change.afterVersion) == "string"
                and observed.version == change.afterVersion and observed.kind == change.afterKind
        end
    end
    local function confirmed(change)
        return (effects.outcome ~= "partial" or change.verified == true)
            and (not snapshot.recovery or replayVersions[change])
    end
    local function unknown(path)
        for _, item in ipairs(effects.unknownPaths or {}) do
            if item.path and within(path, canonical(item.path):gsub("/+$", "")) then return true end
        end
    end
    local function affected(path)
        if not path then return end
        local normalized = canonical(path)
        if unknown(normalized) then return end
        for _, change in ipairs(changes) do
            local source = change.path and canonical(change.path):gsub("/+$", "")
            if confirmed(change) and source and within(normalized, source) then
                if change.afterKind == "missing" then
                    if change.kind == "rename" then
                        for _, other in ipairs(changes) do
                            if confirmed(other) and other.kind == "rename" and other.path and other ~= change
                                and other.from == change.from and other.to == change.to
                                and (other.afterKind == "file" or other.afterKind == "dir") then
                                local target = canonical(other.path) .. normalized:sub(#source + 1)
                                if not unknown(target) and File(target).isFile() then return target, "rename", other end
                            end
                        end
                        -- A missing source alone is not evidence that a rename can be shown as a deletion.
                        return nil, "unconfirmed_rename"
                    end
                    return nil, "delete"
                elseif change.afterKind == "file" or change.afterKind == "dir" then
                    return path, "write", change
                end
            end
        end
    end
    local function unconfirmedRename(path)
        return withRecoveryWarning("无法确认重命名后的文件，已保留编辑器和标签页: " .. path)
    end
    -- Resolve every tab move before changing the buffer or removing any tab.
    local tabChanges = {}
    for _, item in ipairs(snapshot.tabs) do
        if TabUtil.Table[item.path] == item.tab then
            local target, kind = affected(item.path)
            if kind == "unconfirmed_rename" then return false, unconfirmedRename(item.path) end
            if kind == "delete" or (kind == "rename" and target ~= item.path) then
                tabChanges[#tabChanges + 1] = {path = item.path, tab = item.tab, target = target}
            end
        end
    end
    local current = Session.current()
    local target, kind, publication = affected(current)
    if not kind and #tabChanges == 0 then return true, recoveryWarning end
    if kind == "unconfirmed_rename" then return false, unconfirmedRename(current) end
    if kind == "delete" then
        local preserved, warning = preserveDraft()
        if not preserved then return false, withRecoveryWarning(warning) end
        _M.enterEmptyState()
    elseif kind then
        -- A->B->A is a new binding and must keep its own cursor.
        local currentSnapshot = snapshot.editor
        if not Session.isBinding(currentSnapshot) then
            currentSnapshot = Session.identity(editorText(mLuaEditor))
            currentSnapshot.cursor = mLuaEditor.getSelectionEnd()
        end
        local expectedVersion = snapshot.recovery and publication.afterKind == "file" and publication.afterVersion or nil
        local refreshed, reason = _M.finishExternalWrite(currentSnapshot, target, true, expectedVersion)
        if not refreshed then return false, withRecoveryWarning(reason) end
    end
    local ok, err = withQuietTabs(function()
        for _, item in ipairs(tabChanges) do
            if TabUtil.Table[item.path] == item.tab then
                local target = item.target
                if target then
                    ensureTab(target)
                    local cursor = Session.cursor(item.path)
                    if cursor and Session.current() ~= target then Session.setCursor(target, cursor) end
                    Session.remember(target)
                end
                TabUtil.remove(item.path)
            end
        end
    end)
    if not ok then return false, withRecoveryWarning(tostring(err)) end
    current = Session.current()
    local selected, selectError = quietSelect(current and TabUtil.Table[current] and TabUtil.Table[current].obj)
    if not selected then return false, withRecoveryWarning(tostring(selectError)) end
    return true, recoveryWarning
end

function _M.reconcileExternal(...)
    return require("mods.editor.ExternalEdits").reconcile(...)
end

--- 从 SharedData 应用高亮 / 光标 / 换行 / 空白 / Tab（可重复调用，即时生效）
function _M.applyEditorPrefs(editor)
    editor = editor or mLuaEditor
    if not editor then return false end
    local data = this.sharedData

    editor.basewordColor = parseSharedColor(data, "BaseWord", Color.argb(255, 0x44, 0x77, 0xe0))
    editor.keywordColor = parseSharedColor(data, "KeyWord", Color.argb(255, 0xb4, 0x00, 0x2d))
    editor.stringColor = parseSharedColor(data, "String", Color.argb(255, 0xc2, 0x18, 0x5b))
    editor.userwordColor = parseSharedColor(data, "UserWord", Color.argb(255, 0x5c, 0x6b, 0xc0))
    editor.commentColor = parseSharedColor(data, "Comment", Color.argb(255, 0x71, 0x78, 0x7e))
    editor.globalColor = parseSharedColor(data, "Global", Color.argb(255, 0x68, 0x9f, 0x38))
    editor.localColor = parseSharedColor(data, "Local", Color.argb(255, 0xb4, 0xb4, 0x84))
    editor.upvalColor = parseSharedColor(data, "Upval", Color.argb(255, 0x80, 0x80, 0xc0))

    -- 自定义光标色默认关；关闭时不写（关闭后需重启才回到默认）
    if isSharedTruthy(this.getSharedData("editor_custom_caret", false)) then
        local dark = this.isNightMode and this.isNightMode()
        local caretKey = dark and "Caret_Dark" or "Caret_Light"
        local caretDefault = dark
            and Color.argb(255, 0x9e, 0xca, 0xff)
            or Color.argb(255, 0x15, 0x65, 0xc0)
        editor.setCaretColor(parseSharedColor(data, caretKey, caretDefault))
    end

    if editor.setWordWrap then
        editor.setWordWrap(isSharedTruthy(this.getSharedData("editor_word_wrap", false)))
    end
    if editor.setNonPrintingCharVisibility then
        editor.setNonPrintingCharVisibility(
            isSharedTruthy(this.getSharedData("editor_show_whitespace", false)))
    end
    if editor.setTabSpaces then
        local n = tonumber(this.getSharedData("editor_tab_spaces", 4)) or 4
        n = math.floor(n + 0.5)
        if n < 1 then n = 1 elseif n > 16 then n = 16 end
        editor.setTabSpaces(n)
    end

    Minimap.refresh(false)
    return true
end

--- 兼容旧名
function _M.setHighLight(view)
    _M.applyEditorPrefs(view)
end

--- 设置页改完后通知主界面立即重施（Main 的 pageName 为 MainActivity）
function _M.notifyPrefsChanged()
    pcall(function()
        local main = luajava.bindClass("com.androlua.LuaActivity").getActivity("MainActivity")
        if main then main.runFunc("onEditorPrefsChanged") end
    end)
end

function _M.init()
    Selection.init()
    initTab()
    _M.applyEditorPrefs(mLuaEditor)
    mLuaEditor.setTypeface(res.font.code)
    Minimap.refresh(true)
    Selection.install(mLuaEditor, function(view) return _M.toggleBlockComment(view) end)
    Completion.install(mLuaEditor)
end

local function savedEnough(result)
    return result == true or result == "same"
end

local function stayOn(path)
    _M.fromRecy = false
    if path and TabUtil.Table[path] then
        quietSelect(TabUtil.Table[path].obj)
    elseif mTab then
        withQuietTabs(function() mTab.selectTab(nil) end)
    end
end

function _M.load(path, expectedVersion)
    if not path or path == "" then return false, "file_failed" end
    -- Keep same-file buffers, except for a clean init.lua with a newer saved version.
    if Session.isCurrent(path) then
        _M.refreshCleanInit()
        if _M.fromRecy and TabUtil.Table[path] then
            quietSelect(TabUtil.Table[path].obj)
        end
        _M.fromRecy = false
        return not expectedVersion or expectedVersion == diskVersion
    end
    -- 先落盘当前缓冲区。拒绝覆盖时不切换，并把标签拨回去。
    local previous = Session.current()
    if previous and previous ~= "" then
        if not savedEnough(_M.save(previous)) then
            stayOn(previous)
            return false, "save_failed"
        end
    end
    local text, version = readFileForEdit(path)
    if text == nil or (expectedVersion and version ~= expectedVersion) then
        stayOn(previous)
        return false, "file_failed"
    end
    if not (TabUtil.Table[path] and TabUtil.Table[path].obj) then
        TabUtil.add(path, { select = false })
    end
    if not bindFile(path, text, version) then
        stayOn(previous)
        return false, "file_failed"
    end
    quietSelect(TabUtil.Table[path] and TabUtil.Table[path].obj)
    local cursor = Session.cursor(path)
    if type(cursor) == "number" then
        mLuaEditor.setSelection(cursor)
    end
    Session.remember(path)
    _M.fromRecy = false
    return true
end

return _M
