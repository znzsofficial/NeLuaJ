return {
    "Column", id = "page", background = "?color/background", padding = 16, gap = 10,
    { "Row", gap = 4,
        { "Text", text = "@string/brand", textColor = "?color/primary", textSize = 13, bold = true, weight = 1 },
        { "Button", id = "catalog", style = "@style/Action", text = "@string/catalog" },
        { "Button", id = "finish", style = "@style/Action", text = "@string/finish", bold = false }
    },
    { "Text", id = "topic", style = "@style/Heading", text = "@string/title" },
    { "Column", background = "?color/surface", padding = 18, gap = 16, weight = 1, height = "wrap",
        { "Row", gap = 6,
            { "Text", id = "position", style = "@style/Caption", text = "@string/loading", weight = 1, bold = true },
            { "Button", id = "master", style = "@style/Action", text = "@string/master" }
        },
        { "Text", id = "face", textColor = "?color/text", textSize = 22 }
    },
    { "Button", id = "flip", style = "@style/Action", text = "@string/reveal", textSize = 18, padding = 14 },
    { "Row", gap = 4,
        { "Button", id = "prev", style = "@style/Action", text = "@string/previous", weight = 1, bold = false },
        { "Button", id = "online", style = "@style/Action", text = "@string/online", weight = 1 },
        { "Button", id = "next", style = "@style/Action", text = "@string/next", weight = 1, bold = false }
    },
    { "Text", id = "status", style = "@style/Caption" }
}
