-- All positions are zero-based UTF-16 offsets. Selection ends are exclusive.
-- Only the adapter knows about LuaEditor's EOF, range lengths and native undo batches.
local M = {}

local function new(view, session, onEdit, sora)
    local editor = {}
    local listening, pending, disposed = false, false, false

    function editor.listen()
        if disposed or listening or not view.setBufferEditListener then return end
        listening = true
        view.setBufferEditListener(function()
            if not listening or not session.current() then return end
            session.invalidateBuffer()
            pending = true
        end)
    end

    function editor.dispose()
        if disposed then return end
        disposed = true
        if listening then
            listening, pending = false, false
            view.setBufferEditListener(nil)
        end
        if sora then view.disposePane() end
    end

    -- TextWarrior takes a length. Sora Content takes an exclusive end.
    local function slice(document, start, length)
        return tostring(document.subSequence(start, sora and start + length or length))
    end

    function editor.text()
        local doc = view.getText()
        if not doc then return "" end
        if not sora and doc.subSequence then return tostring(doc.subSequence(0, doc.length())) end
        return tostring(doc.toString())
    end

    -- The caller owns binding changes, save baselines and observing the new revision.
    function editor.loadText(text)
        view.setText(text)
        pending = false
    end

    function editor.selectionEnd()
        return view.getSelectionEnd()
    end

    function editor.caret()
        if sora then return view.caretOffset() end
        return view.getCaretPosition()
    end

    function editor.selection()
        local a, b = view.getSelectionStart(), view.getSelectionEnd()
        if a > b then return b, a end
        return a, b
    end

    function editor.setSelection(first, last)
        local size = view.getText().length()
        first = math.max(0, math.min(first, size))
        last = last and math.max(0, math.min(last, size)) or first
        if sora then
            view.selectOffsets(first, last)
        elseif first == last then
            if view.selectText then view.selectText(false) end
            view.setSelection(first)
        else
            view.setSelection(math.min(first, last), math.abs(last - first))
        end
    end

    function editor.snapshot()
        local text = editor.text()
        local snapshot = session.identity(text)
        snapshot.text, snapshot.caret = text, editor.caret()
        snapshot.selectionStart, snapshot.selectionEnd = editor.selection()
        return snapshot
    end

    function editor.isCurrent(snapshot)
        if disposed or not session.isBinding(snapshot) or snapshot.caret ~= editor.caret() then return false end
        local first, last = editor.selection()
        if snapshot.selectionStart ~= first or snapshot.selectionEnd ~= last then return false end
        local text = editor.text()
        return session.observeText(text) == snapshot.bufferRevision and snapshot.text == text
    end

    -- Completion polls only a small suffix until it has a candidate.
    function editor.prefix(limit, maxSize)
        local at, doc = editor.caret(), view.getText()
        local size = doc.length()
        if at < 2 or at > size or size > maxSize then return end
        local length = math.min(at, limit)
        return at, size, slice(doc, at - length, length)
    end

    -- Keep the native undo entry if possible. Never retry over a partial replacement.
    function editor.applyCommitted(before, text)
        if disposed then return false end
        pcall(function()
            if sora then
                view.replaceOffsets(0, view.getText().length(), text)
            else
                view.selectText(false)
                view.replaceText(0, view.getText().length(), text)
            end
        end)
        local shown = editor.text()
        if shown == before then
            editor.loadText(text)
            shown = editor.text()
        end
        session.observeText(shown)
        return shown == text
    end

    local function edited(fromInput)
        pending = false
        local text = editor.text()
        session.observeText(text)
        if onEdit then onEdit(text, fromInput) end
        return text
    end

    -- Share the existing editor tick with completion and search. A dirty flag
    -- stays true until save, so only use it as a fallback on older hosts.
    function editor.flushChanges(deferText)
        if disposed then return end
        -- The native listener has already invalidated the revision. Sora needs
        -- no dirty-flag comparison. Read the new text only when a consumer asks.
        if sora and pending and deferText then
            pending = false
            if onEdit then onEdit(nil, true) end
            return
        end
        if pending or (not listening and view.isEdited and view.isEdited()) then
            return edited(true)
        end
    end

    if sora then
        function editor.moduleDiagnostics(source, items, titleFormat, messageFormat)
            if disposed then return end
            if not items then return view.clearModuleDiagnostics() end
            view.setModuleDiagnostics(source, items, titleFormat, messageFormat)
        end
    end

    function editor.checkSyntax(report)
        if disposed then return end
        if not sora then return report(true, view.getError()) end
        local binding = session.identity()
        view.checkSyntax(function()
            if not disposed and session.isBinding(binding) then
                local items = view.syntaxProblems and view.syntaxProblems()
                local revision = session.identity().bufferRevision
                report(view.hasSyntaxResult(), view.getError(), items, function(index)
                    if disposed or not session.isBinding(binding) or
                        session.identity().bufferRevision ~= revision then return false end
                    local item = items and items[index]
                    if not item then return false end
                    editor.setSelection(item.offset)
                    return true
                end)
            end
        end)
    end

    function editor.format(rejected)
        if disposed then return false end
        if sora then
            if not rejected then return false end
            local binding = session.identity()
            view.formatLua(function()
                if not disposed and session.isBinding(binding) then rejected() end
            end)
            return true
        end
        view.format()
        -- TextWarrior formats via the document directly, outside the input controller.
        view.setEdited(true)
        edited()
        return true
    end

    function editor.undo()
        view.undo()
        edited()
    end

    function editor.redo()
        view.redo()
        edited()
    end

    function editor.replace(binding, original, start, length, replacement, caret, last)
        if disposed or not session.isBinding(binding) then return false, "stale" end
        local current = editor.text()
        if current ~= original or session.observeText(current) ~= binding.bufferRevision then return false, "stale" end
        local document = view.getText()
        local size = document.length()
        if start < 0 or length < 0 or start % 1 ~= 0 or length % 1 ~= 0 or start + length > size then
            return false, "range"
        end
        local selected = slice(document, start, length)
        if sora then
            if selected ~= replacement then
                -- A single Content.replace owns the native undo action. The pane
                -- rejects boundaries inside a surrogate pair or CRLF.
                local ok, applied = pcall(function()
                    return view.replaceOffsets(start, start + length, replacement)
                end)
                if not ok then return false, "editor" end
                if not applied then return false, "range" end
                edited()
            end
            editor.setSelection(caret, last)
            if view.notifyIMEExternalCursorChange then view.notifyIMEExternalCursorChange() end
            return true
        end
        if selected ~= replacement then
            -- The native undo stack can merge adjacent timed deletes across batches.
            -- A separate timestamp keeps this edit apart from preceding and subsequent typing.
            local isolated = luajava.bindClass("java.lang.Long").MIN_VALUE
            local chars = luajava.newInstance("java.lang.String", replacement).toCharArray()
            view.selectText(false)
            view.moveCaret(start) -- finish IME composition before changing document length
            if not session.isBinding(binding) or editor.text() ~= original then return false, "stale" end
            if document.isBatchEdit() then document.endBatchEdit() end
            document.beginBatchEdit()
            local ok = pcall(function()
                if length > 0 then document.deleteAt(start, length, isolated) end
                if replacement ~= "" then document.insertBefore(chars, start, isolated) end
            end)
            document.endBatchEdit()
            if not ok then
                if editor.text() ~= original then view.undo() end
                return false, "editor"
            end
            view.setEdited(true)
            view.respan()
            view.invalidate()
            edited()
        end
        view.selectText(false)
        view.moveCaret(math.max(0, math.min(caret, view.getText().length())))
        return true
    end

    return editor
end

function M.luaEditor(view, session, onEdit)
    return new(view, session, onEdit, false)
end

function M.sora(view, session, onEdit)
    return new(view, session, onEdit, true)
end

return M
