local deck = {}

function deck:load(step, selected)
    local target = selected
    if not target then
        if step == 0 then
            local saved, reason = await("store.get", "card")
            if reason then return false end
            target = saved or 1
        else
            target = (self.index - 1 + step) % self.count + 1
        end
    end
    local index, count, title, question, answer, mastered = await("deck.card", target)
    if not index then return false end
    if selected or step ~= 0 then
        local saved = await("store.put", "card", index)
        if not saved then return false end
    end
    self.index, self.count, self.title = index, count, title
    self.question, self.answer = question, answer
    self.mastered = mastered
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
