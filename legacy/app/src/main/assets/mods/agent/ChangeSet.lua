--- 旧版文件变更历史的只读检查；可执行历史由原生事务引擎验证并导入。
local _M = {}
local MAX_PERSISTED_BYTES = 4 * 1024 * 1024

-- The legacy rolling fingerprint is only a source diagnostic. The native
-- importer validates the original data independently.
function _M.inspectLegacy(raw, source, expectedScope, codec)
  local report={source=source,readOnly=true,imported=false,entries={},valid=false,
    reason='旧历史使用旧版 fingerprint，须经原生引擎验证导入后才可用于撤销'}
  if type(raw)~='string' or #raw>MAX_PERSISTED_BYTES then report.validationError='旧历史为空或超过 4 MiB 校验上限'; return report end
  local ok,state=pcall((codec or json).decode,raw)
  if not ok or type(state)~='table' or type(state.undo)~='table' or type(state.redo)~='table' then
    report.validationError='旧历史 JSON 或 undo/redo 结构无效'; return report
  end
  local function pathValid(path)
    return type(path)=='string' and path:sub(1,1)=='/' and not path:find('%z')
      and not path:find('/%.%./') and not path:match('/%.%.$')
  end
  local function snapshotValid(snapshot)
    if type(snapshot)~='table' or not pathValid(snapshot.path) or type(snapshot.fingerprint)~='string' then return false end
    if snapshot.kind=='missing' then return snapshot.fingerprint=='missing' end
    if snapshot.kind=='file' then
      if type(snapshot.content)~='string' then return false end
      if snapshot.encoding and snapshot.encoding~='base64' then return false end
      if snapshot.encoding=='base64' and (#snapshot.content%4~=0 or snapshot.content:find('[^%w%+/%=]')) then return false end
      local hash=0
      for i=1,#snapshot.content do hash=(hash*31+snapshot.content:byte(i))%2147483647 end
      return snapshot.fingerprint==tostring(#snapshot.content)..':'..tostring(hash)
    end
    if snapshot.kind~='dir' or type(snapshot.files)~='table' or type(snapshot.dirs)~='table' then return false end
    for _,child in ipairs(snapshot.files) do if not snapshotValid(child) or child.path:sub(1,#snapshot.path+1)~=snapshot.path..'/' then return false end end
    for _,dir in ipairs(snapshot.dirs) do if not pathValid(dir) or dir:sub(1,#snapshot.path+1)~=snapshot.path..'/' then return false end end
    return true -- directory fingerprint depends on the original JSON ordering
  end
  report.valid=true
  for _,direction in ipairs({'undo','redo'}) do
    for index,record in ipairs(state[direction]) do
      local valid=type(record)=='table' and type(record.id)=='string' and type(record.name)=='string'
        and type(record.scope)=='string' and type(record.before)=='table' and type(record.after)=='table'
      if valid then
        for _,snapshots in ipairs({record.before,record.after}) do
          for _,snapshot in ipairs(snapshots) do if not snapshotValid(snapshot) then valid=false end end
        end
      end
      report.entries[#report.entries+1]={direction=direction,index=index,id=type(record)=='table' and record.id or nil,
        name=type(record)=='table' and record.name or nil,scope=type(record)=='table' and record.scope or nil,
        path=type(record)=='table' and type(record.args)=='table' and record.args.path or nil,
        valid=valid==true,scopeMatches=type(record)=='table' and record.scope==expectedScope,
        reason=valid and report.reason or '记录字段、快照路径或内容 fingerprint 校验失败'}
      if not valid then report.valid=false end
    end
  end
  report.count=#report.entries
  return report
end

return _M
