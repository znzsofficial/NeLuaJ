-- Versioned source and history. Rendering decides whether a candidate can be installed.
local M = {}

function M.new(snapshot)
    local editor = snapshot.editor
    local original = { text = snapshot.text, steps = {} }
    local history, cursor = { original }, 1
    local document = {}

    local function apply(text, step)
        local result
        if step.kind == "add" then
            result = editor.insertChild(text, step.path, step.className)
        elseif step.kind == "remove" then
            result = editor.removeChild(text, step.path)
        elseif step.kind == "move" then
            result = editor.moveChild(text, step.path, step.direction)
        else
            result = editor.edit(text, step.path, step.key, step.after)
        end
        if not result or not result.ok or type(result.text) ~= "string" then
            error(result and result.error or "Unable to edit layout source", 0)
        end
        return result.text, result.path
    end

    local function replay(steps)
        local text = original.text
        for _, step in ipairs(steps) do text = apply(text, step) end
        return text
    end

    function document.current() return history[cursor] end
    function document.target(offset) return history[cursor + offset] end
    function document.travel(offset) cursor = cursor + offset end

    function document.push(candidate)
        for i = #history, cursor + 1, -1 do history[i] = nil end
        cursor = cursor + 1
        history[cursor] = candidate
    end

    function document.candidate(operations)
        local current = history[cursor]
        local steps = {}
        for i, step in ipairs(current.steps) do steps[i] = step end
        local text, focus = current.text, nil
        for _, step in ipairs(operations) do
            if step.kind == "property" then
                local index
                for i = #steps, 1, -1 do
                    local old = steps[i]
                    if old.kind ~= "property" then break end
                    if old.path == step.path and old.key == step.key then index = i; break end
                end
                if index then step.before = steps[index].before end
                if step.before == step.after then
                    if index then table.remove(steps, index); text = replay(steps) end
                else
                    steps[index or #steps + 1] = step
                    text = index and replay(steps) or apply(text, step)
                end
            else
                text, focus = apply(text, step)
                steps[#steps + 1] = step
            end
        end
        return { text = text, steps = steps }, focus
    end

    function document.getDraft()
        local first, last = math.max(1, cursor - 6), math.min(#history, cursor + 4)
        local records = {}
        local diagnostics = {}
        for i = first, last do
            records[#records + 1] = history[i].steps
            diagnostics[#records] = history[i].diagnostics or {}
        end
        local current = history[cursor]
        return { version = snapshot.version, text = current.text, dirty = current.text ~= original.text,
            history = records, cursor = cursor - first + 1, diagnostics = diagnostics }
    end

    function document.prepareDraft(draft)
        local records, at = draft.history, draft.cursor
        assert(type(records) == "table" and #records > 0 and #records <= 11 and type(at) == "number"
            and at % 1 == 0 and at >= 1 and at <= #records, "Invalid layout history")
        local restored = {}
        for i, record in ipairs(records) do
            assert(type(record) == "table", "Invalid layout history")
            local steps = {}
            for j, step in ipairs(record) do
                assert(type(step) == "table" and type(step.path) == "string", "Invalid layout edit")
                -- Previous drafts contained only scalar property changes.
                local kind = step.kind or "property"
                if kind == "property" then
                    local value = step.after
                    assert(type(step.key) == "string" and (value == nil or type(value) == "string"
                        or type(value) == "boolean" or type(value) == "number"), "Invalid layout property")
                elseif kind == "add" then
                    assert(M.widgets[step.className], "Unknown layout widget")
                elseif kind == "move" then
                    assert(step.direction == -1 or step.direction == 1, "Invalid layout move")
                else
                    assert(kind == "remove", "Unknown layout edit")
                end
                step.kind = kind
                steps[j] = step
            end
            if #steps == 0 then restored[i] = original
            else
                local diagnostics = type(draft.diagnostics) == "table" and draft.diagnostics[i]
                restored[i] = { steps = steps, diagnostics = type(diagnostics) == "table" and diagnostics or nil }
            end
        end
        if #restored[1].steps > 0 then
            table.insert(restored, 1, original)
            at = at + 1
        end
        return restored, at
    end

    function document.resolve(candidate)
        candidate.text = candidate.text or replay(candidate.steps)
        return candidate
    end

    function document.restore(restored, at) history, cursor = restored, at end
    return document
end

M.widgetClasses = {
    "android.widget.LinearLayout",
    "android.widget.FrameLayout",
    "android.widget.RelativeLayout",
    "android.widget.ScrollView",
    "android.widget.AbsoluteLayout",
    "android.widget.TextView",
    "android.widget.EditText",
    "android.widget.ImageView",
    "android.widget.Button",
    "android.widget.CheckBox",
    "com.google.android.material.button.MaterialButton",
    "com.google.android.material.textview.MaterialTextView",
    "com.google.android.material.materialswitch.MaterialSwitch",
}
M.widgets = {}
for _, name in ipairs(M.widgetClasses) do M.widgets[name] = true end

return M
