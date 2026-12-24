package com.nekolaska.language

import com.nekolaska.editor.LuaAst.Binary
import com.nekolaska.editor.LuaAst.Interpolated
import com.nekolaska.editor.LuaAst.Conditional
import com.nekolaska.editor.LuaAst.FunctionExpr
import com.nekolaska.editor.LuaAst.Call
import com.nekolaska.editor.LuaAst.Member
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.editor.LuaAstBindings

/** Explicit experimental dialect. Every public offset addresses the original UTF-16 input. */
object ModernLua {
    data class Annotation(val name: String, val offset: Int, val type: String,
                          val semanticType: SemanticType = SemanticType.of(type), val range: IntRange = IntRange.EMPTY)
    /** Original token indices. Without an alias the path also declares the local type name. */
    data class TypeImport(val module: String, val name: String, val token: Int, val pathToken: Int)
    data class Issue(val offset: Int, val message: String)

    fun syntaxIssue(tokens: List<LuaToken>, length: Int, error: LuaAstParser.Failure, modern: Boolean): Issue {
        val at = tokens.getOrNull(error.position)
        val message = when {
            error.expected == LuaAstParser.NON_NULL_KEY -> "Map 的键类型不能为 nil 或可空类型"
            error.expected == LuaAstParser.TYPE_DEPTH -> "类型嵌套超过 ${LuaAstParser.MAX_DEPTH} 层"
            error.expected == "name" -> if (modern) "此处需要标识符或类型名" else "此处需要标识符"
            error.expected != null -> "此处缺少 " + error.expected
            modern && tokens.getOrNull(error.position - 1)?.text == "?" -> "空值合并符后缺少表达式"
            at == null -> "语句不完整，请检查表达式和结束符"
            else -> "无法解析此处的语法，请检查附近的表达式"
        }
        return Issue(at?.start ?: length, message)
    }
    class Parsed internal constructor(
        val tokens: List<LuaToken>, val tree: com.nekolaska.editor.LuaAst.Block,
        val guarded: Set<Member>, val returnTypes: Map<Int, String>,
        val shapeNames: Map<String, Int> = emptyMap(),
        private val typeRanges: List<IntRange> = emptyList(),
        val exportedTypes: Set<String> = emptySet(),
        val typeImports: Map<String, TypeImport> = emptyMap(),
        val returnContracts: Map<Int, SemanticType> = emptyMap(),
        val fieldContracts: Map<String, Map<String, SemanticType>> = emptyMap(),
        /** Type expression span keyed by the original declaration offset (closing ')' for returns). */
        val contractRanges: Map<Int, IntRange> = emptyMap()
    ) {
        /** Keep qualified names distinct from file-local shapes, even in nested containers. */
        fun visitAnnotationNames(visit: (index: Int, shape: Int?) -> Unit) {
            for (range in typeRanges) for (index in range.first + 2..range.last) {
                val token = tokens[index]
                if (token.kind != "name") continue
                val next = if (index < range.last) tokens[index + 1].text else null
                val simple = tokens[index - 1].text != "." && next != "." && next != "<"
                visit(index, if (simple) shapeNames[token.text] else null)
            }
        }

        val index by lazy { com.nekolaska.editor.LuaAstIndex(tree) }
        internal val facts by lazy { SemanticFacts(tree, tokens, index) }
        internal var typeAnalysisCount = 0
            private set

        internal fun recordTypeAnalysis() { typeAnalysisCount++ }
    }
    enum class InputFailure { LIMIT, UNSUPPORTED }

    /** A missing code string means the generated UTF-8 text exceeded its own budget. */
    class Expansion internal constructor(val code: String?, private val offsets: IntArray? = null) {
        fun originalOffset(generated: Int): Int? {
            if (code == null || generated !in 0..code.length) return null
            return (offsets?.get(generated) ?: generated).takeIf { it >= 0 }
        }
    }

    const val EXPANSION_LIMIT = "展开后的代码超过 128 KiB，请拆分模块"

