-- Desktop contract tests: the View doubles expose the same layout/attach events
-- used by the preview, including a pager whose new page attaches on its next layout.
local classes = {}
local function class(name, base)
    local value = { base = base, getName = function() return name end }
    classes[name] = value
    return value
end
local Group = class("android.view.ViewGroup")
local Vertical = class("android.widget.ScrollView", Group)
local Horizontal = class("android.widget.HorizontalScrollView", Group)
local Nested = class("androidx.core.widget.NestedScrollView", Group)
local CustomScroll = class("fixture.CustomScroll", Vertical)
local Pager = class("androidx.viewpager.widget.ViewPager", Group)
local Pager2 = class("androidx.viewpager2.widget.ViewPager2", Group)
local LuaPagerAdapter = class("github.daisukiKaffuChino.LuaPagerAdapter")
local OtherAdapter = class("fixture.OtherAdapter")
local Adapter = class("android.widget.AdapterView", Group)
local Recycler = class("androidx.recyclerview.widget.RecyclerView", Group)
local function instanceOf(value, base)
    local current = value.class
    while current do
        if current == base then return true end
        current = current.base
    end
    return false
end
luajava = {
    bindClass = function(name) return assert(classes[name], name) end,
    instanceof = instanceOf,
    createProxy = function(_, methods) return methods end,
}
local Position = assert(loadfile((ASSETS or "legacy/app/src/main/assets/")
    .. "activities/layouthelper/LayoutPreviewPosition.lua"))()

