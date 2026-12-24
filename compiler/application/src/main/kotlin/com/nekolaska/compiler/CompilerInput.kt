package com.nekolaska.compiler

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.editor.LuaLocalLowering.Status
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.LuaToken
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.ScopeFunctions
import com.nekolaska.language.TaskApi
import com.nekolaska.language.ApplicationNames

/** A standard chunk is opaque until checked by the Lua target. It is never presented as bound IR. */
sealed interface CompilerInput {
    val source: String
    class Standard(override val source: String) : CompilerInput
    class Locals private constructor(
        override val source: String, val body: List<Statement>, val modern: Boolean,
        val numericHints: Map<Int, NumericHint>, val typeFacts: BoundTypeFacts
    ) : CompilerInput {
        @JvmOverloads constructor(source: String, body: List<Statement>, modern: Boolean = false,
                                  numericHints: Map<Int, NumericHint> = emptyMap()) :
            this(source, body, modern, numericHints, BoundTypeFacts.EMPTY)

        internal constructor(source: String, body: List<Statement>, modern: Boolean, facts: BoundTypeFacts) :
            this(source, body, modern, facts.numericHints, facts)

        fun withBody(statements: List<Statement>) = Locals(source, statements, modern, numericHints, typeFacts)

        val metadata = ProgramMetadata(body)
    }
}

/** Explicit local and parameter annotations keyed by bound symbol. Runtime guards remain mandatory. */
enum class NumericHint { INTEGER, FLOAT }

/** Source positions are UTF-16, half open. A symbol is the declaration's offset in this unit.
 * Captures refer to shared mutable cells by this same identity, never a snapshot of their values. */
data class Span(val start: Int, val end: Int)
enum class ValueKind { NIL, BOOLEAN, INTEGER, STRING, DYNAMIC, FLOAT }
enum class Results { DISCARD, ONE, OPEN }
/** REQUEST consumes a host key and arguments. TASK consumes one lazy task object. */
enum class AwaitKind { REQUEST, TASK }
sealed interface Value {
    val span: Span
    val kind: ValueKind get() = ValueKind.DYNAMIC
    class Constant(val spelling: String, override val kind: ValueKind, override val span: Span) : Value
    class Read(val symbol: Int, override val span: Span) : Value
    class Host(val name: String, override val span: Span) : Value
    /** Implicit chunk environment, only emitted for host-approved callback declarations. */
    class Environment(override val span: Span) : Value
    sealed interface Multiple : Value { val results: Results }
    sealed interface Invocation : Multiple
    class Varargs(val symbol: Int, override val results: Results, override val span: Span) : Multiple {
        // The implicit chunk parameter has no declaration offset in the source.
        companion object { const val CHUNK = -1 }
    }
    class Module(val name: String, override val results: Results, override val span: Span) : Invocation
    class Await(val mode: AwaitKind, val arguments: List<Value>, override val results: Results,
                override val span: Span) : Invocation
    // Evaluate the receiver once, look up the method, then pass that same receiver before the arguments.
    class Method(val receiver: Value, val name: String, val arguments: List<Value>,
                 override val results: Results, override val span: Span) : Invocation
    // Single-valued nil tests. SafeRead evaluates its receiver once. Coalesce skips its
    // right operand for any non-nil value including false, and discards the left on nil.
    // Dot call only: skip both lookup and arguments for nil. Keep Lua result arity.
    class SafeCall(val receiver: Value, val name: String, val arguments: List<Value>,
                   override val results: Results, override val span: Span) : Invocation
    class SafeRead(val receiver: Value, val name: String, override val span: Span) : Value
    class Coalesce(val left: Value, val right: Value, override val span: Span) : Value
    class MemberRead(val receiver: Value, val name: String, override val span: Span) : Value
    class IndexRead(val receiver: Value, val key: Value, override val span: Span) : Value
    // A missing key is a sequential field. Only the final sequential field expands a tuple.
    class Entry(val name: String?, val key: Value?, val value: Value)
    class TableValue(val entries: List<Entry>, override val span: Span) : Value
    class Interpolate(val fragments: List<String>, val holes: List<Value>, override val span: Span) : Value {
        override val kind get() = ValueKind.STRING
    }
    class Branch(val test: Value, val yes: Value, val no: Value, override val span: Span) : Value
    class MatchCase(val labels: List<Value>, val result: Value)
    class Match(val selector: Value, val arms: List<MatchCase>, override val span: Span) : Value
    class Length(val operand: Value, override val span: Span) : Value
    class Lambda(val parameters: List<Int>, val captures: List<Int>, val body: List<Statement>,
                 override val span: Span, val async: Boolean = false, val variadic: Int? = null) : Value
    class Not(val operand: Value, override val span: Span) : Value
    class Negate(val operand: Value, override val span: Span) : Value
    // Unary ~ dispatches __bnot, independently of binary ~ (__bxor).
    class BitNot(val operand: Value, override val span: Span) : Value
    class Binary(val left: Value, val operation: String, val right: Value, override val span: Span) : Value
    // Evaluate the callee first, then arguments in order. OPEN retains the arity including trailing nil.
    class Apply(val callee: Value, val arguments: List<Value>, override val results: Results, override val span: Span) : Invocation
}

