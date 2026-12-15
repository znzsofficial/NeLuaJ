-- Fixed host fixture only. No timers, network, UI, or user scripts.
local function pack(...)
    return { n = select("#", ...), ... }
end
local unpackValues = table.unpack or unpack

-- Model a single serialized owner. External events enter this queue only.
local queue = {}
local function drain()
    while #queue > 0 do
        table.remove(queue, 1)()
    end
end

local function launch(register)
    local job = { resumes = 0, cleanups = 0 }
    local worker
    local function step()
        job.resumes = job.resumes + 1
        local ok, err = coroutine.resume(worker)
        assert(ok, err)
    end
    local function finish(...)
        if job.result then return end
        job.result = pack(...)
        if job.waiting then
            job.waiting = false
            queue[#queue + 1] = step
        end
    end
    job.cancel = function(reason) finish(false, reason) end
    worker = coroutine.create(function()
        local ok = pcall(register, finish)
        if not ok then finish(false, "registration") end
        if not job.result then
            job.waiting = true
            coroutine.yield()
        end
        job.received = pack(unpackValues(job.result, 1, job.result.n))
        job.cleanups = job.cleanups + 1
    end)
    step()
    return job
end

local immediate = launch(function(done)
    done(true, nil, false, nil)
    done(false, "duplicate")
end)
local values = immediate.received
assert(values.n == 4 and values[1] and values[2] == nil)
assert(values[3] == false and values[4] == nil)
assert(immediate.resumes == 1 and immediate.cleanups == 1)

local failed = launch(function() error("registration") end)
assert(failed.received[1] == false and failed.received[2] == "registration")

local delayed = launch(function(done)
    queue[#queue + 1] = function() done(true, "ready") end
end)
assert(delayed.received == nil)
-- The completion is pending when registration returns. Dispatch after yield.
drain()
delayed.cancel("timeout")
drain()
assert(delayed.received[2] == "ready" and delayed.resumes == 2)
assert(delayed.cleanups == 1)

local late
local cancelled = launch(function(done) late = done end)
cancelled.cancel("destroyed")
late(true, "stale")
assert(cancelled.received == nil)
drain()
late(true, "still stale")
drain()
assert(cancelled.received[1] == false and cancelled.received[2] == "destroyed")
assert(cancelled.resumes == 2 and cancelled.cleanups == 1)
return true
