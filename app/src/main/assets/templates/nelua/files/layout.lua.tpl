--!nelua
return {
    "Column", id = "page", padding = 24, gap = 12,
    { "Text", id = "title", text = {{appNameLua}}, textSize = 24, bold = true },
    { "Text", id = "value", text = "0", textSize = 32 },
    { "Button", id = "increment", text = "+1" },
}
