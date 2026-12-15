package com.nekolaska.editor

import com.nekolaska.editor.EditorDiagnostics.MissingMember
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** LuaJ++ menu compatibility only. Keep its one-based arrays and sparse metadata out of analysis. */
object LegacyDiagnostics {
    @JvmStatic fun problems(items: List<EditorDiagnostics.Problem>?): LuaTable? {
        if (items == null) return null
        return LuaTable().apply {
            items.forEachIndexed { index, item ->
                set(index + 1, LuaTable().apply {
                    set("offset", item.offset)
                    set("label", item.label)
                })
            }
        }
    }

    internal fun report(result: EditorDiagnostics.Report?): LuaValue {
        if (result == null) return LuaValue.NIL
        return LuaTable().apply {
            set("checked", result.checked)
            if (result.partial) set("partial", LuaValue.TRUE)
            result.findings.forEachIndexed { index, entry ->
                val member = entry.member
                set(index + 1, LuaModuleChain.identity(entry.spec, File(entry.path), entry.version).apply {
                    set("relative", member.relative)
                    set("symbol", member.symbol)
                    set("offset", member.offset)
                    set("line", member.line)
                    set("column", entry.column)
                })
            }
        }
    }

    // Read only the bounded, confirmed rows even when the scan was partial.
    @JvmStatic fun members(items: LuaTable?): List<MissingMember> {
        if (items == null) return emptyList()
        return buildList {
            for (i in 1..minOf(items.rawlen(), EditorDiagnostics.MAX_MODULE_ISSUES)) {
                val row = items.rawget(i)
                if (!row.istable()) continue
                val offset = row.rawget("offset")
                val line = row.rawget("line")
                val symbol = row.rawget("symbol")
                val path = row.rawget("relative")
                if (!offset.isint() || !line.isint() || symbol.type() != LuaValue.TSTRING ||
                    symbol.rawlen() !in 1..EditorDiagnostics.MAX_SYMBOL || path.type() != LuaValue.TSTRING ||
                    path.rawlen() !in 1..4096) continue
                add(MissingMember(offset.toint(), line.toint(), symbol.tojstring(), path.tojstring()))
            }
        }
    }
}
