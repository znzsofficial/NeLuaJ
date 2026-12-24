return {
    "Column", padding=20, gap=12,
    {"Text", text="Lua 版本查询", textSize=24, bold=true},
    {"Input", id="version", hint="版本号，例如 5.4.7", singleLine=true},
    {"Button", id="search", text="查询源码包"},
    {"Text", id="saved", text="正在读取收藏…"},
    {"Text", id="status", text=""}
}
