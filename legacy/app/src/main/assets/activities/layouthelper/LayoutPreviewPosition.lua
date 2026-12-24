local bind, instanceOf = luajava.bindClass, luajava.instanceof
local ViewGroup = bind "android.view.ViewGroup"
local ScrollView = bind "android.widget.ScrollView"
local HorizontalScrollView = bind "android.widget.HorizontalScrollView"
local NestedScrollView = bind "androidx.core.widget.NestedScrollView"
local ViewPager = bind "androidx.viewpager.widget.ViewPager"
local ViewPager2 = bind "androidx.viewpager2.widget.ViewPager2"
local LuaPagerAdapter = bind "github.daisukiKaffuChino.LuaPagerAdapter"
local AdapterView = bind "android.widget.AdapterView"
local RecyclerView = bind "androidx.recyclerview.widget.RecyclerView"

-- A second edit can replace a generation before its offsets have been applied.
-- Only the remaining positions are carried forward, without retaining old Views.
local pending = setmetatable({}, { __mode = "k" })

local function viewKey(scene, view, slot)
    local index = scene and scene.byView.get(view)
    local record = index and scene.records[index]
    local path = record and not record.ambiguous and record.sourcePath
    return (path and ("source:" .. path) or slot) .. ":" .. view.getClass().getName()
end

local function visit(generation, scroll, pager)
    local function walk(view, slot, mounted)
        if not view or not instanceOf(view, ViewGroup)
            or instanceOf(view, AdapterView) or instanceOf(view, RecyclerView) then return end

        local pager2 = instanceOf(view, ViewPager2)
        if pager2 or instanceOf(view, ViewPager) then
            local adapter = view.getAdapter()
            if not adapter then return end
            local ok, count = pcall(pager2 and adapter.getItemCount or adapter.getCount)
            if not ok or count <= 0 then return end
            local key = viewKey(generation.scene, view, slot)
            local item, pageMounted = pager(view, key, mounted, adapter, count)
            if item and not pager2 and instanceOf(adapter, LuaPagerAdapter) then
                -- Layout-table pages are already inflated, even before ViewPager attaches them.
                local found, page = pcall(adapter.getItem, item)
                if found and page then
                    local parent = page.getParent()
                    if not parent or parent == view then
                        walk(page, key .. "/page/" .. item, pageMounted and parent == view)
                    end
                end
            end
            return
        end

        if instanceOf(view, ScrollView) or instanceOf(view, HorizontalScrollView)
            or instanceOf(view, NestedScrollView) then
            scroll(view, viewKey(generation.scene, view, slot), mounted)
        end
        for i = 0, view.getChildCount() - 1 do
            walk(view.getChildAt(i), slot .. "/" .. i, mounted)
        end
    end
    walk(generation.root, "tree:root", true)
end

local function capture(generation)
    local state = {}
    if not generation then return state end
    visit(generation, function(view, key, mounted)
        if mounted and view.isLaidOut() then
            state[key] = { x = view.getScrollX(), y = view.getScrollY() }
        end
    end, function(view, key, mounted, adapter, count)
        if not mounted or not view.isLaidOut() then return end
        local item = view.getCurrentItem()
        if item >= 0 and item < count then
            state[key] = { item = item, adapterClass = adapter.getClass().getName() }
            return item, true
        end
    end)
    local restore = pending[generation]
    for key, value in pairs(restore and restore.remaining or {}) do state[key] = value end
    return state
end

local function hasLayout(view)
    return view.isLaidOut() and not view.isLayoutRequested()
end

local function restore(generation, state, isCurrent)
    if not state or not next(state) or not isCurrent() then return end
    local root = generation.root
    local task = { remaining = state }
    local observer = root.getViewTreeObserver()
    local drawListener, attachListener
    local function current()
        return pending[generation] == task and isCurrent()
    end
    local function finish()
        if pending[generation] == task then pending[generation] = nil end
        if observer.isAlive() then observer.removeOnPreDrawListener(drawListener) end
        root.removeOnAttachStateChangeListener(attachListener)
    end

    local function onPreDraw()
        if not current() then finish(); return true end
        -- The editor can hold a new root in a hidden canvas until the input closes.
        if not hasLayout(root) then return true end

        local remaining = {}
        visit(generation, function(view, key, mounted)
            local saved = task.remaining[key]
            if not saved then return end
            if not mounted or not hasLayout(view) then
                remaining[key] = saved
            elseif current() then
                pcall(view.scrollTo, saved.x, saved.y)
            end
        end, function(view, key, mounted, adapter, count)
            local saved = task.remaining[key]
            local ready = mounted and hasLayout(view)
            local item = view.getCurrentItem()
            if saved and saved.item < count and saved.adapterClass == adapter.getClass().getName() then
                if not ready then
                    remaining[key] = saved
                    return saved.item, false
                end
                if item ~= saved.item and current() then
                    pcall(view.setCurrentItem, saved.item, false)
                    if not current() or view.getAdapter() ~= adapter then return end
                    item = view.getCurrentItem()
                    ready = hasLayout(view)
                end
            end
            if item >= 0 and item < count then return item, ready end
        end)
        task.remaining = remaining
        if not next(remaining) or not current() then finish() end
        return true
    end

    drawListener = luajava.createProxy("android.view.ViewTreeObserver$OnPreDrawListener", { onPreDraw = onPreDraw })
    attachListener = luajava.createProxy("android.view.View$OnAttachStateChangeListener", {
        onViewAttachedToWindow = function() observer = root.getViewTreeObserver() end,
        onViewDetachedFromWindow = finish,
    })
    pending[generation] = task
    root.addOnAttachStateChangeListener(attachListener)
    observer.addOnPreDrawListener(drawListener)
    root.invalidate()
end

return { capture = capture, restore = restore }
