---@diagnostic disable: undefined-global
local EditorUtil = require "mods.utils.EditorUtil"
local Session = require "mods.editor.EditorSession"
local Pattern = bindClass "java.util.regex.Pattern"
local JString = bindClass "java.lang.String"
local Character = bindClass "java.lang.Character"
-- The bridge can otherwise choose the char overload for a Lua number.
local isLetterOrDigit = luajava.method(Character, "isLetterOrDigit", { "int" })
local characterType = luajava.method(Character, "getType", { "int" })

local M = {}
local cache
local matchCase, wholeWord = false, false
local VISIBLE, GONE = 0, 8

local wordTypes = {
  [Character.NON_SPACING_MARK] = true,
  [Character.COMBINING_SPACING_MARK] = true,
  [Character.ENCLOSING_MARK] = true,
  [Character.LETTER_NUMBER] = true,
  [Character.OTHER_NUMBER] = true,
  [Character.CONNECTOR_PUNCTUATION] = true,
}

local function isWord(codePoint)
  return isLetterOrDigit(codePoint) or codePoint == 0x200C or codePoint == 0x200D
    or wordTypes[characterType(codePoint)] == true
end

local function findMatches(text, keyword, matchCase, wholeWord)
  local expression = Pattern.quote(keyword)
  -- A rejected candidate must not hide an overlapping, valid whole-word match.
  -- Check boundaries on code points: a regex lookbehind can split a surrogate pair.
  local source = wholeWord and JString(text) or nil
  local size = wholeWord and source.length() or 0
  local group = wholeWord and 1 or 0
  if wholeWord then expression = "(?=(" .. expression .. "))" end
  local flags = matchCase and 0 or (Pattern.CASE_INSENSITIVE + Pattern.UNICODE_CASE)
  local matcher = Pattern.compile(expression, flags).matcher(text)
  local starts, ends = {}, {}
  local acceptedEnd = 0
  -- Both the matcher and LuaEditor use UTF-16 offsets.
  while matcher.find() do
    local start, finish = matcher.start(group), matcher["end"](group)
    if not wholeWord or (start >= acceptedEnd
        and (start == 0 or not isWord(source.codePointBefore(start)))
        and (finish == size or not isWord(source.codePointAt(finish)))) then
      local index = #starts + 1
      starts[index], ends[index] = start, finish
      acceptedEnd = finish
    end
  end
  return starts, ends
end

local function atOrAfter(starts, offset)
  local low, high = 1, #starts + 1
  while low < high do
    local middle = math.floor((low + high) / 2)
    if starts[middle] < offset then low = middle + 1 else high = middle end
  end
  return low
end

local function selectedMatch(scan)
  local start, finish = EditorUtil.adapter().selection()
  local index = atOrAfter(scan.starts, start)
  if scan.starts[index] == start and scan.ends[index] == finish then return index end
end

local function updateCount(scan)
  local count = scan and #scan.starts or 0
  local index = scan and selectedMatch(scan) or 0
  local label = string.format("%d/%d", index, count)
  if search_count.text ~= label then search_count.setText(label) end
end

function M.refresh(text)
  if mSearch.getVisibility() ~= VISIBLE then return end
  local keyword = tostring(mSearchEdit.text)
  if EditorUtil.currentFile() == "" or keyword == "" then
    cache = nil
    updateCount()
    return
  end

  text = text or EditorUtil.bufferText()
  local binding = Session.identity(text)
  if not cache or not Session.isBinding(cache.binding) or cache.binding.bufferRevision ~= binding.bufferRevision
      or cache.keyword ~= keyword or cache.matchCase ~= matchCase or cache.wholeWord ~= wholeWord then
    local starts, ends = findMatches(text, keyword, matchCase, wholeWord)
    cache = { binding = binding, text = text, keyword = keyword, matchCase = matchCase, wholeWord = wholeWord,
      starts = starts, ends = ends }
  end
  updateCount(cache)
  return cache
end

function M.clear()
  cache = nil
end

local function snack(message)
  require("activities.main.Actions").snack(message)
end

local function matchesForAction()
  if EditorUtil.currentFile() == "" then
    snack(res.string.no_file)
  elseif tostring(mSearchEdit.text) == "" then
    snack(res.string.search_empty)
  else
    local scan = M.refresh()
    if scan and #scan.starts > 0 then return scan end
    snack(res.string.search_no_result)
  end
end

local function move(direction)
  local scan = matchesForAction()
  if not scan then return end
  local index = selectedMatch(scan)
  if index then
    index = index + direction
  elseif direction == 1 then
    index = atOrAfter(scan.starts, EditorUtil.adapter().selection())
  else
    index = atOrAfter(scan.starts, EditorUtil.adapter().selection()) - 1
  end
  index = (index - 1) % #scan.starts + 1
  local start = scan.starts[index]
  EditorUtil.adapter().setSelection(start, scan.ends[index])
  updateCount(scan)
