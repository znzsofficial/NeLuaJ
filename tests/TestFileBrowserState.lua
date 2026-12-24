local ASSETS = ASSETS or "legacy/app/src/main/assets/"
package.path = ASSETS .. "?.lua;" .. package.path
local State = require "activities.main.FileBrowserState"

local function entry(path, isDirectory)
    return {
        path = path, file_name = path:match("[^/]+$") or path,
        img = isDirectory and "folder" or "file_code", isDirectory = isDirectory == true,
        openAction = not isDirectory and "editor" or nil,
    }
end

local function deferred()
    local reads, events, delays = {}, {}, {}
    local browser = State.new {
        read = function(path, root, done)
            local request = { path = path, root = root, done = done, cancels = 0 }
            reads[#reads + 1] = request
            return function()
                request.cancels = request.cancels + 1
                done(nil) -- Cancellation may synchronously deliver a result.
            end
        end,
        changed = function(snapshot) events[#events + 1] = snapshot end,
        delaySkeleton = function(run)
            local delay = { run = run, cancels = 0 }
            delays[#delays + 1] = delay
            return function() delay.cancels = delay.cancels + 1 end
        end,
    }
    local function latest() return events[#events] end
    local function readAt(index, path, root)
        local request = assert(reads[index], "missing read for " .. path)
        assert(request.path == path and request.root == root, "unexpected read: " .. request.path)
        return request.done
    end
    return browser, reads, events, latest, readAt, delays
end

local function row(snapshot, path, kind)
    for _, item in ipairs(snapshot.rows) do
        if item.path == path and item.kind == kind then return item end
    end
end

local function revealEvents(events)
    local found, missed = 0, 0
    for _, event in ipairs(events) do
        if event.revealIndex then found = found + 1 end
        if event.revealMissing then missed = missed + 1 end
    end
    return found, missed
end

do
    local browser, reads, events, latest, readAt = deferred()
    local up, file = entry("/", true), entry("/files/main.lua")
    up.is_up = true
    assert(browser.show("/files/.", nil, "tree"))
    assert(latest().mode == "directory" and latest().root == nil and latest().directory == "/files")
    assert(latest().loading and not latest().status and #latest().rows == 0)
    assert(not browser.show("/files/", nil, "directory") and #reads == 1 and #events == 1)
    local done = readAt(1, "/files", nil)
    done({ up })
    assert(latest().status == "empty" and #latest().rows == 1 and latest().rows[1].is_up)
    done({ file })
    assert(#events == 2, "a read can complete only once")
    assert(browser.refresh())
    readAt(2, "/files", nil)({ up, file })
    assert(latest().status == nil and latest().rows[2].openAction == "editor")
    assert(browser.refresh())
    readAt(3, "/files", nil)(nil)
    assert(latest().status == "failed" and #latest().rows == 2, "failure keeps last good directory rows")
    assert(not browser.retry("/elsewhere") and browser.retry())
    assert(not browser.retry() and #reads == 4)
    readAt(4, "/files", nil)({})
    assert(latest().status == "empty" and #latest().rows == 0)
    assert(not browser.toggle("/files") and not browser.reveal(file.path))
end
print("PASS directory fallback, parent-only empty state, refresh failure, and retry")

do
    local browser, reads, _, latest, readAt, delays = deferred()
    local a, b, nested = entry("/p/a", true), entry("/p/b", true), entry("/p/a/nested", true)
    local file = entry("/p/a/file.lua")
    local up = entry("/", true)
    up.is_up = true
    local rootEntries = { a, b, up, entry("/p-other/leak.lua"), entry("/p/b/non-child.lua"), entry("/p/.hidden") }
    assert(browser.show("/p", "/p/", "tree"))
    readAt(1, "/p", "/p")(rootEntries)
    assert(#reads == 1 and #latest().rows == 2 and latest().status == nil)
    assert(latest().rows[1] ~= a and latest().rows[1].depth == 0 and latest().rows[1].expanded == false)
    assert(a.depth == nil and a.expanded == nil and #rootEntries == 6)
    assert(not browser.toggle("/p") and not browser.toggle("/p-other/leak.lua"))
    assert(browser.toggle("/p/a/./"))
    assert(not row(latest(), a.path, "status") and not row(latest(), a.path, "skeleton"))
    delays[2].run()
    assert(row(latest(), a.path, "skeleton").depth == 1 and not row(latest(), b.path, "skeleton"))
    readAt(2, a.path, "/p")({ nested, file })
    assert(row(latest(), file.path).depth == 1 and row(latest(), file.path).openAction == "editor"
        and not row(latest(), a.path, "skeleton"))
    assert(not browser.toggle(file.path) and browser.toggle(nested.path))
    readAt(3, nested.path, "/p")({})
    local empty = assert(row(latest(), nested.path, "status"))
    assert(empty.depth == 2 and empty.status == "empty")
    assert(table.concat(browser.expansion(), ",") == "a,a/nested")
    assert(browser.toggle(a.path) and #browser.expansion() == 0 and not row(latest(), nested.path))
    assert(not browser.toggle(nested.path) and not browser.retry(nested.path))
    assert(browser.refresh())
    readAt(4, "/p", "/p")(rootEntries)
    assert(#reads == 4, "refresh never reads the collapsed subtree")
    assert(browser.toggle(a.path) and #reads == 5, "reopening refreshes that directory")
    assert(row(latest(), nested.path).expanded == true and row(latest(), file.path), "keep cached rows while reopening")
    readAt(5, a.path, "/p")({ nested, file, entry("/p/a/added.lua") })
    assert(row(latest(), "/p/a/added.lua"))
    readAt(6, nested.path, "/p")({ entry("/p/a/nested/changed.lua") })
    assert(row(latest(), "/p/a/nested/changed.lua"), "refresh also invalidates cached descendants until reopened")
    assert(not browser.show("/p/a", "/p", "tree", { "b" }))
    assert(#reads == 6 and latest().directory == "/p/a" and row(latest(), a.path).expanded)
end
print("PASS lazy tree rows, immutable scan results, cached reopening, and same-project navigation")

do
    local browser, reads, _, latest, readAt, delays = deferred()
    local a, nested, sibling = entry("/p/a", true), entry("/p/a/src", true), entry("/p/ab", true)
    local old, new = entry("/p/a/src/old.lua"), entry("/p/a/src/new.lua")
    browser.show("/p", "/p", "tree", { "a/src", "ab" })
    readAt(1, "/p", "/p")({ a, sibling })
    readAt(2, a.path, "/p")({ nested })
    readAt(3, nested.path, "/p")({ old })
    readAt(4, sibling.path, "/p")({})
    assert(browser.toggle(a.path) and browser.toggle(a.path))
    readAt(5, a.path, "/p")({ nested })
    assert(row(latest(), old.path) and #delays == 4, "keep warm descendants while reopening")
    readAt(6, nested.path, "/p")({ new })
    assert(row(latest(), new.path) and not row(latest(), old.path) and #reads == 6)
end
print("PASS reopening revalidates expanded descendants without touching siblings")

do
    local browser, reads, events, latest, readAt = deferred()
    local a, b = entry("/p/a", true), entry("/p/b", true)
    local file = entry("/p/a/file.lua")
    assert(browser.show("/p", "/p", "tree", { "a", "b" }))
    readAt(1, "/p", "/p")({ a, b })
    assert(#reads == 2)
    readAt(2, a.path, "/p")({ file })
    readAt(3, b.path, "/p")({})

    assert(browser.refresh() and #reads == 4)
    local stale = readAt(4, "/p", "/p")
    assert(browser.refresh() and #reads == 5)
    assert(reads[4].cancels == 1 and reads[1].cancels == 0 and latest().loading)
    local before = #events
    stale({})
    assert(#events == before and row(latest(), file.path))
    readAt(5, "/p", "/p")(nil)
    assert(latest().status == "failed" and row(latest(), b.path) and row(latest(), file.path))
    assert(#reads == 6, "refresh issues at most one current read")
    readAt(6, a.path, "/p")(nil)
    assert(row(latest(), a.path, "status").status == "failed" and row(latest(), file.path))
    assert(#reads == 7)
    readAt(7, b.path, "/p")({})
    assert(browser.retry(a.path))
    readAt(8, a.path, "/p")({})
    assert(not row(latest(), file.path) and row(latest(), a.path, "status").status == "empty")
    assert(browser.retry("/p/"))
    readAt(9, "/p", "/p")({ b })
    assert(latest().status == nil and not row(latest(), a.path) and not browser.toggle(a.path))
    assert(table.concat(browser.expansion(), ",") == "b" and #reads == 9)

    assert(browser.refresh())
    readAt(10, "/p", "/p")({})
    assert(latest().status == "empty" and #reads == 10, "a removed branch is not read during refresh")
end
print("PASS parent-first refresh, root and branch failures, retries, and pruning deleted branches")

do
    local browser, reads, events, latest, readAt = deferred()
    local a, b = entry("/p/a", true), entry("/p/b", true)
    local target = "/p/a/file.lua"
    browser.show("/p", "/p", "tree")
    readAt(1, "/p", "/p")({ a, b })
    assert(browser.reveal(target))
    local abandoned = readAt(2, a.path, "/p")
    assert(browser.toggle(a.path) and browser.toggle(b.path))
    assert(reads[2].cancels == 1 and not latest().revealMissing)
    local before = #events
    abandoned({ entry(target) })
    assert(#events == before and not row(latest(), target) and not latest().revealIndex)
    readAt(3, b.path, "/p")({})
    assert(browser.toggle(a.path))
    readAt(4, a.path, "/p")({ entry(target) })
    local found, missed = revealEvents(events)
    assert(row(latest(), target) and found == 0 and missed == 0 and #reads == 4)
end
print("PASS collapsing cancels pending branch reads and reveals")

do
    local browser, reads, _, latest, readAt = deferred()
    local paths = { "../outside", "/p/absolute", ".hidden", "docs/.hidden", "src/../docs", "src/./parser/", "src/parser" }
    browser.show("/p", "/p", "tree", paths)
    assert(table.concat(browser.expansion(), ",") == "src,src/parser", "save during the root read")
    readAt(1, "/p", "/p")({ entry("/p/docs", true), entry("/p/absolute", true), entry("/p/src", true) })
    assert(#reads == 2 and not row(latest(), "/p/docs").expanded and not row(latest(), "/p/absolute").expanded)
    assert(table.concat(browser.expansion(), ",") == "src,src/parser", "save during a partial restore")
    readAt(2, "/p/src", "/p")({ entry("/p/src/parser", true) })
    readAt(3, "/p/src/parser", "/p")({})
    local restored = browser.expansion()
    assert(#reads == 3 and table.concat(restored, ",") == "src,src/parser")
    restored[1] = "changed"
    assert(browser.expansion()[1] == "src")

    -- A wide restore also exercises inline completion through the same reader API.
    local wide, folders, count, cancels = {}, {}, 0, 0
    for index = 1, 80 do
        local name = "dir" .. index
        wide[index], folders[index] = name, entry("/wide/" .. name, true)
    end
    local inline = State.new {
        read = function(path, _, done)
            count = count + 1
            done(path == "/wide" and folders or {})
            return function() cancels = cancels + 1 end
        end,
        changed = function() end,
    }
    assert(inline.show("/wide", "/wide", "tree", wide))
    assert(#inline.expansion() == 64 and count == 65, "bound restored paths and their work")
    assert(inline.toggle(folders[80].path) and #inline.expansion() == 64, "bound exported paths")
    inline.dispose()
    assert(cancels == 0, "inline completions are never cancelled")
end
print("PASS bounded relative expansion restore and synchronous read completion")

do
    local browser, reads, events, latest, readAt = deferred()
    local folder, nested = entry("/p/src", true), entry("/p/src/nested", true)
    local target = entry("/p/src/nested/main.lua")
    browser.show("/p", "/p", "tree")
    readAt(1, "/p", "/p")(nil)
    assert(not browser.reveal("/p-next/main.lua") and not browser.reveal("/p/src/.git/log"))
    assert(not browser.reveal("/p/../main.lua") and not browser.reveal("/p"))
    assert(browser.reveal(target.path) and #reads == 2, "explicit reveal retries the failed root")
    readAt(2, "/p", "/p")({ folder })
    readAt(3, folder.path, "/p")(nil)
    assert(latest().revealMissing and not latest().revealIndex)
    assert(browser.reveal(target.path) and browser.reveal(target.path) and #reads == 4)
    readAt(4, folder.path, "/p")({ nested })
    local done = readAt(5, nested.path, "/p")
    done({ target })
    assert(latest().revealIndex == 3 and latest().rows[3].path == target.path and latest().rows[3].depth == 2)
    local before = #events
    done(nil)
    assert(#events == before)
    assert(not browser.show("/p/src", "/p", "tree") and not latest().revealIndex and not latest().revealMissing)
    assert(browser.reveal("/p/src/missing.lua") and #reads == 6)
    readAt(6, folder.path, "/p")({ nested })
    assert(latest().revealMissing and #reads == 6, "cached misses are checked once")
    local added = entry("/p/src/added.lua")
    assert(browser.reveal(added.path) and #reads == 7)
    readAt(7, folder.path, "/p")({ nested, added })
    assert(latest().rows[latest().revealIndex].path == added.path)
    local found, missed = revealEvents(events)
    assert(found == 2 and missed == 2)
end
print("PASS explicit reveal retries failed ancestors, rejects hidden targets, and emits one transient result")

do
    local browser, reads, events, latest, readAt = deferred()
    assert(browser.show("/p", "/p", "tree"))
    assert(browser.show("/other", "/other", "tree"))
    assert(browser.show("/p", "/p", "directory"))
    assert(latest().root == "/p" and latest().mode == "directory")
    assert(browser.show("/p", "/p", "tree") and #reads == 4)
    assert(reads[1].cancels == 1 and reads[2].cancels == 1 and reads[3].cancels == 1)
    local before = #events
    readAt(1, "/p", "/p")({ entry("/p/stale.lua") })
    readAt(2, "/other", "/other")(nil)
    readAt(3, "/p", nil)({ entry("/p/stale-directory.lua") })
    assert(#events == before and latest().loading and #latest().rows == 0)
    readAt(4, "/p", "/p")({ entry("/p/current.lua") })
    assert(#latest().rows == 1 and latest().rows[1].path == "/p/current.lua")
    assert(browser.refresh())
    browser.dispose()
    browser.dispose()
    assert(reads[4].cancels == 0 and reads[5].cancels == 1)
    before = #events
    readAt(5, "/p", "/p")(nil)
    assert(#events == before and not browser.show("/p", "/p", "tree") and not browser.refresh())
    assert(not browser.retry() and not browser.reveal("/p/current.lua") and not browser.toggle("/p"))
end
print("PASS switching back and disposal cannot revive old reads")

do
    local browser, reads, events, latest, readAt, delays = deferred()
    local file = entry("/a/main.lua")
    browser.show("/a", nil, "directory")
    assert(not latest().skeleton)
    readAt(1, "/a", nil)({ file })
    local before = #events
    assert(delays[1].cancels == 1)
    delays[1].run()
    assert(#events == before, "a quick successful read never shows the placeholder")
    browser.refresh()
    assert(#delays == 1 and latest().loading and latest().rows[1] == file, "warm refresh keeps the listing")
    readAt(2, "/a", nil)({})
    browser.refresh()
    assert(#delays == 1 and latest().status == "empty", "a previously scanned empty folder is warm too")
    browser.show("/b", nil, "directory")
    delays[2].run()
    assert(latest().loading and latest().skeleton and not latest().status)
    browser.show("/p", "/p", "tree", { "a", "b" })
    assert(not latest().skeleton and reads[4].cancels == 1)
    local a, b = entry("/p/a", true), entry("/p/b", true)
    readAt(5, "/p", "/p")({ a, b })
    assert(#delays == 4, "a queued branch has no loading timer")
    delays[4].run()
    assert(row(latest(), a.path, "skeleton") and not row(latest(), b.path, "skeleton"))
    browser.toggle(a.path)
    assert(not row(latest(), a.path, "skeleton") and #delays == 5 and reads[6].cancels == 1)
    before = #events
    delays[4].run()
    readAt(6, a.path, "/p")({ file })
    assert(#events == before)
    browser.dispose()
    assert(delays[5].cancels == 1 and reads[7].cancels == 1)
    delays[5].run()
    assert(#events == before, "disposal invalidates a queued placeholder")
end
print("PASS delayed skeletons are cold-read-only, branch-local, and cancelled with their reads")

do
    local browser, depth, reads, cancels = nil, 0, 0, 0
    browser = State.new {
        read = function(path, _, done)
            depth, reads = depth + 1, reads + 1
            if path == "/old" then
                browser.show("/new", nil, "directory")
            elseif depth == 1 then
                done({})
            end
            depth = depth - 1
            return function()
                cancels = cancels + 1
                done(nil)
            end
        end,
        changed = function() end,
    }
    browser.show("/old", nil, "directory")
    browser.dispose()
    assert(reads == 2 and cancels == 1, "a reentrant switch discards the old read without nested reads")
end
print("PASS cancellation returned after a reentrant switch runs once without recursion")

print("ALL-PASS TestFileBrowserState")
