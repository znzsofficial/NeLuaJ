package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** Compatibility boundary for the IDE's one-based module rows and dependency chain. */
object LuaMembers {
    internal fun identity(spec: String, file: File, version: String) = LuaTable().apply {
        set("spec", spec)
        set("module", file.path)
        set("version", version)
    }

    @JvmStatic fun valid(root: String, path: String, item: LuaTable): Boolean {
        return try {
            val links = mutableListOf<LuaModuleChain.Link>()
            var link: LuaValue = item
            while (!link.isnil()) {
                if (links.size == LuaModuleChain.MAX_FILES) return false
                links.add(LuaModuleChain.Link(link.get("spec").checkjstring(),
                    File(link.get("module").checkjstring()), link.get("version").checkjstring()))
                link = link.get("dependency")
            }
            LuaModuleChain.valid(File(root), File(path), links)
        } catch (_: Exception) { false }
    }

    @JvmStatic fun complete(root: String, path: String, text: String, caret: Int): LuaValue {
        val result = ProjectCompletion.complete(root, path, text, caret) ?: return LuaValue.NIL
        if (result.dependencies.isEmpty()) return LuaJavaCompletion.popup(result.items)
        var trace: LuaTable? = null
        for (link in result.dependencies.asReversed()) {
            val item = identity(link.spec, link.file, link.version)
            trace?.let { item.set("dependency", it) }
            trace = item
        }
        return checkNotNull(trace).apply {
            set("start", result.items.start)
            result.items.rows.forEachIndexed { index, row -> set(index + 1, LuaValue.valueOf(row.label)) }
        }
    }

    @JvmStatic fun diagnose(root: String, path: String, text: String): LuaValue =
        LegacyDiagnostics.report(scanCalls(root, path, text))

    @JvmStatic fun scanCalls(root: String, path: String, text: String) =
        ProjectCompletion.scanCalls(root, path, text)
}
