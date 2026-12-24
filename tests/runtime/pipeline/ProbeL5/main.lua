local views = screen.show({"Column", padding=16, gap=8,
    {"Button", id="load", text="LOAD"},
    {"Button", id="ping", text="PING"},
    {"Button", id="fail", text="FAIL"},
    {"Button", id="limit", text="TIMEOUT"},
    {"Button", id="job", text="START"},
    {"Text", id="status", text="L5 Ready"},
    {"Text", id="order", text="Idle"},
    {"Text", id="clicks", text="Clicks 0"}
}, "Async")

local clicks = 0
views.ping.onClick = function(v)
    clicks += 1
    views.clicks.text = "Clicks " .. clicks
end

local async function load(name, ms, order)
    await Task.delay(ms)
    order.text = order.text .. name
    return name, nil, order, nil
end

views.load.onClick = async function(v)
    v.enabled = false
    defer do v.enabled = true end
    local order = views.order
    order.text = "Done "
    views.status.text = "Loading"
    local a, b = await Task.gather(load("A", 5000, order), load("B", 100, order))
    assert(a.n == 4 and a[2] == nil and a[3] == order and a[4] == nil)
    assert(b.n == 4 and b[3] == order)
    views.status.text = "Results " .. a[1] .. b[1]
end

local async function waiting()
    defer do views.order.text = "Sibling closed" end
    await Task.delay(30000)
    views.status.text = "Stale"
end

local async function failing()
    await Task.delay(60)
    error("probe failure")
end

views.fail.onClick = async function(v)
    try
        await Task.gather(waiting(), failing())
    catch(e)
        assert(views.order.text == "Sibling closed")
        views.status.text = "Caught"
    finally
        v.text = "Cleaned"
    end
end

views.limit.onClick = async function(v)
    views.status.text = "Waiting"
    try
        await Task.timeout(1200, Task.gather(waiting(), load("B", 80, views.order)))
    catch(e)
        assert(views.order.text == "Sibling closed")
        views.status.text = e.kind
    end
end

local pending
views.job.onClick = function(v)
    if pending and Task.isActive(pending) then
        assert(Task.cancel(pending))
        assert(not Task.isActive(pending) and not Task.cancel(pending))
        views.status.text = "Cancelled"
        v.text = "START"
        return
    end
    v.text = "CANCEL"
    views.status.text = "Running"
    views.order.text = "Done "
    local group = Task.gather(load("A", 6000, views.order), load("B", 80, views.order))
    pending = Task.launch(Task.timeout(15000, group), function(a, b)
        assert(not Task.isActive(pending))
        assert(a.n == 4 and b.n == 4)
        views.status.text = "Callback " .. a[1] .. b[1]
        v.text = "START"
    end)
end