sealed interface Statement {
    val span: Span
    // Evaluate initializers before declaring any symbol. Preserve surplus values and nil padding rules.
    // Read one value and its ordered keys before binding any of the new locals.
    class Destructure(val symbols: List<Int>, val reads: List<Read>, val source: Value,
                      override val span: Span) : Statement {
        class Read(val key: String, val parent: Int?, val binding: Int?, val span: Span)
    }
    class Declare(val symbols: List<Int>, val initializers: List<Value>, override val span: Span) : Statement
    class Store(val symbol: Int, val value: Value, override val span: Span,
                val expansion: Expansion? = null) : Statement
    // A compound destination is evaluated once. Keep receiver/key and old value across RHS suspension.
    class Compound(val target: Destination, val operation: String, val rhs: Value,
                   val expansion: Expansion, override val span: Span) : Statement
    // Resolve all destinations before evaluating the RHS list. Adjust arity only after its final call.
    class AssignList(val targets: List<Destination>, val values: List<Value>, override val span: Span) : Statement
    class Exit(val values: List<Value>, override val span: Span) : Statement
    // Cleanup closures are registered on entry and run on every scope exit in LIFO order.
    // A missing handler propagates the original failure; an empty handler consumes it.
    class Protect(val body: List<Statement>, val error: Int?, val handler: List<Statement>?,
                  val cleanup: Value.Lambda?, override val span: Span) : Statement
    class Deferred(val cleanup: Value.Lambda, override val span: Span) : Statement
    class Scope(val body: List<Statement>, override val span: Span) : Statement
    // Allocate the local before creating its closure, including for recursive self-capture.
    class LocalFunction(val symbol: Int, val parameters: List<Int>, val captures: List<Int>,
                        val body: List<Statement>, override val span: Span, val async: Boolean,
                        val variadic: Int?) : Statement
    class Effect(val call: Value.Invocation, override val span: Span) : Statement
    // Test sequentially until the first truthy arm. Only the final else has no test.
    class Choose(val arms: List<Arm>, override val span: Span) : Statement
    class While(val test: Value, val body: List<Statement>, override val span: Span,
                val edit: LoopEdit? = null) : Statement
    class Repeat(val body: List<Statement>, val test: Value, override val span: Span,
                 val edit: LoopEdit?) : Statement
    // Numeric headers use single values. Generic headers retain the final iterator tuple.
    class For(val numeric: Boolean, val symbols: List<Int>, val inputs: List<Value>,
              val body: List<Statement>, override val span: Span, val edit: LoopEdit?) : Statement
    class Jump(val loop: Int, val continuing: Boolean, override val span: Span) : Statement
}
sealed interface Destination {
    class Slot(val symbol: Int) : Destination
    class MemberSlot(val receiver: Value, val name: String) : Destination
    class IndexSlot(val receiver: Value, val key: Value) : Destination
}
class LoopEdit(val start: Int, val end: Int, val repeat: Boolean,
                        val sites: List<Span>, val terminal: Span?)
