package com.nekolaska.editor

import com.nekolaska.layout.LayoutSpec.Kind
import com.nekolaska.layout.ViewMethod

/** Link compact, file-local facts after the entire snapshot (including drafts) is known. */
internal object ViewReferences {
    class Use(val module: String, val line: Int, val id: String, val method: String?, val alias: Boolean)
    private val methods = ViewMethod.values().associateBy { it.name }

    fun collect(source: String): List<Use> {
        if (!LayoutViewHints.possible(source)) return emptyList()
        return try {
            val tokens = LuaBufferTokens.read(source)
            val scopes = LuaScopes(tokens)
            val modules = mutableMapOf<Int, LayoutViewHints.Binding?>()
            val outputs = mutableSetOf<Int>()
            for (i in 5 until tokens.size) {
                if (tokens[i - 5].text == "loadlayout" && tokens[i].text == ")")
                    outputs.add(scopes.declaration(i - 1))
            }
            val uses = mutableListOf<Use>()
            for (i in 0 until tokens.size - 2) {
                if (tokens[i].kind != "name" || tokens[i + 1].text != "." ||
                    tokens[i + 2].kind != "name" || scopes.field(i)) continue
                val binding = scopes.declaration(i)
                if (binding < 1 || binding !in outputs && tokens.getOrNull(binding + 4)?.text !in setOf("inflate", "show")
                    && tokens.getOrNull(binding + 6)?.text != "show") continue
                if (binding !in modules) {
                    modules[binding] = LayoutViewHints.module(tokens, scopes, i)
                }
                val module = modules[binding] ?: continue
                val id = tokens[i + 2].text
                val method = if (!module.java && tokens.getOrNull(i + 3)?.text == "." &&
                    tokens.getOrNull(i + 5)?.text == "(") tokens[i + 4].text else null
                if (!module.java && method == null) continue
                if (id.length <= 64 && (method == null || method.length <= 64))
                    uses.add(Use(module.spec.replace('/', '.'), tokens[i + 2].line, id, method, module.alias))
                if (uses.size >= 128) break
            }
            uses
        } catch (_: IllegalStateException) {
            emptyList()
        }
    }

    class Index {
        private val layouts = mutableMapOf<String, Map<String, Kind>>()
        private val callers = linkedMapOf<String, List<Use>>()

        fun add(module: String, path: String, facts: ProjectAnalysis.Facts) {
            facts.widgets?.let { layouts[module] = it }
            if (facts.views.isNotEmpty()) callers[path] = facts.views
        }

        fun report(advice: MutableList<String>, syncUi: Boolean) {
            for ((path, uses) in callers) for (use in uses) {
                if (advice.size >= 32) return
                if (use.alias && !syncUi) continue
                val layout = layouts[use.module] ?: continue
                val kind = layout[use.id]
                val reason = when {
                    kind == null -> "${use.module} 中没有控件 ID ${use.id}"
                    use.method == null -> continue
                    methods[use.method]?.allowed(kind) != true -> "$kind 控件 ${use.id} 不支持 ${use.method}()"
                    else -> continue
                }
                val warning = "$path:${use.line}：$reason"
                if (warning !in advice) advice.add(warning)
            }
        }
    }
}
