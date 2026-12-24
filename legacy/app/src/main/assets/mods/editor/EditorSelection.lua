--- 选中文本后的界面：类名提示、复制菜单和放大镜。
local SelectMain = require "mods.PreSelection.SelectMain"
local MagnifierManager = require "mods.utils.MagnifierManager"
local Minimap = require "mods.editor.EditorMinimap"
local Session = require "mods.editor.EditorSession"
local ActionMode = bindClass "androidx.appcompat.view.ActionMode"
local MotionEvent = bindClass "android.view.MotionEvent"
local _M = {}
local clipboardActionMode = nil
local analyseToken = 0

function _M.init()
    return SelectMain.init()
end

function _M.clearHints()
    analyseToken = analyseToken + 1
    local bar = select_hint_bar or ps_bar
    if not bar then return end
    SelectMain.allMoveView(bar)
    local parent = bar.getParent()
    if parent then parent.setVisibility(8) end
end

function _M.javaClassAnalyse(view, status)
    if view ~= mLuaEditor then return end
    _M.clearHints()
    local bar = select_hint_bar or ps_bar
    if not bar or not status or not Session.current() then return end
    local first, last = view.getSelectionStart(), view.getSelectionEnd()
    local sora = view.caretOffset
    -- Do not copy a large selection or queue one class lookup per drag event.
    if sora and (first == last or last - first > 128 or view.hasComposingText()) then return end
    local token, binding = analyseToken, Session.identity()
    local function current()
        return token == analyseToken and view == mLuaEditor and Session.isBinding(binding)
            and Session.identity().bufferRevision == binding.bufferRevision
            and view.getSelectionStart() == first and view.getSelectionEnd() == last
            and not (sora and view.hasComposingText())
    end
    local function lookup()
        if not current() then return end
        local text = view.getSelectedText()
        if not text or text == "" or (sora and not text:match("^[%a_$][%w_$]*$")) then return end
        local function valid()
            return current() and view.getSelectedText() == text
        end
        SelectMain.new(text, function(content)
            if not valid() then return end
            if type(content) ~= "table" then
                print("error:" .. tostring(content))
                return
            end
            local classList = content[text] or {}
            local parent = bar.getParent()
            if next(classList) and parent then parent.setVisibility(0) end
            for _, name in ipairs(classList) do
                SelectMain.addView(name, view, nil, bar, valid)
            end
        end)
    end
    if sora then view.postDelayed(lookup, 100) else lookup() end
end

local function commentEnabled()
    local value = this.getSharedData("editor_actionmode_comment", true)
    return value == true or value == "true" or value == 1
end

function _M.applySoraComment(editor, toggleBlockComment)
    local function action()
        if editor == mLuaEditor and Session.current() and commentEnabled()
            and editor.isSelectText() and not editor.hasComposingText() then
            toggleBlockComment(editor)
        end
    end
    editor.setCommentAction(res.string.block_comment, commentEnabled() and action or nil)
end

local function magnifierEnabled()
    local value = this.getSharedData("editor_magnifier", true)
    return value == true or value == "true" or value == 1
end

local function actionMode(view, toggleBlockComment)
    return ActionMode.Callback {
        onCreateActionMode = function(mode, menu)
            clipboardActionMode = mode
            mode.setTitle(android.R.string.selectTextMode)
            local array = activity.getTheme().obtainStyledAttributes({
                android.R.attr.actionModeSelectAllDrawable,
                android.R.attr.actionModeCutDrawable,
                android.R.attr.actionModeCopyDrawable,
                android.R.attr.actionModePasteDrawable
            })
            menu.add(0, 0, 0, android.R.string.selectAll)
                .setShowAsAction(2)
                .setIcon(array.getResourceId(0, 0))
            menu.add(0, 1, 0, android.R.string.cut)
                .setShowAsAction(2)
                .setIcon(array.getResourceId(1, 0))
            menu.add(0, 2, 0, android.R.string.copy)
                .setShowAsAction(2)
                .setIcon(array.getResourceId(2, 0))
            menu.add(0, 3, 0, android.R.string.paste)
                .setShowAsAction(2)
                .setIcon(array.getResourceId(3, 0))
            if commentEnabled() then
                local commentItem = menu.add(0, 4, 0, res.string.block_comment)
                commentItem.setShowAsAction(2)
                commentItem.setIcon(res.drawable("ic_block_comment"))
            end
            array.recycle()
            return true
        end,
        onPrepareActionMode = function()
            return false
        end,
        onActionItemClicked = function(mode, item)
            local id = item.getItemId()
            if id == 0 then
                view.selectAll()
            elseif id == 1 then
                view.cut()
                mode.finish()
            elseif id == 2 then
                view.copy()
                mode.finish()
            elseif id == 3 then
                view.paste()
                mode.finish()
            elseif id == 4 then
                toggleBlockComment(view)
                mode.finish()
            end
            return true
        end,
        onDestroyActionMode = function()
            view.selectText(false)
            clipboardActionMode = nil
        end,
    }
end

function _M.install(editor, toggleBlockComment)
    if editor.caretOffset then
        editor.setSelectionListener(function()
            if editor ~= mLuaEditor then return end
            _M.javaClassAnalyse(editor, editor.isSelectText())
            Minimap.syncSelection()
        end)
        return
    end
    MagnifierManager.initMagnifier(editor)
    editor.OnSelectionChangedListener = function(status)
        if editor ~= mLuaEditor then return end
        _M.javaClassAnalyse(editor, status)
        if not clipboardActionMode and status then
            activity.startSupportActionMode(actionMode(editor, toggleBlockComment))
            MagnifierManager.Available = magnifierEnabled()
        elseif clipboardActionMode and not status then
            clipboardActionMode.finish()
            clipboardActionMode = nil
            MagnifierManager.hide()
            MagnifierManager.Available = false
        end
        Minimap.syncSelection()
    end
    editor.setOnTouchListener(function(view, event)
        if MagnifierManager.Available == true and magnifierEnabled() then
            local action = event.action
            if action == MotionEvent.ACTION_DOWN or action == MotionEvent.ACTION_MOVE then
                local relativeCaretX = view.getCaretX() - view.getScrollX()
                local relativeCaretY = view.getCaretY() - view.getScrollY()
                local x = event.getX()
                local y = event.getY()
                if MagnifierManager.isNearChar(view, relativeCaretX, relativeCaretY, x, y) then
                    MagnifierManager.show(view, relativeCaretX, relativeCaretY, x, y)
                else
                    MagnifierManager.hide()
                end
            elseif action == MotionEvent.ACTION_CANCEL or action == MotionEvent.ACTION_UP then
                MagnifierManager.hide()
            end
        end
        Minimap.onTouch(event)
        return false
    end)
end

return _M