local deck = {}

-- A page owns its cache. Publish the deck only after checking every row.
local function cards()
    if deck.rows then return deck.rows end
    local text = await("asset.read", "cards.tsv")
    if not text then return nil end
    local rows, offset = {}, 1
    while offset <= #text do
        local start, stop, line = string.find(text, "([^\n]+)\n?", offset)
        if start ~= offset then return nil end
        local first, last, title, question, answer = string.find(line, "^([^\t]+)\t([^\t]+)\t([^\t\r]+)\r?$")
        if not first then return nil end
        rows[#rows + 1] = {title = title, question = question, answer = answer}
        offset = stop + 1
    end
    if #rows == 0 then return nil end
    deck.rows = rows
    return rows
end

function deck:summary()
    local rows = cards()
    if not rows then return nil end
    local mastered = 0
    for i = 1, #rows do
        local row = rows[i]
        local learned, reason = await("store.get", "known/" .. row.title)
        if reason then return nil end
        row.learned = learned == true
        if row.learned then mastered += 1 end
    end
    return rows, mastered
end

function deck:load(step, selected)
    local rows = cards()
    if not rows then return false end
    local target = selected
    if not target then
        if step == 0 or not self.index then
            local saved, reason = await("store.get", "card")
            if reason then return false end
            target = saved or 1
        else
            target = (self.index - 1 + step) % self.count + 1
        end
    end
    if not rows[target] then target = 1 end
    local row = rows[target]
    local mastered, reason = await("store.get", "known/" .. row.title)
    if reason then return false end
    if selected or step ~= 0 then
        local saved = await("store.put", "card", target)
        if not saved then return false end
    end
    self.index, self.count, self.title = target, #rows, row.title
    self.question, self.answer = row.question, row.answer
    self.mastered = mastered == true
    self.revealed = false
    return true
end

function deck:toggle()
    local learned = not self.mastered
    local ok = await("store.put", "known/" .. self.title, learned)
    if not ok then return false end
    self.mastered = learned
    return true
end

function deck:face()
    local field = "question"
    if self.revealed then field = "answer" end
    return self[field]
end

return deck