    data class Result(
        val editorText: String, val annotations: List<Annotation>, val issues: List<Issue>,
        private val output: Lazy<Expansion> = lazyOf(Expansion(editorText)),
        val parsed: Parsed? = null,
        val shapes: Map<String, Map<String, String>> = emptyMap(),
        /** Stable destructured bindings, keyed by original UTF-16 declaration offsets. */
        val patternTypes: Map<Int, String> = emptyMap(),
        val inputFailure: InputFailure? = null,
        val stableTypes: Map<Int, SemanticType> = emptyMap()
    ) {
        /** Kept off the compiler path for unannotated files and bounded for keystroke queries. */
        private var checkedEvidence: ModernTypes.Evidence? = null

        internal fun checked(issues: List<Issue>, types: ModernTypes): Result =
            copy(issues = issues, patternTypes = types.patternTypes.toMap(), stableTypes = types.stableTypes()).also {
                if (parsed != null && parsed.tokens.size <= 8192) it.checkedEvidence = types.evidence()
            }

        private inline fun <T> bounded(query: () -> T): T? = try { query() }
            catch (_: IllegalStateException) { null }
            catch (_: StackOverflowError) { null }

        private val evidence by lazy {
            checkedEvidence ?: parsed?.takeIf { it.tokens.size <= 8192 }?.let { syntax ->
                bounded {
                    val types = ModernTypes(this, syntax)
                    types.analyze(bindingsOnly = true)
                    types.evidence()
                }
            }
        }

        val semanticModel by lazy { parsed?.let { SemanticModel(it, evidence, annotations) } }

        val inferredBindings: Map<Int, String> by lazy {
            if (stableTypes.isEmpty()) evidence?.bindings().orEmpty() else buildMap {
                putAll(patternTypes)
                for ((id, type) in stableTypes) type.canonical?.let { put(id, it) }
            }
        }

        fun tableSuggestions(offset: Int) = semanticModel?.fieldsAt(offset)?.labels().orEmpty()

        val argumentTypes: Map<IntRange, String> by lazy { bounded { evidence?.query()?.argumentTypes() }.orEmpty() }

        fun expand(): Expansion = output.value
        internal val expanded get() = output.isInitialized()

        // Legacy access for callers that already require a successful expansion.
        val text: String get() = checkNotNull(expand().code) { EXPANSION_LIMIT }
        fun originalOffset(generated: Int): Int? = expand().originalOffset(generated)
    }

    private fun validateFunction(fn: FunctionExpr, parsed: Parsed): Issue? {
        val tokens = parsed.tokens
        val names = fn.parameters.map { tokens[it.start].text }
        if (names.distinct().size != names.size)
            return Issue(tokens[fn.start].start, "参数名称重复")
        if (fn.defaults.isNotEmpty()) {
            val owners = try { parsed.facts.owners } catch (_: IllegalStateException) {
                return Issue(tokens[fn.start].start, "默认参数分析超过限制")
            }
            val ids = fn.parameters.mapTo(hashSetOf()) { it.start }
            for ((id, expr) in fn.defaults) {
                for (i in expr.start until expr.stop) {
                    if (owners[i] >= id && owners[i] in ids)
                        return Issue(tokens[i].start, "默认值只能引用前面的参数")
                }
            }
        }
        return null
    }

    private val typeIdentifier = Regex("[A-Za-z_][A-Za-z_0-9]*")

    private fun typeImport(path: LuaToken, syntax: LuaAstParser.ModernSyntax.TypeImport): TypeImport? {
        val text = path.literal as? String ?: return null
        if (path.text != "\"$text\"" && path.text != "'$text'") return null
        val module = text.substringBeforeLast('.', "")
        // Compare the canonical project identity, including the special handling of init.lua.
        if (ApplicationModules.name(module.replace('.', '/') + ".lua") != module) return null
        val name = text.substringAfterLast('.')
        if (!typeIdentifier.matches(name) || LuaAstParser.reserved(name)) return null
        return TypeImport(module, name, syntax.token, syntax.path)
    }

