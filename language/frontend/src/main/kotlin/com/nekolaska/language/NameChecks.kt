package com.nekolaska.language

import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAstBindings

/** Shared by application binding, diagnostics and import collision checks. */
object ScopeFunctions {
    fun contains(name: String) = name == "apply" || name == "also" || name == "let"
}

/** Missing reads only. The legacy host can inject globals, so only suggest likely typos there. */
internal object NameChecks {
    private val known = setOf(
        "_G", "_VERSION", "_ENV", "assert", "collectgarbage", "dofile", "error", "getmetatable",
        "ipairs", "load", "loadfile", "next", "pairs", "pcall", "print", "rawequal", "rawget",
        "rawlen", "rawset", "require", "select", "setmetatable", "tonumber", "tostring", "type",
        "warn", "xpcall", "coroutine", "debug", "io", "math", "os", "package", "string", "table",
        "utf8", "bit32", "unpack", "loadstring", "module", "getfenv", "setfenv", "import",
        "java", "ui", "res", "await", "activity", "service", "this", "luajava", "task", "thread", "timer"
    ) + TaskApi.namespaces + ApplicationNames.nativePage + "xTask"

    fun scan(root: LuaAst.Block, tokens: List<LuaToken>, facts: SemanticFacts = SemanticFacts(root, tokens),
             strict: Boolean = false, onFix: (Int, Int) -> Unit = { _, _ -> },
             report: (Int, String) -> Unit) {
        if (tokens.size > LuaToken.MAX_TOKENS) return
        var dynamic = false
        facts.index.visit { node ->
            if (node is LuaAst.Error || node is LuaAst.Import && node.paths.any {
                    val path = tokens[it.start].literal as? String
                    path == null || path.endsWith(".*")
                }) dynamic = true
        }
        if (dynamic) return

        val written = hashSetOf<String>()
        val declarations = linkedSetOf<String>()
        val reads = mutableListOf<Int>()
        for (i in tokens.indices) {
            val word = tokens[i].text
            val owner = facts.owners[i]
            if (owner == i && word.length in 4..64) declarations.add(word)
            if (owner != -1 || strict && (word == "Task" || ScopeFunctions.contains(word))) continue
            if (word == "_G" || word == "setfenv") return
            if (facts.index.role(i) == "W") written.add(word)
            else if (word !in known && word.length <= 64) reads.add(i)
        }

        // Never choose between equally plausible spellings. A second binding pass checks
        // all proposals together, including initializer order, shadowing and captures.
        val candidates = mutableMapOf<Int, String>()
        val pending = linkedMapOf<String, Int>()
        for (i in reads) {
            val name = tokens[i].text
            if (name in written || name in pending) continue
            if (pending.size == 32) break
            pending[name] = i
            if (name.length >= 4 && declarations.size <= 512 && facts.index.role(i) == "R")
                declarations.singleOrNull { near(it, name) }?.let { candidates[i] = it }
        }
        val visible = mutableMapOf<Int, Int>()
        if (candidates.isNotEmpty()) {
            val probe = tokens.toMutableList()
            for ((i, replacement) in candidates) {
                probe[i] = object : LuaToken by tokens[i] { override val text = replacement }
            }
            LuaAstBindings.visit(probe, root) { use, declaration, _ ->
                candidates[use]?.takeIf { declaration >= 0 && tokens[declaration].text == it }
                    ?.let { visible[use] = declaration }
            }
        }
        for ((name, i) in pending) {
            val declaration = visible[i]
            if (declaration != null) {
                onFix(i, declaration)
                report(i, "未找到 $name，是否想输入 ${tokens[declaration].text}？")
            } else if (strict) report(i, "当前作用域未找到名称 $name")
        }
    }

    /** One insertion, deletion, substitution or adjacent transposition. */
    private fun near(a: String, b: String): Boolean {
        if (a.length < b.length) return near(b, a)
        if (a.length - b.length > 1 || a == b) return false
        var i = 0
        while (i < b.length && a[i] == b[i]) i++
        if (a.length > b.length) return a.regionMatches(i + 1, b, i, b.length - i)
        return a.regionMatches(i + 1, b, i + 1, a.length - i - 1) ||
            (i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] &&
                a.regionMatches(i + 2, b, i + 2, a.length - i - 2))
    }
}
