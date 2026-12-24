package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Only declarations and compact use sites survive a project scan. Import
 * resolution is repeated on every link, including when the consumer is cached. */
internal class ModuleShapes {
    data class Type(val module: String, val semantic: SemanticType) {
        constructor(module: String, raw: String) : this(module, SemanticType.of(raw))
        val name get() = requireNotNull(semantic.canonical)
        val base get() = name.removeSuffix("?")
        override fun toString() = name
    }
    private data class Import(val type: Type, val line: Int)
    private data class Term(val root: SemanticType, val fields: FieldPath = emptyList())
    private data class Check(val line: Int, val expected: Term, val actual: Term?, val keys: Set<String>?)
    private class File(val path: String, val exports: Map<String, Map<String, SemanticType>>,
                       val imports: Map<String, Import>, val checks: List<Check>)
    private val files = mutableMapOf<String, File>()
    private val ambiguous = mutableSetOf<String>()
    val cacheable get() = files.values.all { it.checks.size <= 128 && it.imports.size <= 128 && it.exports.size <= 128 }

    fun exclude(module: String) { ambiguous.add(module) }

    fun link(other: ModuleShapes) {
        ambiguous.addAll(other.ambiguous)
        for ((module, file) in other.files) if (files.put(module, file) != null) exclude(module)
    }

    fun collect(module: String, path: String, result: ModernLua.Result, types: ModernTypes) {
        val tree = result.parsed ?: return
        val imports = tree.typeImports.mapValues { (_, ref) ->
            Import(Type(ref.module, ref.name), tree.tokens[ref.pathToken].line)
        }
        val exports = tree.exportedTypes.associateWith { name ->
            tree.fieldContracts.getValue(name)
        }
        val checks = if (imports.isEmpty()) emptyList() else Collector(tree, types, imports.keys).collect()
        if (files.put(module, File(path, exports, imports, checks)) != null) exclude(module)
    }

    // Never treat a spelling such as pkg.Row or a private Row as an exported identity.
    private fun identity(type: Type): Type? {
        if (type.module in ambiguous || type.semantic.narrowed(true) !is SemanticType.Named) return null
        val file = files[type.module] ?: return null
        val target = file.imports[type.base]?.type ?: Type(type.module, type.semantic.narrowed(true))
        if (target.module in ambiguous || files[target.module]?.exports?.containsKey(target.name) != true) return null
        return target
    }

    private fun fields(id: Type) = files.getValue(id.module).exports.getValue(id.name)

    fun project(type: Type, path: FieldPath): Type? {
        var current = type
        for (key in path) {
            val id = identity(current) ?: return null
            current = Type(id.module, fields(id)[key] ?: return null)
        }
        return current
    }

    fun fieldsAt(type: Type, path: FieldPath): Map<String, String>? {
        val projected = project(type, path) ?: return null
        if (projected.semantic is SemanticType.Nullable) return null
        return identity(projected)?.let(::fields)?.mapValues { requireNotNull(it.value.canonical) }
    }

    // Mutable containers compare by identity after resolving all their leaves.
    // A private or unknown leaf keeps the whole comparison inconclusive.
    private fun key(module: String, type: SemanticType): SemanticType? {
        return when (type) {
            SemanticType.Unknown -> null
            SemanticType.Nil -> type
            is SemanticType.Named -> if (LuaPrimitives.isBuiltin(type.name)) type else {
                val id = identity(Type(module, type.name)) ?: return null
                SemanticType.Named("${id.module}.${id.name}")
            }
            is SemanticType.Nullable -> SemanticType.Nullable(key(module, type.value) ?: return null)
            is SemanticType.ListType -> SemanticType.ListType(key(module, type.element) ?: return null)
            is SemanticType.MapType -> SemanticType.MapType(key(module, type.key) ?: return null,
                key(module, type.element) ?: return null)
            is SemanticType.Callback -> SemanticType.Callback(type.parameters.map { key(module, it) ?: return null },
                type.returns.map { key(module, it) ?: return null })
            is SemanticType.Tuple -> SemanticType.Tuple(type.slots.map { key(module, it) ?: return null })
        }
    }

    fun display(type: Type): String {
        val resolved = key(type.module, type.semantic)?.canonical ?: return type.name
        return if (resolved == type.name) resolved else "${type.name} ($resolved)"
    }

    private fun SemanticType.container() = this is SemanticType.ListType || this is SemanticType.MapType

    fun mismatch(expected: Type, actual: Type): Boolean {
        val wanted = expected.semantic
        val given = actual.semantic
        if (wanted === SemanticType.Unknown || given === SemanticType.Unknown) return false
        val target = wanted.narrowed(true)
        val source = given.narrowed(true)
        val nullableMismatch = given is SemanticType.Nullable && wanted !is SemanticType.Nullable
        if (target.container() && source.container()) {
            val left = key(expected.module, target) ?: return false
            val right = key(actual.module, source) ?: return false
            return left != right || nullableMismatch
        }
        val left = identity(expected)
        val right = identity(actual)
        val a = expected.base
        val b = actual.base
        if (left != null && right != null) return left != right || nullableMismatch
        if (left != null) return LuaPrimitives.isBuiltin(b) && b != "table" && !(given === SemanticType.Nil && wanted is SemanticType.Nullable)
        if (right != null) return LuaPrimitives.isBuiltin(a) && a != "table"
        if (!LuaContainer.portable(target) || !LuaContainer.portable(source)) return false
        return wanted.rejects(given)
    }