    @JvmStatic fun analyze(source: String): Result {
        fun reject(offset: Int, message: String, failure: InputFailure? = null) =
            Result(source, emptyList(), listOf(Issue(offset, message)), inputFailure = failure)
        val tokens = try {
            LuaLexer.tokenize(source, modern = true)
        } catch (e: LuaLexer.Unterminated) {
            return reject(e.offset, "字符串或注释未结束，请补全 " + e.delimiter)
        } catch (_: LuaLexer.LimitExceeded) {
            return reject(0, "文件超过大小或词元数量限制", InputFailure.LIMIT)
        } catch (_: LuaLexer.Unsupported) {
            return reject(0, "文件包含不支持的字符或编码", InputFailure.UNSUPPORTED)
        }
        val syntax = LuaAstParser.ModernSyntax()
        LuaAstParser.parseModern(tokens, syntax)?.let { error ->
            val issue = syntaxIssue(tokens, source.length, error, modern = true)
            return reject(issue.offset, issue.message)
        }
        val projection = StringBuilder(source)
        val typeRanges = mutableListOf<IntRange>()
        val contractRanges = mutableMapOf<Int, IntRange>()
        fun erase(range: IntRange): String {
            typeRanges.add(range)
            contractRanges[tokens[range.first].start] = tokens[range.first + 2].start until tokens[range.last].end
            for (i in range.first + 1..range.last) {
                val token = tokens[i]
                for (j in token.start until token.end) projection[j] = ' '
            }
            return (range.first + 2..range.last).joinToString("") { tokens[it].text }
        }
        val annotations = syntax.annotations.map { range ->
            val name = tokens[range.first]
            val spelling = erase(range)
            Annotation(name.text, name.start, spelling, syntax.contracts.getValue(range.first), contractRanges.getValue(name.start))
        }
        val returns = syntax.returns.associate { tokens[it.first].start to erase(it) }
        val returnContracts = buildMap {
            for (range in syntax.returns) put(tokens[range.first].start, syntax.contracts.getValue(range.first))
        }
        val fieldContracts = mutableMapOf<String, Map<String, SemanticType>>()
        val shapeNames = linkedMapOf<String, Int>()
        val shapes = linkedMapOf<String, Map<String, String>>()
        val exportedTypes = linkedSetOf<String>()
        val typeImports = linkedMapOf<String, TypeImport>()
        for (declaration in syntax.types) {
            val id = declaration.token
            val imported = if (declaration is LuaAstParser.ModernSyntax.TypeImport) {
                val path = tokens[declaration.path]
                typeImport(path, declaration) ?: return reject(path.start, "请用引号指定项目模块和类型名，例如 \"cards.Row\"")
            } else null
            val name = if (imported != null && id == imported.pathToken) imported.name else tokens[id].text
            if (LuaPrimitives.isBuiltin(name))
                return reject(tokens[id].start, "不能重新声明内建类型 $name")
            if (name in shapeNames || name in typeImports)
                return reject(tokens[id].start, "重复声明类型 $name")
            if (declaration is LuaAstParser.ModernSyntax.Shape) {
                shapeNames[name] = id
                if (declaration.exported) exportedTypes.add(name)
                val fields = linkedMapOf<String, String>()
                for (field in declaration.fields) {
                    val key = tokens[field.first]
                    if (fields.put(key.text, erase(field)) != null)
                        return reject(key.start, "$name 重复声明字段 ${key.text}")
                }
                shapes[name] = fields
                fieldContracts[name] = declaration.fields.associate { tokens[it.first].text to syntax.contracts.getValue(it.first) }
            } else {
                typeImports[name] = checkNotNull(imported)
            }
            // Erase internal comments too. Preserve line/column positions and prevent the
            // next parenthesized expression from becoming a call on a preceding statement.
            val from = tokens[declaration.range.first].start
            for (i in from until tokens[declaration.range.last].end)
                if (projection[i] != '\n' && projection[i] != '\r') projection[i] = ' '
            projection[from] = ';'
        }
        val parsed = Parsed(tokens, checkNotNull(syntax.tree), syntax.guarded, returns, shapeNames, typeRanges,
            exportedTypes, typeImports, returnContracts, fieldContracts, contractRanges)
        if (syntax.asyncDeclarations.values.any { it.local && tokens[it.start].text == "async" }) {
            LuaAstBindings.implicitAsyncConflict(tokens, parsed.tree)?.let {
                return reject(tokens[it].start, "异步函数与已有局部声明重名，请改名或显式使用 local")
            }
        }
        if (syntax.imports.isNotEmpty()) {
            ModernImports.prepare(parsed, syntax.imports, projection)?.let { return reject(it.offset, it.message) }
        }
        val protected = tokens.any { it.text == "try" || it.text == "defer" }
        if (!protected && syntax.imports.isEmpty() && syntax.operations.isEmpty() && syntax.patterns.isEmpty())
            return Result(projection.toString(), annotations, emptyList(), parsed = parsed, shapes = shapes)

        // Validate on original tokens, before any optional rendering. Prefix counts keep
        // nested operators linear even when their operands overlap.
        val variadic = IntArray(tokens.size + 1)
        for (i in tokens.indices) variadic[i + 1] = variadic[i] + if (tokens[i].text == "...") 1 else 0
        for (node in syntax.operations) {
            when {
                node is Interpolated || node is Call && node.prefixAwait -> continue
                node is FunctionExpr -> validateFunction(node, parsed)?.let { return reject(it.offset, it.message) }
                variadic[node.stop] != variadic[node.start] ->
                    return reject(tokens[node.start].start, "表达式暂不支持跨隐式函数使用变参，请先保存到局部变量")
                node is Member || node is Call -> {
                    val member = if (node is Call) node.callee as Member else node as Member
                    val op = member.base.stop
                    projection[tokens[op].start] = ' '
                }
                node is Binary -> {
                    val op = node.left.stop
                    projection.replace(tokens[op].start, tokens[op + 1].end, "==")
                }
            }
        }
        for (pattern in syntax.patterns) {
            // Preserve aliases at their original offsets in an ordinary local declaration.
            val rhs = pattern.values.single()
            val targets = pattern.names.mapTo(hashSetOf()) { it.start }
            var separator = false
            val equals = (rhs.start - 1 downTo pattern.start).first { tokens[it].text == "=" }
            for (i in pattern.start + 1 until equals) {
                if (i in targets) {
                    separator = i != pattern.names.last().start
                    continue
                }
                if (separator && tokens[i].text == ",") {
                    separator = false
                    continue
                }
                for (j in tokens[i].start until tokens[i].end) projection[j] = ' '
            }
        }
        val cleanup = if (protected) try {
            ModernCleanup.Analysis(parsed).also { analysis ->
                analysis.issue?.let { return reject(it.offset, it.message) }
            }
        } catch (_: IllegalStateException) {
            return reject(0, "清理作用域分析超过限制，请拆分文件")
        } else null

        // Default expressions and interpolation holes are executable, but hidden from
        // legacy editor consumers. Share the string when both projections coincide.
        val base = projection.toString()
        val output = lazy { ModernCompatibility.render(base, parsed, syntax, cleanup) }
        val hide = syntax.functions.keys.any { it.defaults.isNotEmpty() } || syntax.operations.any { it is Interpolated }
        if (!hide) return Result(base, annotations, emptyList(), output, parsed, shapes)
        // The legacy editor can see the full parameter list and body of ordinary functions.
        // Arrow syntax has no equivalent equal-width legacy spelling; use Parsed for bindings.
        for (fn in syntax.functions.keys) for (expr in fn.defaults.values) {
            for (i in tokens[expr.start - 1].start until tokens[expr.stop - 1].end)
                if (projection[i] != '\n' && projection[i] != '\r') projection[i] = ' '
        }
        // Keep the editor projection lexable even when holes contain nested quotes.
        for (node in syntax.operations) if (node is Interpolated) {
            for (i in tokens[node.start].start until tokens[node.stop - 1].end)
                if (projection[i] != '\n' && projection[i] != '\r') projection[i] = ' '
            projection[tokens[node.start].start] = '"'
            projection[tokens[node.stop - 1].end - 1] = '"'
        }
        return Result(projection.toString(), annotations, emptyList(), output, parsed, shapes)
    }
}