end

local function replace(all)
  local scan = matchesForAction()
  if not scan then return end
  local starts, ends = scan.starts, scan.ends
  local first, last = 1, #starts
  if not all then
    first = selectedMatch(scan) or atOrAfter(starts, EditorUtil.adapter().selection())
    if first > last then first = 1 end
    last = first
  end

  local text = JString(scan.text)
  local replacement = tostring(mReplaceEdit.text)
  local replacementLength = JString(replacement).length()
  local start, finish = starts[first], ends[last]
  local newBytes = #scan.text + (last - first + 1) * #replacement
  -- Match coordinates are UTF-16, but the save limit is UTF-8. In case-insensitive
  -- matches the actual substring can have a different byte length from the query.
  if scan.matchCase then
    newBytes = newBytes - (last - first + 1) * #scan.keyword
  else
    for index = first, last do newBytes = newBytes - #tostring(text.substring(starts[index], ends[index])) end
  end
  if newBytes > EditorUtil.maxSaveBytes() then
    snack(res.string.editor_replace_too_large)
    return
  end
  local parts, cursor = {}, start
  local _, caret = EditorUtil.adapter().selection()
  local delta = 0
  for index = first, last do
    local from, to = starts[index], ends[index]
    if from > cursor then parts[#parts + 1] = tostring(text.substring(cursor, from)) end
    parts[#parts + 1] = replacement
    cursor = to
    if caret >= to then
      delta = delta + replacementLength - (to - from)
    elseif caret >= from then
      delta = delta + replacementLength - (caret - from)
    end
  end

  local nextCaret = all and (caret + delta) or (start + replacementLength)
  local changed, reason = EditorUtil.replaceBufferRange(scan.binding, scan.text, start, finish - start,
    table.concat(parts), nextCaret)
  if not changed then
    M.refresh()
    snack(reason == "stale" and res.string.editor_search_changed or res.string.editor_replace_failed)
    return
  end
  M.refresh()
  if all then snack(res.string.search_replaced_n:format(last - first + 1)) end
end

function M.install()
  local TextWatcher = bindClass "android.text.TextWatcher"
  local KeyEvent = bindClass "android.view.KeyEvent"
  local EditorInfo = bindClass "android.view.inputmethod.EditorInfo"
  local PopupMenu = bindClass "androidx.appcompat.widget.PopupMenu"

  search_down.onClick = function() move(1) end
  search_up.onClick = function() move(-1) end
  search_replace_all.setContentDescription(res.string.editor_replace_all_in_file)
  search_replace_all.setTooltipText(res.string.editor_replace_all_in_file)
  search_close.onClick = function() require("activities.main.Actions").hideSearchBar() end
  search_replace_one.onClick = function() replace(false) end
  search_replace_all.onClick = function() replace(true) end
  search_options.onClick = function(anchor)
    local popup = PopupMenu(activity, anchor)
    local menu = popup.getMenu()
    local path = Session.current()
    if path and path:match('%.lua$') then
      menu.add(res.string.file_outline).onMenuItemClick = function()
        require("activities.main.Actions").showOutline(tostring(mSearchEdit.text))
        return true
      end
    end
    local replaceOpen = search_replace_row.getVisibility() == VISIBLE
    menu.add(replaceOpen and res.string.search_hide_replace or res.string.replace).onMenuItemClick = function()
      search_replace_row.setVisibility(replaceOpen and GONE or VISIBLE)
      return true
    end
    menu.add(res.string.search_match_case).setCheckable(true).setChecked(matchCase).onMenuItemClick = function()
      matchCase = not matchCase
      M.refresh()
      return true
    end
    menu.add(res.string.search_whole_word).setCheckable(true).setChecked(wholeWord).onMenuItemClick = function()
      wholeWord = not wholeWord
      M.refresh()
      return true
    end
    menu.add(res.string.clear).onMenuItemClick = function()
      mSearchEdit.setText("")
      mSearchEdit.requestFocus()
      return true
    end
    popup.show()
  end

  mSearchEdit.addTextChangedListener(TextWatcher({
    beforeTextChanged = function() end,
    onTextChanged = function() end,
    afterTextChanged = function() M.refresh() end,
  }))
  mSearchEdit.setOnEditorActionListener(function(_, action, event)
    if action == EditorInfo.IME_ACTION_SEARCH
        or (event and event.getAction() == KeyEvent.ACTION_DOWN and event.getKeyCode() == KeyEvent.KEYCODE_ENTER) then
      move(1)
      return true
    end
    return false
  end)
  updateCount()
end

return M
