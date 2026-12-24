local bindClass = luajava.bindClass
local Context = bindClass "android.content.Context"
local ContentValues = bindClass "android.content.ContentValues"
local DatabaseErrorHandler = bindClass "android.database.DatabaseErrorHandler"
local String = bindClass "java.lang.String"

local Repository = {}
local DATABASE_NAME = {{packageNameLua}} .. ".offline_library.db"
local SCHEMA_VERSION = 2

-- Keep corrupt files in place; the failed operation drives the error state.
local keepDatabase = DatabaseErrorHandler { onCorruption = function() end }

local function withCleanup(work, cleanup)
  local ok, result = pcall(work)
  local closed, closeError = pcall(cleanup)
  if not ok then error(result, 0) end
  if not closed then error(closeError, 0) end
  return result
end

local function migrate(db)
  local version = db.getVersion()
  if version == 0 then
    db.execSQL [[
      CREATE TABLE records (
        id INTEGER PRIMARY KEY,
        title TEXT NOT NULL,
        notes TEXT NOT NULL DEFAULT '',
        category TEXT NOT NULL DEFAULT ''
      )
    ]]
  elseif version == 1 then
    db.execSQL("ALTER TABLE records ADD COLUMN category TEXT NOT NULL DEFAULT ''")
  elseif version ~= SCHEMA_VERSION then
    return false
  end
  if version < SCHEMA_VERSION then db.setVersion(SCHEMA_VERSION) end
  return true
end

local function withDatabase(context, work)
  local db = context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, nil, keepDatabase)
  return withCleanup(function()
    -- Lock before reading the version so two openers cannot race an upgrade.
    db.beginTransaction()
    return withCleanup(function()
      if not migrate(db) then return { error = "unsupported_database" } end
      local result = work(db)
      db.setTransactionSuccessful()
      return result
    end, db.endTransaction)
  end, db.close)
end

-- Call these methods on an IO worker. Results contain only Lua values.
function Repository.search(context, query)
  return withDatabase(context, function(db)
    -- Search literal text: quotes, % and _ have no special meaning. lower folds ASCII case.
    local cursor = db.rawQuery([[
      SELECT CAST(id AS TEXT), title, notes, category FROM records
      WHERE instr(lower(title), lower(?)) > 0
         OR instr(lower(notes), lower(?)) > 0
         OR instr(lower(category), lower(?)) > 0
      ORDER BY id DESC
    ]], String.array { query, query, query })
    return withCleanup(function()
      local records = {}
      while cursor.moveToNext() do
        records[#records + 1] = {
          id = cursor.getString(0), title = cursor.getString(1),
          notes = cursor.getString(2), category = cursor.getString(3),
        }
      end
      return { records = records }
    end, cursor.close)
  end)
end

function Repository.save(context, record)
  return withDatabase(context, function(db)
    local values = ContentValues()
    values.put("title", record.title)
    values.put("notes", record.notes)
    values.put("category", record.category)
    if record.id then
      local changed = db.update("records", values, "id = ?", String.array { record.id })
      if changed == 0 then return { error = "record_missing" } end
      assert(changed == 1, "Expected to update exactly one record")
    else
      assert(db.insertOrThrow("records", nil, values) ~= -1, "Insert failed")
    end
    return { saved = true }
  end)
end

return Repository