local function observer()
    local o = { listeners = {}, alive = true }
    o.isAlive = function() return o.alive end
    o.addOnPreDrawListener = function(listener) o.listeners[listener] = true end
    o.removeOnPreDrawListener = function(listener)
        assert(o.alive)
        o.listeners[listener] = nil
    end
    o.draw = function()
        local queue = {}
        for listener in pairs(o.listeners) do queue[#queue + 1] = listener end
        for _, listener in ipairs(queue) do assert(listener.onPreDraw()) end
    end
    return o
end

local function view(kind, x, y, ...)
    local v = { class = kind, x = x or 0, y = y or 0, laid = true, scrolls = 0,
        children = { ... }, window = observer(), listeners = {} }
    for _, child in ipairs(v.children) do child.parent = v end
    v.getClass = function() return kind end
    v.getParent = function() return v.parent end
    v.getChildCount = function() return #v.children end
    v.getChildAt = function(i) return v.children[i + 1] end
    v.isLaidOut = function() return v.laid end
    v.isLayoutRequested = function() return v.needsLayout == true end
    v.getScrollX = function() return v.x end
    v.getScrollY = function() return v.y end
    v.scrollTo = function(nextX, nextY)
        v.scrolls = v.scrolls + 1
        assert(v.isLaidOut() and not v.isLayoutRequested())
        v.x, v.y = nextX, math.min(nextY, v.maxY or math.huge)
    end
    v.getViewTreeObserver = function() return v.window end
    v.addOnAttachStateChangeListener = function(listener) v.listeners[listener] = true end
    v.removeOnAttachStateChangeListener = function(listener) v.listeners[listener] = nil end
    v.attach = function(window)
        local old = v.window
        for listener in pairs(old.listeners) do window.addOnPreDrawListener(listener) end
        old.alive, v.window = false, window
        for listener in pairs(v.listeners) do listener.onViewAttachedToWindow(v) end
    end
    v.detach = function()
        for listener in pairs(v.listeners) do listener.onViewDetachedFromWindow(v) end
    end
    v.invalidate = function() end
    return v
end

local function generation(root, paths)
    local records, indices = {}, {}
    for v, path in pairs(paths or {}) do
        records[#records + 1] = { sourcePath = path }
        indices[v] = #records
    end
    return { root = root, scene = { records = records, byView = { get = function(v) return indices[v] end } } }
end

local function pager(kind, adapterClass, item, pages)
    local v = view(kind, 0, 0, pages[item + 1])
    local adapter = { class = adapterClass, getClass = function() return adapterClass end }
    if kind == Pager2 then adapter.getItemCount = function() return #pages end
    else adapter.getCount = function() return #pages end end
    adapter.getItem = function(index) return assert(pages[index + 1]) end
    v.item, v.picks = item, 0
    v.getCurrentItem = function() return v.item end
    v.getAdapter = function() return adapter end
    v.setCurrentItem = function(index, smooth)
        v.picks = v.picks + 1
        assert(v.laid and not v.needsLayout and smooth == false and pages[index + 1])
        v.item, v.needsLayout = index, true
    end
    v.layoutPage = function()
        if v.children[1] then v.children[1].parent = nil end
        local page = adapter.getItem(v.item)
        v.children[1], v.needsLayout, page.parent = page, false, v
    end
    return v
end

local function assertPosition(v, x, y)
    assert(v.x == x and v.y == y, ("expected (%s, %s), got (%s, %s)"):format(x, y, v.x, v.y))
end

local function current() return true end

do
    local oldStable = view(CustomScroll, 0, 124)
    local oldHorizontal = view(Horizontal, 54, 0, view(Nested, 2, 87))
    local old = generation(view(Group, 0, 0, oldStable, oldHorizontal, view(Nested, 0, 34),
        view(Adapter, 0, 15, view(Vertical, 0, 16)), view(Recycler, 0, 25, view(Vertical, 0, 26))),
        { [oldStable] = "root/2" })

    local stable = view(CustomScroll, 4, 0)
    local nested = view(Nested)
    local h = view(Horizontal, 0, 9, nested)
    local replacement, listRow, recyclerRow = view(Vertical), view(Vertical), view(Vertical)
    local list, recycler = view(Adapter, 0, 0, listRow), view(Recycler, 0, 0, recyclerRow)
    local root = view(Group, 0, 0, view(Group), h, replacement, list, recycler, stable)
    local replacementGeneration = generation(root, { [stable] = "root/2" })
    root.laid, h.needsLayout, stable.maxY = false, true, 80

    Position.restore(replacementGeneration, Position.capture(old), current)
    root.window.draw()
    assert(stable.scrolls == 0 and h.scrolls == 0 and nested.scrolls == 0)
    root.laid = true
    root.window.draw()
    assertPosition(stable, 0, 80)
    assert(h.scrolls == 0 and next(root.window.listeners))

    h.needsLayout = false
    root.window.draw()
    assertPosition(h, 54, 0)
    assertPosition(nested, 2, 87)
    assert(root.scrolls == 0 and replacement.scrolls == 0 and list.scrolls == 0 and recycler.scrolls == 0)
    assert(listRow.scrolls == 0 and recyclerRow.scrolls == 0 and stable.scrolls == 1)
    assert(not next(root.window.listeners) and not next(root.listeners))
end
print("PASS stable source paths, structural fallback and class checks preserve nested scroll offsets after layout")

do
    local first = generation(view(Vertical, 5, 91))
    local middle = generation(view(Vertical))
    local latest = generation(view(Vertical))
    local otherSession = generation(view(Vertical))
    local active = middle
    Position.restore(middle, Position.capture(first), function() return active == middle end)
    local stale = assert(next(middle.root.window.listeners))
    local snapshot = Position.capture(middle)
    active = latest
    Position.restore(latest, snapshot, function() return active == latest end)
    Position.restore(otherSession, Position.capture(generation(view(Vertical, 11, 113))), current)

    middle.root.window.draw()
    assert(stale.onPreDraw() and middle.root.scrolls == 0 and not next(middle.root.window.listeners))
    latest.root.window.draw()
    otherSession.root.window.draw()
    assertPosition(latest.root, 5, 91)
    assertPosition(otherSession.root, 11, 113)

    local detached = generation(view(Vertical))
    local initialObserver = detached.root.window
    Position.restore(detached, snapshot, current)
    local listener = assert(next(initialObserver.listeners))
    local attachedObserver = observer()
    detached.root.attach(attachedObserver)
    detached.root.detach()
    assert(not next(attachedObserver.listeners) and not next(detached.root.listeners))
    assert(listener.onPreDraw() and detached.root.scrolls == 0)

    local scrolling, untouched = view(Vertical), view(Vertical)
    local replacedDuringDraw = generation(view(Group, 0, 0, scrolling, untouched))
    local twoOffsets = generation(view(Group, 0, 0, view(Vertical, 0, 35), view(Vertical, 0, 50)))
    local scrollTo = scrolling.scrollTo
    scrolling.scrollTo = function(x, y)
        scrollTo(x, y)
        active = latest
    end
    active = replacedDuringDraw
    Position.restore(replacedDuringDraw, Position.capture(twoOffsets), function() return active == replacedDuringDraw end)
    replacedDuringDraw.root.window.draw()
    assertPosition(scrolling, 0, 35)
    assert(untouched.scrolls == 0 and not next(replacedDuringDraw.root.window.listeners))
end
print("PASS rapid rebuilds carry pending positions only to the current generation, and detaching cancels callbacks")

do
    local old = pager(Pager, LuaPagerAdapter, 2, { view(Vertical), view(Vertical), view(Vertical, 0, 320) })
    local firstPage, selected = view(Vertical), view(Vertical)
    local replacement = pager(Pager, LuaPagerAdapter, 0, { firstPage, view(Vertical), selected })
    selected.laid = false
    local target = generation(replacement)
    Position.restore(target, Position.capture(generation(old)), current)
    replacement.window.draw()
    assert(replacement.item == 2 and replacement.picks == 1 and selected.scrolls == 0 and firstPage.scrolls == 0)
    assert(next(replacement.window.listeners), "the selected page has not been attached yet")

    replacement.layoutPage()
    selected.laid = true
    replacement.window.draw()
    assertPosition(selected, 0, 320)
    assert(firstPage.scrolls == 0 and replacement.picks == 1 and not next(replacement.window.listeners))
end
print("PASS a lazy LuaPagerAdapter page restores only after its exact page subtree is laid out")

do
    local function pages() return { view(Vertical, 0, 99), view(Vertical, 0, 99), view(Vertical, 0, 99) } end
    local old = generation(pager(Pager2, OtherAdapter, 2, pages()))
    local replacement = generation(pager(Pager2, OtherAdapter, 0, pages()))
    local short = generation(pager(Pager2, OtherAdapter, 0, { view(Vertical) }))
    local snapshot = Position.capture(old)
    Position.restore(replacement, snapshot, current)
    Position.restore(short, snapshot, current)
    replacement.root.window.draw()
    short.root.window.draw()
    assert(replacement.root.item == 2 and replacement.root.picks == 1)
    assert(replacement.root.children[1].scrolls == 0 and not next(replacement.root.window.listeners))
    assert(short.root.picks == 0 and not next(short.root.window.listeners))
end
print("PASS ViewPager2 restores a valid page index without applying state to adapter-managed children")
print("ALL-PASS")
