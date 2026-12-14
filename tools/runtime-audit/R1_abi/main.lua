-- Exercise the patched bytecode and the Android OkHttp asset without network access.
local trace = {}
for i = 1, 4 do
  try
    if i == 1 then continue end
    if i == 3 then break end
    table.insert(trace, 'body' .. i)
  finally
    table.insert(trace, 'finally' .. i)
  end
  table.insert(trace, 'after' .. i)
end
assert(table.concat(trace, ',') == 'finally1,body2,finally2,after2,finally3')
assert(tostring(activity.getTitle()) == 'R1_abi')
local Request = luajava.bindClass 'okhttp3.Request$Builder'
local url = Request().url('https://www.example.co.uk/').build().url()
local domain = tostring(url.topPrivateDomain())
assert(domain == 'example.co.uk', domain)
activity.setContentView {
  luajava.bindClass 'android.widget.TextView', gravity = 'center',
  layout_width = 'match', layout_height = 'match', text = 'ABI OK: ' .. domain,
}
