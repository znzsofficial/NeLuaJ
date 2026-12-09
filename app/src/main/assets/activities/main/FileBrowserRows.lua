local M = {}

function M.key(row)
    if row.kind == "skeleton" then return "skeleton:" .. (row.slot or 1) .. ":" .. row.path end
    if row.kind == "status" then return "status:" .. row.path end
    if row.is_up then return "up:" .. row.path end
    return (row.isDirectory and "directory:" or "file:") .. row.path
end

local function same(left, right)
    return left == right or (left.file_name == right.file_name and left.img == right.img
        and left.iconRevision == right.iconRevision
        and left.openAction == right.openAction and left.depth == right.depth
        and left.expanded == right.expanded and left.status == right.status)
end

-- The scanner keeps siblings in order; opening a branch splices its descendants
-- between two existing rows. Keep those anchors and update just the gaps and
-- changed bindings. A key that moved before an anchor is removed and reinserted.
-- The adapter already exposes the new rows when it dispatches these updates.
function M.dispatch(adapter, previous, rows)
    local oldPositions = {}
    for index, row in ipairs(previous) do oldPositions[M.key(row)] = index end

    local function replace(position, removed, inserted)
        if removed > 0 then adapter.notifyItemRangeRemoved(position, removed) end
        if inserted > 0 then adapter.notifyItemRangeInserted(position, inserted) end
    end

    local oldStart, newStart = 1, 1
    for index, row in ipairs(rows) do
        local oldIndex = oldPositions[M.key(row)]
        if oldIndex and oldIndex >= oldStart then
            replace(newStart - 1, oldIndex - oldStart, index - newStart)
            if not same(previous[oldIndex], row) then adapter.notifyItemChanged(index - 1) end
            oldStart, newStart = oldIndex + 1, index + 1
        end
    end
    replace(newStart - 1, #previous + 1 - oldStart, #rows + 1 - newStart)
end

return M
