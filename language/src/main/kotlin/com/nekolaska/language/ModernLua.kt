package com.nekolaska.language

import com.nekolaska.editor.LuaAst.Binary
import com.nekolaska.editor.LuaAst.Interpolated
import com.nekolaska.editor.LuaAst.Conditional
import com.nekolaska.editor.LuaAst.Selection
import com.nekolaska.editor.LuaAst.FunctionExpr
import com.nekolaska.editor.LuaAst.Call
import com.nekolaska.editor.LuaAst.Member
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.editor.LuaAstBindings

/** Explicit experimental dialect. Every public offset addresses the original UTF-16 input. */
object ModernLua {
    data class Annotation(val name: String, val offset: Int, val type: String)
    data class Issue(val offset: Int, val message: String)
    class Parsed internal constructor(
        val tokens: List<LuaToken>, val tree: com.nekolaska.editor.LuaAst.Block,
        val guarded: Set<Member>, val returnTypes: Map<Int, String>,
        val shapeNames: Map<String, Int> = emptyMap()
    ) {
        internal val facts by lazy { SemanticFacts(tree, tokens) }
    }
    data class Result(
        val text: String, val annotations: List<Annotation>, val issues: List<Issue>,
        /** Position-preserving projection for name binding only. Never execute it. */
        val editorText: String = text,
        private val offsets: IntArray? = null,
        val parsed: Parsed? = null,
        val shapes: Map<String, Map<String, String>> = emptyMap(),
        /** Stable destructured bindings, keyed by original UTF-16 declaration offsets. */
        val patternTypes: Map<Int, String> = emptyMap()
    ) {
        fun originalOffset(generated: Int): Int? {
            if (generated !in 0..text.length) return null
            val map = offsets ?: return generated
            return map[generated].takeIf { it >= 0 }
        }
    }

    // Keep default expressions at their original source locations. Only the parameter
    // names are copied into a generated signature. Nested edits remain independent.
    private fun emitFunction(
        syntax: LuaAstParser.ModernSyntax.FunctionSyntax, parsed: Parsed,
        edits: MutableMap<Int, String>, suffixes: MutableMap<Int, MutableList<String>>
    ): Issue? {
        val fn = syntax.node
        val tokens = parsed.tokens
        val arrow = fn.arrow
        val names = fn.parameters.map { tokens[it.start].text }
        if (names.distinct().size != names.size)
            return Issue(tokens[fn.start].start, "参数名称重复")
        if (fn.defaults.isNotEmpty()) {
            val owners = try { parsed.facts.owners } catch (_: IllegalStateException) {
                return Issue(tokens[fn.start].start, "默认参数分析超过限制")
            }
            val ids = fn.parameters.mapTo(hashSetOf()) { it.start }
            val args = if (fn.vararg) names + "..." else names
            val head = if (arrow != null) "function" else ""
            edits[syntax.opening] = head + args.joinToString(",", "(", ") ")
            var cursor = syntax.opening + 1
            for ((id, expr) in fn.defaults) {
                for (i in expr.start until expr.stop) {
                    if (owners[i] >= id && owners[i] in ids)
                        return Issue(tokens[i].start, "默认值只能引用前面的参数")
                }
                for (i in cursor until expr.start) edits[i] = ""
                val key = tokens[id].text
                edits[id] = " if $key == nil then $key = "
                suffixes.getOrPut(expr.stop - 1) { mutableListOf() }.add(" end ")
                cursor = expr.stop
            }
            for (i in cursor..syntax.closing) edits[i] = ""
        } else if (arrow != null) {
            edits[syntax.opening] = if (syntax.opening == syntax.closing) "function(${names.single()})"
                else "function("
        }
        if (arrow != null) {
            if (syntax.blockArrow) {
                edits[arrow] = " "
                edits[arrow + 1] = ""
            } else {
                edits[arrow] = " return "
                suffixes.getOrPut(fn.stop - 1) { mutableListOf() }.add(" end ")
            }
        }
        return null
    }

