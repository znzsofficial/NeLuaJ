local Context = require "mods.project.ProjectContext"
local normalize, contains = Context.normalize, Context.contains
local MAX_EXPANSION = 64
local EMPTY = {}

local function prefix(path)
    return path == "/" and path or path .. "/"
end

local function visibleRelative(path)
    return path ~= "" and path:sub(1, 1) ~= "." and not path:find("/.", 1, true)
end

-- Each directory gets only its own restore hints. A successful listing discards
-- hints for absent children; a saved deep path also opens its ancestors.
local function restoreHints(paths)
    local hints, count = {}, 0
    if type(paths) ~= "table" then return hints end
    for index, path in ipairs(paths) do
        if index > MAX_EXPANSION then break end
        if type(path) == "string" and path:sub(1, 1) ~= "/" and not ("/" .. path .. "/"):find("/../", 1, true) then
            path = normalize(path)
            if visibleRelative(path) then
                local level = hints
                for name in path:gmatch("[^/]+") do
                    if not level[name] then
                        level[name] = {}
                        count = count + 1
                        if count == MAX_EXPANSION then return hints end
                    end
                    level = level[name]
                end
            end
        end
    end
    return hints
end

-- A workspace can be saved before deferred reads finish. Export pending restore
-- paths for open branches until a successful listing validates them.
local function appendRestore(paths, hints, parent)
    if not hints or #paths >= MAX_EXPANSION then return end
    local names = {}
    for name in pairs(hints) do names[#names + 1] = name end
    table.sort(names)
    for _, name in ipairs(names) do
        if #paths >= MAX_EXPANSION then break end
        local path = parent .. name
        paths[#paths + 1] = path
        appendRestore(paths, hints[name], path .. "/")
    end
end

local function acceptEntries(listing, entries, mode)
    listing.failed = type(entries) ~= "table"
    if listing.failed then return end -- Keep the last successful rows on failure.
    if mode == "directory" then
        listing.entries, listing.empty = entries, true
        for _, entry in ipairs(entries) do
            if not entry.is_up then
                listing.empty = false
                break
            end
        end
        return
    end

    local items, byName = {}, {}
    local previous, hints = listing.byName or EMPTY, listing.restore or EMPTY
    local parent = prefix(listing.path)
    for _, entry in ipairs(entries) do
        local path = normalize(entry.path)
        local name = path:sub(#parent + 1)
        if not entry.is_up and path:sub(1, #parent) == parent
            and visibleRelative(name) and not name:find("/", 1, true) and not byName[name] then
            local item = { entry = entry, path = path }
            if entry.isDirectory then
                local old = previous[name]
                item.branch = old and old.branch or {
                    path = path, expanded = hints[name] ~= nil, restore = hints[name],
                }
            end
            items[#items + 1], byName[name] = item, item
        end
    end
    listing.entries, listing.byName, listing.restore = items, byName, nil
    listing.empty = #items == 0
end

local function status(listing)
    if listing.failed and not listing.loading then return "failed" end
    if listing.empty then return "empty" end
end

local function snapshot(view, revealPath, revealMissing)
    local root = view.listing
    local active = view.active
    local slowListing = active and active.slow and active.listing
    local rows, folders, expansion = {}, {}, {}
    local result = {
        mode = view.mode, directory = view.directory, root = view.root,
        rows = rows, status = status(root), loading = root.loading == true,
        skeleton = slowListing == root, revealMissing = revealMissing,
    }
    local nextRead = root.loading and root or nil
    if view.mode == "directory" then
        for index, entry in ipairs(root.entries or EMPTY) do rows[index] = entry end
        return result, nextRead
    end

    -- Walk only open branches, in scanner order. The first loading listing is
    -- the next read, so a refresh revalidates parents before their children.
    local stack = { { entries = root.entries or EMPTY, index = 1 } }
    local projectPrefix = prefix(view.root)
    appendRestore(expansion, root.restore, "")
    while #stack > 0 do
        local frame = stack[#stack]
        local item = frame.entries[frame.index]
        if not item then
            stack[#stack] = nil
        else
            frame.index = frame.index + 1
            local row, branch = {}, item.branch
            for key, value in pairs(item.entry) do row[key] = value end
            row.path, row.depth = item.path, #stack - 1
            if branch then
                folders[item.path] = branch
                row.expanded = branch.expanded
            end
            rows[#rows + 1] = row
            if item.path == revealPath then result.revealIndex = #rows end

            if branch and branch.expanded then
                if #expansion < MAX_EXPANSION then
                    local relative = item.path:sub(#projectPrefix + 1)
                    expansion[#expansion + 1] = relative
                    appendRestore(expansion, branch.restore, relative .. "/")
                end
                if branch.revision ~= view.revision then branch.loading = true end
                if branch.loading and not nextRead then nextRead = branch end
                local branchStatus = status(branch)
                if branchStatus or slowListing == branch then
                    rows[#rows + 1] = {
                        kind = branchStatus and "status" or "skeleton", status = branchStatus,
                        path = item.path, depth = #stack,
                    }
                end
                if branch.entries then stack[#stack + 1] = { entries = branch.entries, index = 1 } end
            end
        end
    end
    view.folders, view.expansion = folders, expansion
    return result, nextRead
end

local function advanceReveal(view)
    local reveal = view.reveal
    if not reveal then return end
    local listing = view.listing
    for index, part in ipairs(reveal.parts) do
        local last = index == #reveal.parts
        local item = not listing.failed and listing.byName and listing.byName[part]
        if listing.loading or listing.revision ~= view.revision or not item or not (last or item.branch) then
            -- A cached miss can be stale. Request or join one read per listing
            -- before reporting a miss or a failed ancestor.
            if not listing.loading and reveal.checked[listing] then break end
            listing.loading, reveal.checked[listing] = true, true
            return nil, nil, listing
        end
        if last then
            view.reveal = nil
            return item.path
        end
        listing = item.branch
        if not listing.expanded then listing.loading = true end
        listing.expanded = true
    end
    view.reveal = nil
    return nil, true
end

local function cancelRead(view)
    local request = view and view.active
    if not request then return end
    view.active, request.cancelled = nil, true
    if request.cancelDelay then pcall(request.cancelDelay) end
    if request.cancel then pcall(request.cancel) end
end

local function new(options)
    local browser, read, changed = {}, options.read, options.changed
    local delaySkeleton = options.delaySkeleton
    local current, disposed, updating, dirty

    local function update()
        dirty = true
        if updating then return end
        updating = true
        -- Readers can complete inline. Drain those completions without growing
        -- the stack or letting a changed callback start a stale read.
        while dirty do
            dirty = false
            local view = current
            if view then
                local path, missing, revealRead = advanceReveal(view)
                local result, nextRead = snapshot(view, path, missing)
                changed(result)
                local listing = revealRead or nextRead
                if current == view and not dirty and listing and not view.active then
                    local request = { listing = listing }
                    view.active = request
                    local function done(entries)
                        if current ~= view or view.active ~= request then return end
                        view.active, listing.loading = nil, nil
                        if request.cancelDelay then pcall(request.cancelDelay) end
                        listing.revision = view.revision
                        acceptEntries(listing, entries, view.mode)
                        update()
                    end
                    local treeRoot = view.mode == "tree" and view.root or nil
                    local ok, cancel = pcall(read, listing.path, treeRoot, done)
                    if not ok then
                        done(nil)
                    elseif type(cancel) == "function" then
                        if request.cancelled then
                            pcall(cancel) -- The reader reentered before returning its cancellation hook.
                        elseif view.active == request then
                            request.cancel = cancel
                        end
                    end
                    -- Only a read without a previous successful listing gets a placeholder.
                    -- Start its delay once it begins, not while it is queued behind another branch.
                    if delaySkeleton and current == view and view.active == request and not listing.entries then
                        request.cancelDelay = delaySkeleton(function()
                            if current ~= view or view.active ~= request or request.slow then return end
                            request.cancelDelay, request.slow = nil, true
                            update()
                        end)
                    end
                end
            end
        end
        updating = false
    end

    function browser.show(directory, projectRoot, mode, expanded)
        if disposed then return false end
        directory, projectRoot = normalize(directory), normalize(projectRoot)
        if projectRoot == "" then projectRoot = nil end
        mode = mode == "tree" and projectRoot and "tree" or "directory"
        if current and current.mode == mode and current.root == projectRoot
            and (mode == "tree" or current.directory == directory) then
            if current.directory ~= directory then
                current.directory = directory
                update()
            end
            return false
        end

        local previous = current
        current = {
            mode = mode, directory = directory, root = projectRoot,
            listing = {
                path = mode == "tree" and projectRoot or directory,
                loading = true, restore = mode == "tree" and restoreHints(expanded) or nil,
            },
            folders = {}, expansion = {}, revision = 0,
        }
        cancelRead(previous)
        update()
        return true
    end

    function browser.expansion()
        local paths = {}
        if current then
            for index, path in ipairs(current.expansion) do paths[index] = path end
        end
        return paths
    end

    function browser.refresh()
        local view = current
        if not view then return false end
        view.reveal = nil
        -- Invalidate cached descendants without listing a collapsed branch.
        view.revision = view.revision + 1
        view.listing.loading = true
        cancelRead(view)
        update()
        return true
    end

    function browser.toggle(path)
        local view = current
        path = normalize(path)
        local branch = view and view.folders[path]
        if not branch then return false end
        branch.expanded = not branch.expanded
        if branch.expanded then
            branch.loading = true
        else
            -- Keep warm rows, but revalidate all open descendants after reopening.
            local subtree = prefix(path)
            for child, listing in pairs(view.folders) do
                if child == path or child:sub(1, #subtree) == subtree then
                    listing.loading, listing.revision = nil, nil
                end
            end
            if view.reveal and contains(view.reveal.path, path) then view.reveal = nil end
            if view.active and contains(view.active.listing.path, path) then cancelRead(view) end
        end
        update()
        return true
    end

    function browser.retry(path)
        local view = current
        if not view then return false end
        path = normalize(path or view.listing.path)
        local listing = path == view.listing.path and view.listing or view.folders[path]
        if not listing or listing.expanded == false or not listing.failed or listing.loading then return false end
        listing.loading = true
        update()
        return true
    end

    function browser.reveal(path)
        local view = current
        path = normalize(path)
        if not view or view.mode ~= "tree" or path == view.root or not contains(path, view.root) then return false end
        local relative = path:sub(#prefix(view.root) + 1)
        if not visibleRelative(relative) then return false end
        if view.reveal and view.reveal.path == path then return true end
        local parts = {}
        for name in relative:gmatch("[^/]+") do parts[#parts + 1] = name end
        view.reveal = { path = path, parts = parts, checked = {} }
        update()
        return true
    end

    function browser.cancelReveal()
        -- The directory read may still populate an open branch; it must not scroll.
        if current then current.reveal = nil end
    end

    function browser.dispose()
        local previous = current
        current, disposed = nil, true
        cancelRead(previous)
    end

    return browser
end

return { new = new }
