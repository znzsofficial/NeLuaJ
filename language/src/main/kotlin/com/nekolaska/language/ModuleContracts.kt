package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** One bounded project check. Only signatures and call sites survive the file pass.
 * No disk reads, module execution, source rewriting or persistent cache. */
class ModuleContracts {
    private data class Signature(val range: IntRange, val params: List<String?>, val result: String?, val async: Boolean)
    private data class Site(val path: String, val line: Int, val module: String, val member: String?,
                            val args: List<String?>, val open: Boolean, val expected: String?, val awaited: Boolean)
    private val exports = mutableMapOf<String, Map<String, Signature>>()
    private val entries = mutableMapOf<String, Signature>()
    private val unsafe = mutableSetOf<String>()
    private val sites = mutableListOf<Site>()
    private var available = true

    fun exclude(module: String) { unsafe.add(module) }

    fun analyze(path: String, source: String): ModernLua.Result {
        val (result, checked) = NeLuaSource.checked(source)
        val tree = result.parsed ?: return result
        val name = ApplicationModules.name(path) ?: return result
        if (!available || result.issues.isNotEmpty()) return result
        try {
            val file = FileFacts(tree, checked ?: ModernTypes(result, tree))
            if (name in exports) unsafe.add(name)
            exports[name] = file.signatures()
            file.entry?.let { entries[name] = it }
            file.calls(path)
        } catch (_: IllegalStateException) {
            available = false
        } catch (_: StackOverflowError) {
            available = false
        }
        return result
    }

    fun warnings(limit: Int = 32): List<String> {
        if (!available || limit <= 0) return emptyList()
        val out = mutableListOf<String>()
        for (site in sites.sortedWith(compareBy({ it.path }, { it.line }))) {
            if (out.size >= limit) break
            val worker = site.member == null
            val label = if (worker) "Worker ${site.module}" else "${site.module}.${site.member}"
            fun warn(text: String) {
                if (out.size < limit) out.add("${site.path}:${site.line} · $label $text")
            }
            if (worker && site.module !in exports && site.module !in unsafe) warn("找不到工程模块")
            if (site.module in unsafe) continue
            val fn = if (worker) entries[site.module] ?: continue
                else exports[site.module]?.get(site.member) ?: continue
            if (!site.open && site.args.size !in fn.range) {
                val count = if (fn.range.first == fn.range.last) fn.range.first.toString() else fn.range.toString()
                warn("预计接收 $count 个参数，实际传入 ${site.args.size} 个")
            }
            for (i in 0 until minOf(fn.params.size, site.args.size)) {
                val actual = site.args[i] ?: continue
                val expected = fn.params[i] ?: continue
                if (mismatch(expected, actual)) warn("第 ${i + 1} 个参数需要 $expected，实际为 $actual")
            }
            if ((if (worker) site.awaited else fn.async == site.awaited) && fn.result != null && site.expected != null &&
                mismatch(site.expected, fn.result)) warn("返回 ${fn.result}，此处需要 ${site.expected}")
        }
        return out
    }

    // Nominal names belong to their declaring module. Never equate two shapes by spelling.
    private fun mismatch(expected: String, actual: String): Boolean {
        val base = expected.removeSuffix("?")
        val given = actual.removeSuffix("?")
        if (!LuaPrimitives.isBuiltin(base) || !LuaPrimitives.isBuiltin(given)) return false
        if (actual == "nil" && expected.endsWith('?')) return false
        return actual.endsWith('?') && !expected.endsWith('?') || LuaPrimitives.incompatible(base, given)
    }