    @JvmStatic fun analyze(source: String): Result {
        fun reject(offset: Int, message: String) = Result(source, emptyList(), listOf(Issue(offset, message)))
        val tokens = try {
            LuaLexer.tokenize(source, modern = true)
        } catch (e: LuaLexer.Unterminated) {
            return reject(e.offset, "字符串或注释未结束，请补全 " + e.delimiter)
        } catch (_: LuaLexer.LimitExceeded) {
            return reject(0, "文件超过现代方言的大小或词元数量限制")
        } catch (_: LuaLexer.Unsupported) {
            return reject(0, "文件包含不支持的字符或编码")
        }
        val syntax = LuaAstParser.ModernSyntax()
        LuaAstParser.parseModern(tokens, syntax)?.let { error ->
            val at = tokens.getOrNull(error.position)
            val message = when {
                error.expected == "name" -> "此处需要标识符或类型名"
                error.expected != null -> "此处缺少 " + error.expected
                tokens.getOrNull(error.position - 1)?.text == "?" -> "空值合并符后缺少表达式"
                at == null -> "语句不完整，请检查表达式和结束符"
                else -> "无法解析此处的语法，请检查附近的表达式"
            }
            return reject(at?.start ?: source.length, message)
        }
        val projection = StringBuilder(source)
        fun erase(range: IntRange): String {
            for (i in range.first + 1..range.last) {
                val token = tokens[i]
                for (j in token.start until token.end) projection[j] = ' '
            }
            return (range.first + 2..range.last).joinToString("") { tokens[it].text }
        }
        val annotations = syntax.annotations.map { range ->
            val name = tokens[range.first]
            Annotation(name.text, name.start, erase(range))
        }
        val returns = syntax.returns.associate { tokens[it.first].start to erase(it) }
        val shapeNames = linkedMapOf<String, Int>()
        val shapes = linkedMapOf<String, Map<String, String>>()
        for (shape in syntax.shapes) {
            val id = shape.range.first + 1
            val name = tokens[id].text
            if (LuaPrimitives.isBuiltin(name))
                return reject(tokens[id].start, "不能重新声明内建类型 $name")
            if (shapeNames.put(name, id) != null)
                return reject(tokens[id].start, "重复声明类型 $name")
            val fields = linkedMapOf<String, String>()
            for (field in shape.fields) {
                val key = tokens[field.first]
                if (fields.put(key.text, erase(field)) != null)
                    return reject(key.start, "$name 重复声明字段 ${key.text}")
            }
            shapes[name] = fields
            // Erase internal comments too. Preserve line/column positions and prevent the
            // next parenthesized expression from becoming a call on a preceding statement.
            val from = tokens[shape.range.first].start
            for (i in from until tokens[shape.range.last].end)
                if (projection[i] != '\n' && projection[i] != '\r') projection[i] = ' '
            projection[from] = ';'
        }
        val parsed = Parsed(tokens, checkNotNull(syntax.tree), syntax.guarded, returns, shapeNames)
        if (syntax.asyncDeclarations.values.any { it.local && tokens[it.start].text == "async" }) {
            LuaAstBindings.implicitAsyncConflict(tokens, parsed.tree)?.let {
                return reject(tokens[it].start, "异步函数与已有局部声明重名，请改名或显式使用 local")
            }
        }
        val edits = mutableMapOf<Int, String>()
        if (syntax.imports.isNotEmpty()) {
            ModernImports.prepare(parsed, syntax.imports, projection, edits)?.let { return reject(it.offset, it.message) }
        }
        val protected = tokens.any { it.text == "try" || it.text == "defer" }
        if (!protected && edits.isEmpty() && syntax.operations.isEmpty() && syntax.patterns.isEmpty())
            return Result(projection.toString(), annotations, emptyList(), parsed = parsed, shapes = shapes)

        // Capture the left value just once, including false. Both branches return exactly one
        // value. Use a fresh local so names in the lazy right operand never bind to it.
        val names = tokens.mapTo(HashSet()) { it.text }
        val temp = generateSequence(0) { it + 1 }.map { "__nl$it" }.first { it !in names }
        val prefixes = mutableMapOf<Int, MutableList<String>>()
        val suffixes = mutableMapOf<Int, MutableList<String>>()
        val variadic = IntArray(tokens.size + 1)
        for (i in tokens.indices) variadic[i + 1] = variadic[i] + if (tokens[i].text == "...") 1 else 0
        for (node in syntax.operations) {
            if (node is Interpolated) {
                for ((i, id) in node.fragments.withIndex()) {
                    val text = tokens[id].literal as String
                    val prefix = if (i == 0) "(" else ")) .. "
                    val suffix = if (i == node.holes.size) ")" else " .. _ENV.tostring(("
                    edits[id] = prefix + "\"" + text + "\"" + suffix
                }
                continue
            }
            if (node is FunctionExpr) {
                val fn = syntax.functions.getValue(node)
                val issue = emitFunction(fn, parsed, edits, suffixes)
                if (issue != null) return reject(issue.offset, issue.message)
                if (node.async && node.arrow != null) {
                    // The async modifier owns its token; emitFunction owns the parameters
                    // and the synthetic end of an expression body must precede this close.
                    edits[node.start] = "_ENV.__nl_async("
                } else if (node.async) {
                    val decl = syntax.asyncDeclarations[node]
                    // Leave the identifier and any comments in place. Declare the
                    // cell before building the wrapper so recursion captures it.
                    edits[node.start - 1] = if (decl?.local == true && decl.start == node.start - 1) "local " else ""
                    edits[node.start] = if (decl == null) "_ENV.__nl_async(function" else ""
                    if (decl != null) {
                        val id = decl.target.stop - 1
                        val repeat = if (decl.local) "; " + tokens[id].text else ""
                        suffixes.getOrPut(id) { mutableListOf() }.add("$repeat = _ENV.__nl_async(function")
                    }
                }
                if (node.async) suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add(")")
                continue
            }
            if (node is Call && node.prefixAwait) {
                // A task constructor can return other values. Consume one task,
                // preserving the entire list returned by its execution.
                edits[node.start] = "_ENV.__nl_await(("
                suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add("))")
                continue
            }
            if (variadic[node.stop] != variadic[node.start])
                return reject(tokens[node.start].start, "表达式暂不支持跨隐式函数使用变参，请先保存到局部变量")
            if (node is Conditional) {
                edits[node.start] = "((function() if "
                edits[node.test.stop] = " then return ("
                edits[node.yes.single().stop] = ") else return ("
                suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add(") end end)())")
                continue
            }
            if (node is Selection) {
                edits[node.start] = "((function() local $temp = ("
                for ((index, arm) in node.cases.withIndex()) {
                    edits[arm.start] = when {
                        index == 0 -> ") if $temp == ("
                        arm.labels.isEmpty() -> ") else return ("
                        else -> ") elseif $temp == ("
                    }
                    for ((i, label) in arm.labels.withIndex())
                        edits[label.stop] = if (i == arm.labels.lastIndex) ") then return (" else ") or $temp == ("
                }
                edits[node.stop - 1] = ") end end)())"
                continue
            }
            val prefix = when {
                node !is Call -> "((function() local $temp = ("
                node in syntax.discarded -> "do (function() local $temp = ("
                else -> "(function() local $temp = ("
            }
            prefixes.getOrPut(node.start) { mutableListOf() }.add(prefix)
            val tail = suffixes.getOrPut(node.stop - 1) { mutableListOf() }
            when (node) {
                is Member, is Call -> {
                    val member = if (node is Call) node.callee as Member else node as Member
                    val op = member.base.stop
                    projection[tokens[op].start] = ' '
                    edits[op] = ") if $temp == nil then return nil end return $temp"
                    tail.add(when {
                        node !is Call -> " end)())"
                        node in syntax.discarded -> " end)() end "
                        else -> " end)()"
                    })
                }
                is Binary -> {
                    val op = node.left.stop
                    projection.replace(tokens[op].start, tokens[op + 1].end, "==")
                    edits[op] = ") if $temp ~= nil then return $temp end return ("
                    edits[op + 1] = ""
                    tail.add(") end)())")
                }
                else -> error("Unexpected modern operator")
            }
        }
        for (pattern in syntax.patterns) {
            // The editor sees an ordinary local declaration, with aliases at their real
            // offsets. The VM receives a single source value evaluated in the outer scope.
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
            // Separate statements make __index side effects run in pattern order.
            val getter = buildString {
                append("(function($temp) ")
                val slots = mutableListOf<String>()
                val reserved = targets.mapTo(hashSetOf()) { tokens[it].text }
                var next = 0
                fun fresh(): String {
                    var slot: String
                    do { slot = "__field${next++}" } while (slot in reserved)
                    return slot
                }
                for (read in pattern.destructure) {
                    val key = read.key
                    val slot = read.binding?.let { tokens[pattern.names[it].start].text } ?: fresh()
                    val base = read.parent?.let { slots[it] } ?: temp
                    slots.add(slot)
                    append("local ").append(slot).append(" = ").append(base)
                    if (key.first() in '0'..'9') append("[$key]") else append(".$key")
                    append("; ")
                }
                append("return ").append(pattern.names.joinToString(",") { tokens[it.start].text })
                append(" end)((")
            }
            prefixes.getOrPut(equals + 1) { mutableListOf() }.add(getter)
            suffixes.getOrPut(rhs.stop - 1) { mutableListOf() }.add("))")
        }
        if (protected) {
            val cleanup = ModernCleanup(parsed, edits, suffixes, temp, names)
            try {
                cleanup.emit()?.let { return reject(it.offset, it.message) }
            } catch (_: IllegalStateException) {
                return reject(0, "清理作用域分析超过限制，请拆分文件")
            }
        }
        // Parser records children before parents. Prefixes coincide only for left operands,
        // and suffixes at a shared end position must close the innermost operation first.
        val segments = mutableListOf<Triple<Int, Int, Int>>()
        val text = buildString {
            var offset = 0
            fun copyTo(to: Int) {
                if (offset == to) return
                segments.add(Triple(length, offset, to))
                append(projection, offset, to)
                offset = to
            }
            for ((index, token) in tokens.withIndex()) {
                prefixes[index]?.let { head ->
                    copyTo(token.start)
                    head.asReversed().forEach { append(it) }
                }
                edits[index]?.let {
                    copyTo(token.start)
                    append(it)
                    offset = token.end
                }
                suffixes[index]?.let { tail ->
                    copyTo(token.end)
                    tail.forEach { append(it) }
                }
            }
            copyTo(source.length)
        }
        if (text.length > LuaLexer.MAX_BYTES || text.toByteArray().size > LuaLexer.MAX_BYTES)
            return reject(0, "展开后的代码超过 128 KiB，请拆分模块")
        val offsets = IntArray(text.length + 1) { -1 }
        for ((generated, start, stop) in segments)
            for (i in start until stop) offsets[generated + i - start] = i
        offsets[text.length] = source.length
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
        return Result(text, annotations, emptyList(), projection.toString(), offsets, parsed, shapes)
    }
}
