package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** Conversion at the old controller boundary. Keep Lua objects out of the editor index. */
object LegacyNavigation {
    @JvmStatic fun locate(root: String, path: String, source: String, caret: Int): LuaValue {
        val target = LuaDefinitions.resolve(File(root), File(path), source, caret) ?: return LuaValue.NIL
        return LuaTable().apply {
            set("path", target.path)
            set("offset", target.offset)
            target.version?.let { set("version", it) }
        }
    }

    @JvmStatic fun search(root: String, path: String, text: String, caret: Int): LuaValue =
        LuaReferences.find(File(root), File(path), text, caret)?.toLua(File(root)) ?: LuaValue.NIL

    // Recheck both module resolutions after the dialog. EditorUtil.load checks the hit's
    // version on the actual read. Session identity protects the live buffer in both roles.
    @JvmStatic fun confirm(root: String, path: String, list: LuaTable, hit: LuaTable): Boolean = try {
        LuaReferences.confirm(File(root), File(path), File(list.get("module").checkjstring()),
            list.get("origin").optjstring(""), list.get("moduleVersion").optjstring(""),
            File(hit.get("path").checkjstring()), hit.get("spec").checkjstring())
    } catch (_: Exception) { false }

    @JvmStatic fun list(text: String, query: String): LuaValue {
        return try {
            val items = LuaOutline.entries(text, query) ?: return LuaValue.NIL
            LuaTable().apply {
                if (items.size > LuaOutline.MAX_ITEMS) set("partial", LuaValue.TRUE)
                items.take(LuaOutline.MAX_ITEMS).forEachIndexed { i, entry ->
                    set(i + 1, LuaTable().apply {
                        set("offset", entry.offset)
                        set("label", "L${entry.line}    ${entry.label}")
                    })
                }
            }
        } catch (_: RuntimeException) { LuaValue.NIL }
          catch (_: StackOverflowError) { LuaValue.NIL }
    }

    @JvmStatic fun describe(text: String, caret: Int): LuaValue {
        val info = LuaSymbolHints.lookup(text, caret) ?: return LuaValue.NIL
        val row = LuaTable().apply {
            set("label", info.name)
            set("kind", "local")
            set("role", info.role)
            set("line", info.line)
            info.type?.let { set("type", it) }
            info.source?.let { set("source", it) }
            if (info.editable) set("rename", LuaValue.TRUE)
        }
        return LuaTable().apply { set(1, row) }
    }

    @JvmStatic fun preview(text: String, caret: Int, next: String): LuaValue {
        return try {
            val plan = LuaLocalEdits.plan(text, caret, next) ?: return LuaValue.NIL
            LuaTable().apply {
                set("start", plan.start)
                set("length", plan.end - plan.start)
                set("replacement", plan.replacement)
                set("caret", plan.caret)
                set("count", plan.lines.size)
                set("lines", plan.lines.distinct().joinToString(", ", limit = 12, truncated = "…"))
            }
        } catch (_: RuntimeException) { LuaValue.NIL }
          catch (_: StackOverflowError) { LuaValue.NIL }
    }
}

internal fun LuaReferences.Result.toLua(root: File) = LuaTable().apply {
    set("module", module.path)
    set("symbol", symbol)
    version?.let { set("moduleVersion", it) }
    origin?.let { set("origin", it) }
    if (partial) set("partial", LuaValue.TRUE)
    hits.forEachIndexed { i, hit ->
        set(i + 1, LuaTable().apply {
            set("path", hit.file.path)
            set("spec", hit.spec)
            set("offset", hit.offset)
            val location = "${hit.file.relativeTo(root).invariantSeparatorsPath}:${hit.line}:${hit.column}"
            set("label", location)
            hit.role?.let { set("role", it.substringBefore(' ')) }
            hit.role?.substringAfter(" · ", "")?.takeIf { it.isNotEmpty() }?.let { set("type", it) }
            hit.source?.let { set("source", it) }
            hit.version?.let { set("version", it) }
        })
    }
}
