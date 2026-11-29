package com.nekolaska.mcp.server

/** Offsets in the original text; next includes the original line ending, if any. */
internal inline fun forEachMcpLine(text: String, visit: (line: Int, start: Int, end: Int, next: Int) -> Unit) {
    var start = 0
    var line = 1
    while (start < text.length) {
        var end = start
        while (end < text.length && text[end] != '\r' && text[end] != '\n') end++
        var next = end
        if (next < text.length && text[next] == '\r') next++
        if (next < text.length && text[next] == '\n') next++
        visit(line++, start, end, next)
        start = next
    }
}