class Arm(val test: Value?, val body: List<Statement>, val span: Span)

/** Only the VM emitter needs source anchors for the target punctuation and operator. */
class Expansion(val target: Span, val operator: Span, val rhs: Span,
                         val separator: Span? = null, val close: Span? = null, val field: String? = null)

class Preparation private constructor(val status: Status, val input: CompilerInput? = null,
                                               val issue: ModernLua.Issue? = null,
                                               val modernIssues: List<ModernLua.Issue> = emptyList()) {
    companion object {
        @JvmStatic fun prepare(source: String, dialect: Dialect): Preparation = prepare(source, dialect, null)

        // IDE preflight already analyzed this exact buffer for project diagnostics.
        fun prepare(source: String, dialect: Dialect, analyzed: ModernLua.Result?): Preparation {
            if (source.startsWith('\u001b')) return Preparation(Status.REJECTED)
            return try {
                if (dialect == Dialect.STANDARD) {
                    LuaLexer.validateText(source)
                    Preparation(Status.OK, CompilerInput.Standard(source))
                } else {
                    val application = dialect == Dialect.APPLICATION
                    val modern = if (application) analyzed ?: NeLuaSource.analyze(source) else null
                    val parsed = if (modern != null) {
                        modern.issues.firstOrNull()?.let {
                            val status = when (modern.inputFailure) {
                                ModernLua.InputFailure.LIMIT -> Status.LIMIT
                                ModernLua.InputFailure.UNSUPPORTED -> Status.UNSUPPORTED
                                null -> Status.REJECTED
                            }
                            return Preparation(status, issue = it, modernIssues = modern.issues)
                        }
                        modern.parsed ?: return Preparation(Status.REJECTED)
                    } else null
                    val tokens = parsed?.tokens ?: LuaLexer.tokenize(source)
                    val tree = parsed?.tree ?: run {
                        val unit = LuaAstParser.parseUnit(tokens)
                        unit.tree ?: return Preparation(Status.REJECTED, issue = ModernLua.syntaxIssue(
                            tokens, source.length, requireNotNull(unit.failure), modern = false))
                    }
                    val binder = Bind(tokens, application, parsed?.guarded.orEmpty())
                    val body = binder.lower(tree)
                    Preparation(Status.OK, CompilerInput.Locals(source, body, application, BoundTypeFacts.from(modern)))
                }
            } catch (_: LuaLexer.LimitExceeded) {
                Preparation(Status.LIMIT)
            } catch (failure: LuaLexer.Unterminated) {
                Preparation(Status.REJECTED, issue = ModernLua.Issue(failure.offset, "未闭合，请检查 ${failure.delimiter.take(32)}"))
            } catch (_: LuaLexer.Unsupported) {
                Preparation(Status.UNSUPPORTED)
            } catch (failure: UnsupportedNode) {
                Preparation(Status.UNSUPPORTED, issue = failure.issue)
            } catch (_: StackOverflowError) {
                Preparation(Status.LIMIT)
            }
        }
    }
}

private class UnsupportedNode(val issue: ModernLua.Issue) : RuntimeException(null, null, false, false)
private val compoundOperators = setOf("-=", "*=", "/=", "//=", "%=", "^=", "..=", "&=", "|=", "<<=", ">>=")
private val binaryOperators = setOf("+", "-", "*", "/", "%", "^", "<", "<=", ">", ">=", "==", "~=")
private val decimal = Regex("[0-9]+")
private val hexFraction = Regex("0[xX](?:[0-9a-fA-F]++\\.[0-9a-fA-F]*+|\\.[0-9a-fA-F]++)")

