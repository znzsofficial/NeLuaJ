return function(reason, found)
    if reason == nil then
        if found == true then return "目录中有 " end
        return "目录中没有 "
    end
    if reason == "timeout" then return "请求超时" end
    if reason == "network" then return "网络连接失败" end
    if reason == "http" then return "目录服务异常" end
    return "无法读取目录"
end