    fun warnings(limit: Int): MutableList<String> {
        val out = mutableListOf<String>()
        for ((module, file) in files.toSortedMap()) {
            if (module in ambiguous) continue
            for ((alias, ref) in file.imports) {
                if (out.size >= limit) return out
                if (identity(Type(module, alias)) == null) {
                    val reason = when (ref.type.module) {
                        in ambiguous -> "模块名不唯一"
                        !in files -> "找不到类型模块"
                        else -> "模块未导出类型"
                    }
                    out.add("${file.path}:${ref.line} · $reason ${ref.type.module}.${ref.type.name}")
                }
            }
            fun resolve(term: Term) = project(Type(module, term.root), term.fields)
            for (check in file.checks.sortedBy { it.line }) {
                if (out.size >= limit) return out
                val expected = resolve(check.expected) ?: continue
                val label = (listOf(check.expected.root.canonical) + check.expected.fields).joinToString(".")
                val at = "${file.path}:${check.line} · $label"
                val actual = check.actual?.let(::resolve)
                if (actual != null && mismatch(expected, actual)) {
                    out.add("$at 需要 ${display(expected)}，实际为 ${display(actual)}")
                } else if (check.keys != null) {
                    val id = identity(expected) ?: continue
                    for ((key, field) in fields(id)) {
                        if (out.size >= limit) return out
                        if (key !in check.keys && field !== SemanticType.Nil && field !is SemanticType.Nullable) out.add("$at 缺少字段 $key")
                    }
                }
            }
        }
        return out
    }

    /** A path is relative to a lexical type binding, never a table's runtime name. */
    private class Collector(val tree: ModernLua.Parsed, val types: ModernTypes, val imports: Set<String>) {
        val checks = mutableListOf<Check>()
        val facts = tree.facts
        private var remaining = 4096
        private fun Term.imported() = (root.narrowed(true) as? SemanticType.Named)?.name in imports

        private fun term(expr: Expr): Term? {
            if (expr is Group) return term(expr.value)
            types.inferred(expr)?.let { return Term(it) }
            val (base, path) = facts.tables.path(expr) ?: return null
            if (path.isEmpty()) return null
            val root = types.inferred(base) ?: return null
            return Term(root, path).takeIf { it.imported() }
        }

        private fun check(expected: Term?, value: Expr?) {
            if (expected == null || value == null || remaining <= 0) return
            remaining -= 1 + expected.fields.size
            if (value is Group) return check(expected, value.value)
            if (value is Table && expected.fields.isEmpty()) {
                val container = LuaContainer.of(expected.root)
                if (container != null) {
                    for (field in value.fields) {
                        if (remaining <= 0) break
                        check(Term(container.lookup), field.value)
                    }
                    return
                }
            }
            val line = tree.tokens[value.start].line
            val actual = term(value)
            if (!expected.imported() && actual?.imported() != true) return
            val items = if (value is Table && expected.fields.size < MAX_RESULT_PATH) facts.tables.items(value) else null
            checks.add(Check(line, expected, actual, items?.keys?.toSet()))
            if (items != null) for ((key, expr) in items) {
                if (remaining <= 0) break
                check(Term(expected.root, expected.fields + key), expr)
            }
        }

        fun collect(): List<Check> {
            tree.index.visit { node ->
                if (remaining <= 0) return@visit
                when (node) {
                    is Local -> if (node.destructure.isEmpty()) node.names.forEachIndexed { i, name ->
                        check(types.declaration(name.start)?.let(::Term), node.values.getOrNull(i))
                    }
                    is Assign -> if (node.op == "=") node.targets.forEachIndexed { i, target ->
                        val expected = if (target is Name) types.declaration(facts.owners[target.start])?.let(::Term) else term(target)
                        check(expected, node.values.getOrNull(i))
                    }
                    is Return -> {
                        val result = types.expectedReturn(node) ?: return@visit
                        val slots = if (result is SemanticType.Tuple) result.slots else listOf(result)
                        node.values.forEachIndexed { i, expr -> check(slots.getOrNull(i)?.let(::Term), expr) }
                    }
                    is Call -> {
                        val fn = facts.callTargets.resolve(node.callee) ?: return@visit
                        node.arguments.forEachIndexed { i, expr ->
                            val param = fn.parameters.getOrNull(i) ?: return@forEachIndexed
                            check(types.parameterContract(fn, param)?.let(::Term), expr)
                        }
                    }
                    else -> Unit
                }
            }
            return checks
        }
    }
}