private class Bind(private val tokens: List<LuaToken>, private val application: Boolean,
                   private val guarded: Set<Member>) {
    private val owners = IntArray(tokens.size) { -1 }
    private val functions = ArrayDeque<Closure>()
    private class LoopScope(val owner: Int, val offset: Int, val control: Int?) {
        val sites = mutableListOf<Span>()
    }
    private val loops = ArrayDeque<LoopScope>()

    private class Closure(val firstLocal: Int, val cleanup: Boolean = false, val variadic: Int? = null) {
        val captures = linkedSetOf<Int>()
        var protectedDepth = 0
    }

    fun lower(tree: Block): List<Statement> {
        if (application) functions.addLast(Closure(0, variadic = Value.Varargs.CHUNK))
        LuaAstBindings.visit(tokens, tree) { use, declaration, _ ->
            owners[use] = declaration
        }
        return tree.statements.map(::statement)
    }

    private fun Node.span() = Span(tokens[start].start, tokens[stop - 1].end)

    private fun unsupported(node: Node, reason: String): Nothing =
        throw UnsupportedNode(ModernLua.Issue(tokens[node.start].start, reason))

    private fun symbol(name: Name): Int {
        val index = owners[name.start]
        if (tokens[name.start].text == "_ENV") unsupported(name, "当前模式不支持显式访问 _ENV")
        if (index < 0) unsupported(name, "无法绑定变量 ${tokens[name.start].text.take(64)}，请检查局部声明或宿主名称")
        val id = tokens[index].start
        // Lexical scope is already resolved. Each intervening closure needs the cell, even
        // when it only passes it on. The local function's own name lives in its parent.
        for (i in functions.indices.reversed()) {
            val function = functions[i]
            if (id >= function.firstLocal) break
            function.captures.add(id)
        }
        return id
    }

    private fun values(expressions: List<Expr>) = expressions.mapIndexed { index, expr ->
        value(expr, if (index == expressions.lastIndex) Results.OPEN else Results.ONE)
    }

    private fun call(expr: Call, results: Results): Value.Invocation {
        if (expr.prefixAwait) {
            if (!application || functions.lastOrNull()?.cleanup == true) unsupported(expr, "await 需要 NeLua 模式，且不能用于清理代码")
            val task = expr.arguments.singleOrNull() ?: unsupported(expr, "await 需要一个任务")
            return Value.Await(AwaitKind.TASK, listOf(value(task)), results, expr.span())
        }
        val method = expr.callee as? Member
        if (method != null && method in guarded) {
            return Value.SafeCall(value(method.base), member(method), values(expr.arguments), results, expr.span())
        }
        if (application && method != null && method.method) {
            return Value.Method(value(method.base), tokens[method.key.start].text,
                values(expr.arguments), results, expr.span())
        }
        var target = expr.callee
        while (target is Group) target = target.value
        // Host request namespaces are call-only. Lexical bindings always win.
        if (application && target is Member && !target.method) {
            val base = target.base as? Name
            if (base != null && owners[base.start] < 0 && tokens[base.start].text in TaskApi.namespaces) {
                val namespace = tokens[base.start].text
                val key = member(target)
                if (TaskApi.named(key, namespace) == null) unsupported(target.key, "未知任务接口 $namespace.${key.take(64)}")
                val constructor = Value.MemberRead(Value.Host(namespace, base.span()), key, target.span())
                return Value.Apply(constructor, values(expr.arguments), results, expr.span())
            }
        }
        if (application && target is Name && owners[target.start] < 0) {
            when (tokens[target.start].text) {
                "require" -> {
                    val arg = expr.arguments.singleOrNull() as? Literal
                    val module = arg?.let { tokens[it.start].literal as? String }
                        ?: unsupported(expr, "require 需要静态模块名")
                    return Value.Module(module, results, expr.span())
                }
                "await" -> {
                    if (functions.lastOrNull()?.cleanup == true) unsupported(expr, "清理代码中不能 await")
                    if (expr.arguments.size !in 1..17) unsupported(expr, "await 调用需要 1 到 17 个参数")
                    return Value.Await(AwaitKind.REQUEST, values(expr.arguments), results, expr.span())
                }
            }
        }
        return Value.Apply(value(expr.callee), values(expr.arguments), results, expr.span())
    }

    private fun lambda(fn: FunctionExpr, recursiveName: Int? = null, self: Int? = null): Value.Lambda {
        if (fn.vararg && !application) unsupported(fn, "当前模式不支持可变参数")
        if (tokens[fn.start].text != "function" && (!application || fn.arrow == null))
            unsupported(fn, "当前模式不支持此函数声明形式")
        // An unparenthesized arrow starts on its parameter. Only the recursive
        // declaration itself belongs to the parent even inside a named function.
        val firstLocal = recursiveName?.plus(1) ?: tokens[fn.start].start
        val closure = Closure(firstLocal, variadic = fn.varargToken?.let { tokens[it].start })
        functions.addLast(closure)
        val parameters = listOfNotNull(self) + fn.parameters.map(::symbol)
        // Model defaults as lazy branches in the original function, including captured
        // references and suspension sites. The VM renders the same checks in source order.
        val body = fn.defaults.map { (index, expression) ->
            val span = expression.span()
            val slot = tokens[index].start
            val test = Value.Binary(Value.Read(slot, span), "==", Value.Constant("nil", ValueKind.NIL, span), span)
            val store = Statement.Store(slot, value(expression), span)
            Statement.Choose(listOf(Arm(test, listOf(store), span)), span)
        } + fn.body.statements.map(::statement)
        functions.removeLast()
        return Value.Lambda(parameters, closure.captures.toList(), body, fn.span(), fn.async, closure.variadic)
    }

    private fun member(expr: Member): String {
        if (!application || expr.method) unsupported(expr, "不支持此成员访问方式")
        return tokens[expr.key.start].text
    }

    private fun destination(expr: Expr): Destination = when (expr) {
        is Name -> {
            // Lua 5.5 reserves the first loop variable, including in captured writes.
            if (loops.any { it.control == owners[expr.start] }) unsupported(expr, "for 循环控制变量不能重新赋值")
            Destination.Slot(symbol(expr))
        }
        is Member -> Destination.MemberSlot(value(expr.base), member(expr))
        is Index -> if (application) Destination.IndexSlot(value(expr.base), value(expr.key)) else unsupported(expr, "当前模式不支持索引赋值")
        else -> unsupported(expr, "不支持此赋值目标")
    }

    private fun value(expr: Expr, results: Results = Results.ONE): Value = when (expr) {
        is Name -> {
            val key = tokens[expr.start].text
            if (application && owners[expr.start] < 0 &&
                (key in ApplicationNames.globals || key == "error" || ScopeFunctions.contains(key)))
                Value.Host(key, expr.span())
            else Value.Read(symbol(expr), expr.span())
        }
        is Member -> if (expr in guarded) Value.SafeRead(value(expr.base), member(expr), expr.span())
                     else Value.MemberRead(value(expr.base), member(expr), expr.span())
        is Index -> if (application) Value.IndexRead(value(expr.base), value(expr.key), expr.span()) else unsupported(expr, "当前模式不支持索引读取")
        is FunctionExpr -> if (application) lambda(expr) else unsupported(expr, "当前模式不支持函数表达式")
        is Table -> {
            if (!application) unsupported(expr, "当前模式不支持表构造")
            Value.TableValue(expr.fields.mapIndexed { i, field ->
                val key = field.key
                val name = if (key != null && !field.computed) tokens[key.start].text else null
                val computed = if (field.computed && key != null) value(key) else null
                val mode = if (key == null && i == expr.fields.lastIndex) Results.OPEN else Results.ONE
                Value.Entry(name, computed, value(field.value, mode))
            }, expr.span())
        }
        is Interpolated -> Value.Interpolate(expr.fragments.map { tokens[it].literal as String },
            expr.holes.map { value(it) }, expr.span())
        is Conditional -> if (application) Value.Branch(value(expr.test), value(expr.yes.single()),
            value(expr.no.single()), expr.span()) else unsupported(expr, "条件表达式需要 NeLua 模式")
        is Selection -> if (application) Value.Match(value(expr.selector), expr.cases.map { arm ->
            val result = arm.body.statements.singleOrNull() as? Return ?: unsupported(expr, "when 分支需要返回单个值")
            Value.MatchCase(arm.labels.map { value(it) }, value(result.values.single()))
        }, expr.span()) else unsupported(expr, "when 表达式需要 NeLua 模式")
        is Literal -> if (tokens[expr.start].text == "...") {
            val function = functions.lastOrNull()
            val id = function?.variadic ?: unsupported(expr, "可变参数 ... 只能在声明它的函数中使用")
            if (function.protectedDepth != 0) unsupported(expr, "请在 try 外先将可变参数保存到局部变量")
            Value.Varargs(id, results, expr.span())
        } else {
            val token = tokens[expr.start]
            val hex = if (application && token.kind == "number") LuaLexer.hexInteger(token.text) else null
            val kind = when {
                hex != null -> ValueKind.INTEGER
                token.text == "nil" -> ValueKind.NIL
                token.text == "true" || token.text == "false" -> ValueKind.BOOLEAN
                decimal.matches(token.text) -> if (token.text.toLongOrNull() != null) ValueKind.INTEGER else ValueKind.FLOAT
                application && token.kind == "number" && token.text.last() !in "fFdD" &&
                    token.text.toDoubleOrNull()?.isFinite() == true -> ValueKind.FLOAT
                application && token.kind == "number" && hexFraction.matches(token.text) -> ValueKind.FLOAT
                token.kind == "string" && token.literal != null -> ValueKind.STRING
                else -> unsupported(expr, "不支持此字面量")
            }
            Value.Constant(hex?.toString() ?: token.text, kind, expr.span())
        }
        is Call -> call(expr, results)
        is Group -> value(expr.value) // Parentheses always narrow calls to one value.
        is Unary -> when {
            expr.op == "-" -> Value.Negate(value(expr.operand), expr.span())
            application && expr.op == "~" -> Value.BitNot(value(expr.operand), expr.span())
            application && expr.op == "#" -> Value.Length(value(expr.operand), expr.span())
            application && expr.op == "not" -> Value.Not(value(expr.operand), expr.span())
            else -> unsupported(expr, "不支持一元运算符 ${expr.op}")
        }
        is Binary -> if (application && expr.op == "??") Value.Coalesce(value(expr.left), value(expr.right), expr.span())
            else if (expr.op in binaryOperators || application && expr.op in setOf("..", "and", "or", "//", "&", "|", "<<", ">>", "~"))
            Value.Binary(value(expr.left), expr.op, value(expr.right), expr.span()) else unsupported(expr, "不支持二元运算符 ${expr.op}")
    }

    private fun loop(stmt: Loop): Statement {
        val kind = tokens[stmt.start].text
        val repeat = kind == "repeat"
        if (kind != "while" && !application) unsupported(stmt, "当前模式不支持 $kind 循环")
        if (!repeat && tokens[stmt.body.start - 1].text != "do") unsupported(stmt, "循环需要显式 do")
        val numeric = kind == "for" && tokens[stmt.variables.last().stop].text == "="
        if (kind == "for" && !numeric && tokens[stmt.variables.last().stop].text != "in")
            unsupported(stmt, "泛型 for 循环需要显式 in")
        val scope = LoopScope(functions.size, tokens[stmt.start].start, stmt.variables.firstOrNull()?.start)
        loops.addLast(scope)
        val body = stmt.body.statements.map {
            // Unlike other loops, until sees body locals. A continue may not jump
            // over their declarations into their scope at the condition.
            if (repeat && scope.sites.isNotEmpty() && (it is Local || it is Defer || it is Import || it is FunctionDecl && it.local))
                unsupported(it, "repeat 中的 continue 不能跳过局部声明")
            statement(it)
        }
        loops.removeLast()
        val edit = if (scope.sites.isEmpty()) null else LoopEdit(
            tokens[stmt.body.start].start, tokens[stmt.body.stop].start, repeat, scope.sites,
            (stmt.body.statements.lastOrNull() as? Return)?.span())
        return when (kind) {
            "while" -> Statement.While(value(stmt.inputs.single()), body, stmt.span(), edit)
            "repeat" -> Statement.Repeat(body, value(stmt.inputs.single()), stmt.span(), edit)
            else -> Statement.For(numeric, stmt.variables.map(::symbol),
                if (numeric) stmt.inputs.map { value(it) } else values(stmt.inputs), body, stmt.span(), edit)
        }
    }

    private fun cleanup(start: Int, stop: Int, actions: List<Stmt>): Value.Lambda {
        val span = Span(tokens[start].start, tokens[stop - 1].end)
        val closure = Closure(span.start, cleanup = true)
        functions.addLast(closure)
        val body = actions.map(::statement)
        functions.removeLast()
        return Value.Lambda(emptyList(), closure.captures.toList(), body, span)
    }

    private fun statement(stmt: Stmt): Statement = when (stmt) {
        is Try -> {
            if (!application || stmt.handler == null && stmt.cleanup == null) unsupported(stmt, "try 需要 NeLua 模式及 catch 或 finally")
            // VM lowering uses separate closures for try/catch. A nested function
            // inside either block has its own tuple and starts with depth zero.
            val owner = functions.lastOrNull()
            if (owner != null) owner.protectedDepth++
            val protect = Statement.Protect(stmt.body.statements.map(::statement), stmt.error?.let(::symbol),
                stmt.handler?.statements?.map(::statement),
                stmt.cleanup?.let { cleanup(it.start - 1, stmt.stop, it.statements) }, stmt.span())
            if (owner != null) owner.protectedDepth--
            protect
        }
        is Defer -> {
            if (!application || stmt.action !is Invoke && stmt.action !is Do) unsupported(stmt, "defer 需要 NeLua 模式及调用或 do 块")
            Statement.Deferred(cleanup(stmt.start, stmt.stop, listOf(stmt.action)), stmt.span())
        }
        is Import -> {
            if (!application) unsupported(stmt, "import 需要 NeLua 模式")
            val path = stmt.paths.singleOrNull() ?: unsupported(stmt, "import 一次只能导入一个路径")
            val id = tokens[stmt.alias?.start ?: path.start].start
            val bridge = Value.MemberRead(Value.Host("java", stmt.span()), "bind", stmt.span())
            val binding = Value.Apply(bridge, listOf(value(path)), Results.ONE, stmt.span())
            Statement.Declare(listOf(id), listOf(binding), stmt.span())
        }
        is Local -> {
            if (stmt.capture) unsupported(stmt, "不支持捕获式局部声明")
            val ids = stmt.names.map(::symbol)
            if (stmt.destructure.isEmpty()) Statement.Declare(ids, values(stmt.values), stmt.span())
            else Statement.Destructure(ids, stmt.destructure.map { read ->
                val at = tokens[read.token]
                Statement.Destructure.Read(read.key, read.parent, read.binding, Span(at.start, at.end))
            }, value(stmt.values.single()), stmt.span())
        }
        is Do -> Statement.Scope(stmt.body.statements.map(::statement), stmt.span())
        is Return -> {
            if (functions.lastOrNull()?.cleanup == true) unsupported(stmt, "清理代码中不能 return")
            Statement.Exit(values(stmt.values), stmt.span())
        }
        is Invoke -> Statement.Effect(call(stmt.call, Results.DISCARD), stmt.span())
        is FunctionDecl -> {
            if (stmt.local) {
                // Bare async declarations normally introduce locals. Require explicit local
                // here so a page author cannot silently install an ineffective hook.
                if (application && functions.size == 1 && stmt.function.async && tokens[stmt.start].text == "async") {
                    val name = tokens[stmt.target.start].text
                    if (name in ApplicationNames.syncHooks)
                        unsupported(stmt.target, "$name 必须是同步函数；局部异步函数请显式使用 local")
                }
                val target = symbol(stmt.target as? Name ?: unsupported(stmt.target, "局部函数需要简单名称"))
                val fn = lambda(stmt.function, target)
                Statement.LocalFunction(target, fn.parameters, fn.captures, fn.body, stmt.span(), fn.async, fn.variadic)
            } else {
                if (!application) unsupported(stmt, "当前模式只支持局部函数声明")
                // "function f()" assigns the existing lexical cell, including an upvalue.
                // Bind it before entering the lambda so only its body can capture it.
                val target = stmt.target
                val slot = when {
                    target is Name && owners[target.start] >= 0 -> destination(target)
                    target is Name && functions.size == 1 && tokens[target.start].text in ApplicationNames.pageHooks -> {
                        val hook = tokens[target.start].text
                        val arity = ApplicationNames.syncHooks[hook]?.parameters?.size
                        if (arity != null && (stmt.function.parameters.size != arity || stmt.function.varargToken != null))
                            unsupported(target, if (arity == 0) "$hook 必须是无参函数" else "$hook 必须有且仅有 $arity 个固定参数")
                        if (stmt.function.async) unsupported(target, "页面生命周期回调必须是同步函数")
                        Destination.MemberSlot(Value.Environment(target.span()), hook)
                    }
                    target is Member -> Destination.MemberSlot(value(target.base), tokens[target.key.start].text)
                    else -> unsupported(target, "请使用 local function 或将函数声明为表成员")
                }
                // LuaAstBindings assigns implicit self the opening parenthesis token.
                val self = if (target is Member && target.method) tokens[target.stop].start else null
                Statement.AssignList(listOf(slot), listOf(lambda(stmt.function, self = self)), stmt.span())
            }
        }
        is If -> {
            if (tokens[stmt.start].text != "if") unsupported(stmt, "请使用完整的 if 语句")
            Statement.Choose(stmt.branches.map { branch ->
                val test = branch.test?.let {
                    if (tokens.getOrNull(it.stop)?.text != "then") unsupported(it, "条件后需要显式 then")
                    value(it)
                }
                Arm(test, branch.body.statements.map(::statement), branch.span())
            }, stmt.span())
        }
        is Loop -> loop(stmt)
        is Transfer -> {
            val scope = loops.lastOrNull()
            if (!application || stmt.label != null || scope == null || scope.owner != functions.size)
                unsupported(stmt, "不支持带标签的跳转或跨函数、循环边界的跳转")
            val continuing = tokens[stmt.start].text == "continue"
            if (continuing) scope.sites.add(stmt.span())
            Statement.Jump(scope.offset, continuing, stmt.span())
        }
        is Assign -> if (application && stmt.op == "=") {
            Statement.AssignList(stmt.targets.map(::destination), values(stmt.values), stmt.span())
        } else {
            val lhs = stmt.targets.singleOrNull() ?: unsupported(stmt, "此赋值需要单个目标")
            val rhs = stmt.values.singleOrNull() ?: unsupported(stmt, "此赋值需要单个值")
            if (stmt.op == "=") {
                Statement.Store(symbol(lhs as? Name ?: unsupported(lhs, "当前模式只能为局部变量赋值")), value(rhs), stmt.span())
            } else {
                if (stmt.op != "+=" && (!application || stmt.op !in compoundOperators)) unsupported(stmt, "不支持赋值运算符 ${stmt.op}")
                val op = Span(tokens[lhs.stop].start, tokens[rhs.start - 1].end)
                val operation = stmt.op.dropLast(1)
                val target = destination(lhs)
                if (target is Destination.Slot) {
                    val read = Value.Read(target.symbol, lhs.span())
                    val update = Value.Binary(read, operation, value(rhs), stmt.span())
                    Statement.Store(target.symbol, update, stmt.span(), Expansion(lhs.span(), op, rhs.span()))
                } else {
                    fun token(i: Int) = Span(tokens[i].start, tokens[i].end)
                    val separator = when (lhs) {
                        is Member -> token(lhs.base.stop)
                        is Index -> token(lhs.base.stop)
                        else -> unsupported(lhs, "不支持此复合赋值目标")
                    }
                    val close = if (lhs is Index) token(lhs.stop - 1) else null
                    Statement.Compound(target, operation, value(rhs),
                        Expansion(lhs.span(), op, rhs.span(), separator, close, (target as? Destination.MemberSlot)?.name), stmt.span())
                }
            }
        }
        else -> unsupported(stmt, "不支持此语句形式")
    }
}