    private inner class FileFacts(val tree: ModernLua.Parsed, val types: ModernTypes) {
        val tokens = tree.tokens
        val facts = tree.facts
        val owners = facts.owners
        val statements = tree.tree.statements
        fun word(node: Node) = tokens[node.start].text
        var entry: Signature? = null
        private val known = mutableMapOf<FunctionExpr, Signature>()

        private fun signature(fn: FunctionExpr) = known.getOrPut(fn) {
            Signature(ArityChecks.range(fn, tokens), fn.parameters.map {
                val type = types.declared(it.start)
                if (type != null && it.start in fn.defaults && !type.endsWith('?')) "$type?" else type
            }, types.returnType(fn), fn.async)
        }

        fun signatures(): Map<String, Signature> {
            val result = (statements.lastOrNull() as? Return)?.values?.singleOrNull() ?: return emptyMap()
            if (result is FunctionExpr && !result.vararg) entry = signature(result)
            val functions = mutableMapOf<Int, FunctionExpr>()
            val table = (result as? Name)?.let { owners[it.start] }
            if (table != null && (table < 0 || table in facts.mutable)) return emptyMap()
            val allowed = hashSetOf(result.start, table ?: -1)
            var constructor = result as? Table
            val members = mutableMapOf<String, Expr>()
            for (stmt in statements) {
                when (stmt) {
                    is Local -> if (stmt.names.size == 1 && stmt.destructure.isEmpty()) {
                        val id = stmt.names.single().start
                        val init = stmt.values.singleOrNull()
                        if (id == table) constructor = init as? Table
                        if (init is FunctionExpr) functions[id] = init
                    }
                    is FunctionDecl -> if (stmt.local) functions[stmt.target.start] = stmt.function
                    else -> Unit
                }
                if (table == null) continue
                val (target, value) = when (stmt) {
                    is FunctionDecl -> stmt.target to stmt.function
                    is Assign -> if (stmt.op == "=") stmt.targets.singleOrNull() to stmt.values.singleOrNull() else continue
                    else -> continue
                }
                if (target !is Member || target.method || target.base !is Name || owners[target.start] != table || value == null) continue
                allowed.add(target.start)
                if (members.put(word(target.key), value) != null) return emptyMap()
            }
            // Reject aliases, conditional/dynamic writes and any unexplained escape.
            if (table != null) functions[table]?.takeUnless { it.vararg }?.let { entry = signature(it) }
            if (table != null && owners.indices.any { owners[it] == table && it !in allowed }) return emptyMap()
            for (field in (constructor ?: return emptyMap()).fields) {
                val key = field.key as? Name ?: return emptyMap()
                if (field.computed || members.put(word(key), field.value) != null) return emptyMap()
            }
            val signatures = mutableMapOf<String, Signature>()
            for ((key, value) in members) {
                val fn = when (value) {
                    is FunctionExpr -> value
                    is Name -> functions[owners[value.start].takeUnless { it in facts.mutable }]
                    else -> null
                } ?: continue
                if (fn.vararg) continue
                signatures[key] = signature(fn)
            }
            return signatures
        }

        fun calls(path: String) {
            val imports = mutableMapOf<Int, String>()
            val consumed = hashSetOf<Call>()
            val awaited = mutableMapOf<Expr, Call>()
            val expected = mutableMapOf<Expr, String>()
            fun requireName(expr: Expr?): String? {
                val call = expr as? Call ?: return null
                if (call.callee !is Name || word(call) != "require" || owners[call.start] != -1) return null
                val arg = call.arguments.singleOrNull() as? Literal ?: return null
                return tokens[arg.start].literal as? String
            }
            facts.index.visit { node ->
                when (node) {
                    is Local -> if (node.destructure.isEmpty()) {
                        val init = node.values.singleOrNull()
                        val id = node.names.singleOrNull()?.start
                        if (init != null && id != null) {
                            types.declared(id)?.let { expected[init] = it }
                            requireName(init)?.let {
                                imports[id] = it
                                consumed.add(init as Call)
                            }
                        }
                    }
                    is Return -> node.values.firstOrNull()?.let { value ->
                        types.expectedReturn(node)?.let { expected[value] = it }
                    }
                    is Call -> if (node.prefixAwait) awaited[node.arguments.single()] = node
                    else -> Unit
                }
            }
            val used = hashSetOf<Int>()
            facts.index.visit { node ->
                if (node !is Call) return@visit
                if (node !in consumed) requireName(node)?.let(unsafe::add)
                val target = node.callee as? Member ?: return@visit
                if (target.method || target.base !is Name) return@visit
                val receiver = owners[target.start]
                val worker = receiver == -1 && word(target) == "Task" && word(target.key) == "request"
                fun string(i: Int) = (node.arguments.getOrNull(i) as? Literal)?.let { tokens[it.start].literal as? String }
                val module = if (worker) {
                    if (string(0) != "worker") return@visit
                    string(1)?.takeIf { it.length <= 240 } ?: return@visit
                } else imports[receiver] ?: return@visit
                if (!worker) used.add(target.start)
                val args = if (worker) node.arguments.drop(2) else node.arguments
                val wait = awaited[node]
                sites.add(Site(path, tokens[target.start].line, module, if (worker) null else word(target.key),
                    args.map { types.infer(it) }, ArityChecks.openResult(args.lastOrNull(), tokens),
                    expected[wait ?: node], wait != null))
                check(sites.size <= 4096)
            }
            for (i in owners.indices) {
                val module = imports[owners[i]] ?: continue
                if (i != owners[i] && i !in used) unsafe.add(module)
            }
        }
    }
}
