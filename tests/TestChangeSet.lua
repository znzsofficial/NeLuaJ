local ASSETS = ASSETS or "legacy/app/src/main/assets/"
local ChangeSet = assert(loadfile(ASSETS .. "mods/agent/ChangeSet.lua"))()

local function missing(path)
  return { path = path, kind = "missing", fingerprint = "missing" }
end
local function binary(path)
  return { path = path, kind = "file", encoding = "base64", content = "AP+AQQ==", fingerprint = "8:892948615" }
end
local function record(id, name, path, before, after, newPath)
  return { id = id, name = name, scope = "/project", args = { path = path, new_path = newPath },
    before = before, after = after }
end

-- Decoded legacy data shapes; native import and replay have separate engine tests.
local state = {
  undo = {
    record("created", "create_file", "/project/new", { missing("/project/new") }, {
      { path = "/project/new", kind = "file", content = "new", fingerprint = "3:108960" },
    }),
    record("deleted", "delete_file", "/project/a", { binary("/project/a") }, { missing("/project/a") }),
    record("renamed", "rename_file", "/project/a", { binary("/project/a"), missing("/project/b") },
      { missing("/project/a"), binary("/project/b") }, "/project/b"),
  },
  redo = {
    record("folder", "delete_folder", "/project/dir", {
      { path = "/project/dir", kind = "dir", fingerprint = "legacy-directory-fingerprint",
        dirs = { "/project/dir/empty" }, files = { binary("/project/dir/a") } },
    }, { missing("/project/dir") }),
  },
}
local codec = { decode = function(raw) assert(raw == "legacy source"); return state end }
local report = ChangeSet.inspectLegacy("legacy source", "changesets.json", "/project", codec)
assert(report.source == "changesets.json" and report.readOnly and not report.imported)
assert(report.valid and report.count == 4)
for _, entry in ipairs(report.entries) do
  assert(entry.valid and entry.scopeMatches and entry.before == nil and entry.after == nil)
end
assert(report.entries[3].direction == "undo" and report.entries[3].name == "rename_file")
assert(report.entries[4].direction == "redo" and report.entries[4].path == "/project/dir")
print("PASS legacy missing, text, binary, rename and directory snapshots remain inspectable")

state.undo[2].before[1].content = "AP+AQA==" -- valid base64, changed content
state.undo[3].scope = "/other"
state.redo[1].before[1].dirs[1] = "/project/dir-other/empty"
report = ChangeSet.inspectLegacy("legacy source", "shared:ai_changesets", "/project", codec)
assert(report.source == "shared:ai_changesets" and report.readOnly and not report.imported)
assert(not report.valid and report.count == 4)
assert(report.entries[1].valid and not report.entries[2].valid and not report.entries[4].valid)
assert(report.entries[3].valid and not report.entries[3].scopeMatches)
print("PASS invalid snapshot and foreign-scope records remain visible in the audit")

local decoded = false
report = ChangeSet.inspectLegacy(string.rep("x", 4 * 1024 * 1024 + 1), "changesets.json", "/project", {
  decode = function() decoded = true end,
})
assert(not decoded and not report.valid and report.validationError)
print("PASS oversized legacy sources are rejected before decoding")
print("ALL-PASS")
