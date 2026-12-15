package com.nekolaska.compiler

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstBindings
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.editor.LuaLocalLowering.Status
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.LuaToken
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.ScopeFunctions
import com.nekolaska.language.TaskApi

/** A standard chunk is opaque until checked by the Lua target. It is never presented as bound IR. */
internal sealed interface CompilerInput {
    val source: String
    class Standard(override val source: String) : CompilerInput
    class Locals(override val source: String, val body: List<Statement>, val modern: Boolean = false) : CompilerInput {
        val metadata = ProgramMetadata(body)
    }
}

/** Source positions are UTF-16, half open. A symbol is the declaration's offset in this unit.
 * Captures refer to shared mutable cells by this same identity, never a snapshot of their values. */
internal data class Span(val start: Int, val end: Int)
internal enum class ValueKind { NIL, BOOLEAN, INTEGER, STRING, DYNAMIC }
internal enum class Results { DISCARD, ONE, OPEN }
/** REQUEST consumes a host key and arguments. TASK consumes one lazy task object. */
internal enum class AwaitKind { REQUEST, TASK }
internal sealed interface Value {
    val span: Span
    val kind: ValueKind get() = ValueKind.DYNAMIC
    class Constant(val spelling: String, override val kind: ValueKind, override val span: Span) : Value
    class Read(val symbol: Int, override val span: Span) : Value
    class Host(val name: String, override val span: Span) : Value
    sealed interface Invocation : Value { val results: Results }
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
                 override val span: Span, val async: Boolean = false) : Value
    class Not(val operand: Value, override val span: Span) : Value
    class Negate(val operand: Value, override val span: Span) : Value
    class Binary(val left: Value, val operation: String, val right: Value, override val span: Span) : Value
    // Evaluate the callee first, then arguments in order. OPEN retains the arity including trailing nil.
    class Apply(val callee: Value, val arguments: List<Value>, override val results: Results, override val span: Span) : Invocation
}

internal sealed interface Statement {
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
                        val body: List<Statement>, override val span: Span, val async: Boolean) : Statement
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
internal sealed interface Destination {
    class Slot(val symbol: Int) : Destination
    class MemberSlot(val receiver: Value, val name: String) : Destination
    class IndexSlot(val receiver: Value, val key: Value) : Destination
}
internal class LoopEdit(val start: Int, val end: Int, val repeat: Boolean,
                        val sites: List<Span>, val terminal: Span?)
internal class Arm(val test: Value?, val body: List<Statement>, val span: Span)

/** Only the VM emitter needs source anchors for the target punctuation and operator. */
internal class Expansion(val target: Span, val operator: Span, val rhs: Span,
                         val separator: Span? = null, val close: Span? = null, val field: String? = null)

internal class Preparation private constructor(val status: Status, val input: CompilerInput? = null) {
    companion object {
        @JvmStatic fun prepare(source: String, dialect: Dialect): Preparation {
            if (source.startsWith('\u001b')) return Preparation(Status.REJECTED)
            return try {
                if (dialect == Dialect.STANDARD) {
                    LuaLexer.validateText(source)
                    Preparation(Status.OK, CompilerInput.Standard(source))
                } else {
                    val application = dialect == Dialect.APPLICATION
                    val parsed = if (application && NeLuaSource.enabled(source)) {
                        val modern = NeLuaSource.analyze(source)
                        if (modern.issues.isNotEmpty()) return Preparation(Status.REJECTED)
                        modern.parsed ?: return Preparation(Status.REJECTED)
                    } else null
                    val tokens = parsed?.tokens ?: LuaLexer.tokenize(source)
                    val tree = parsed?.tree ?: LuaAstParser.parse(tokens) ?: return Preparation(Status.REJECTED)
                    val body = Bind(tokens, application, parsed != null, parsed?.guarded.orEmpty()).lower(tree)
                    Preparation(Status.OK, CompilerInput.Locals(source, body, parsed != null))
                }
            } catch (_: LuaLexer.LimitExceeded) {
                Preparation(Status.LIMIT)
            } catch (_: LuaLexer.Unterminated) {
                Preparation(Status.REJECTED)
            } catch (_: LuaLexer.Unsupported) {
                Preparation(Status.UNSUPPORTED)
            } catch (_: UnsupportedNode) {
                Preparation(Status.UNSUPPORTED)
            } catch (_: StackOverflowError) {
                Preparation(Status.LIMIT)
            }
        }
    }
}

private class UnsupportedNode : RuntimeException(null, null, false, false)
private val compoundOperators = setOf("-=", "*=", "/=", "//=", "%=", "^=", "..=", "&=", "|=", "<<=", ">>=")
private val binaryOperators = setOf("+", "-", "*", "/", "%", "^", "<", "<=", ">", ">=", "==", "~=")
private val decimal = Regex("[0-9]+")
private val hostNames = setOf("tostring", "ui", "java", "pairs", "ipairs", "next")

private class Bind(private val tokens: List<LuaToken>, private val application: Boolean,
                   private val modern: Boolean, private val guarded: Set<Member>) {
    private val owners = IntArray(tokens.size) { -1 }
    private val functions = ArrayDeque<Closure>()
    private class LoopScope(val owner: Int, val offset: Int) {
        val sites = mutableListOf<Span>()
    }
    private val loops = ArrayDeque<LoopScope>()

    private class Closure(val target: Int, val cleanup: Boolean = false) {
        val captures = linkedSetOf<Int>()
    }

    fun lower(tree: Block): List<Statement> {
        LuaAstBindings.visit(tokens, tree) { use, declaration, _ ->
            owners[use] = declaration
        }
        return tree.statements.map(::statement)
    }

    private fun Node.span() = Span(tokens[start].start, tokens[stop - 1].end)

    private fun symbol(name: Name): Int {
        val index = owners[name.start]
        if (index < 0 || tokens[name.start].text == "_ENV") throw UnsupportedNode()
        val id = tokens[index].start
        // Lexical scope is already resolved. Each intervening closure needs the cell, even
        // when it only passes it on. The local function's own name lives in its parent.
        for (i in functions.indices.reversed()) {
            val function = functions[i]
            if (id > function.target) break
            function.captures.add(id)
        }
        return id
    }

    private fun values(expressions: List<Expr>) = expressions.mapIndexed { index, expr ->
        value(expr, if (index == expressions.lastIndex) Results.OPEN else Results.ONE)
    }

    private fun call(expr: Call, results: Results): Value.Invocation {
        if (expr.prefixAwait) {
            if (!modern || functions.lastOrNull()?.cleanup == true) throw UnsupportedNode()
            val task = expr.arguments.singleOrNull() ?: throw UnsupportedNode()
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
        // Task is not a first-class global. Only the listed constructors may be
        // called, and a lexical binding named Task still behaves like any table.
        if (modern && target is Member && !target.method) {
            val base = target.base as? Name
            if (base != null && owners[base.start] < 0 && tokens[base.start].text == "Task") {
                val key = member(target)
                if (TaskApi.named(key) == null) throw UnsupportedNode()
                val constructor = Value.MemberRead(Value.Host("Task", base.span()), key, target.span())
                return Value.Apply(constructor, values(expr.arguments), results, expr.span())
            }
        }
        if (application && target is Name && owners[target.start] < 0) {
            when (tokens[target.start].text) {
                "require" -> {
                    val arg = expr.arguments.singleOrNull() as? Literal ?: throw UnsupportedNode()
                    val module = tokens[arg.start].literal as? String ?: throw UnsupportedNode()
                    return Value.Module(module, results, expr.span())
                }
                "await" -> {
                    if (functions.lastOrNull()?.cleanup == true || expr.arguments.size !in 1..17) throw UnsupportedNode()
                    return Value.Await(AwaitKind.REQUEST, values(expr.arguments), results, expr.span())
                }
            }
        }
        return Value.Apply(value(expr.callee), values(expr.arguments), results, expr.span())
    }

    private fun lambda(fn: FunctionExpr, start: Int = tokens[fn.start].start, self: Int? = null): Value.Lambda {
        if (fn.vararg || (tokens[fn.start].text != "function" && (!modern || fn.arrow == null))) throw UnsupportedNode()
        val closure = Closure(start)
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
        return Value.Lambda(parameters, closure.captures.toList(), body, fn.span(), fn.async)
    }

    private fun member(expr: Member): String {
        if (!application || expr.method) throw UnsupportedNode()
        return tokens[expr.key.start].text
    }

    private fun destination(expr: Expr): Destination = when (expr) {
        is Name -> Destination.Slot(symbol(expr))
        is Member -> Destination.MemberSlot(value(expr.base), member(expr))
        is Index -> if (application) Destination.IndexSlot(value(expr.base), value(expr.key)) else throw UnsupportedNode()
        else -> throw UnsupportedNode()
    }

    private fun value(expr: Expr, results: Results = Results.ONE): Value = when (expr) {
        is Name -> {
            val key = tokens[expr.start].text
            if (application && owners[expr.start] < 0 &&
                (key in hostNames || modern && (key == "error" || ScopeFunctions.contains(key))))
                Value.Host(key, expr.span())
            else Value.Read(symbol(expr), expr.span())
        }
        is Member -> if (expr in guarded) Value.SafeRead(value(expr.base), member(expr), expr.span())
                     else Value.MemberRead(value(expr.base), member(expr), expr.span())
        is Index -> if (application) Value.IndexRead(value(expr.base), value(expr.key), expr.span()) else throw UnsupportedNode()
        is FunctionExpr -> if (application) lambda(expr) else throw UnsupportedNode()
        is Table -> {
            if (!application) throw UnsupportedNode()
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
        is Conditional -> if (modern) Value.Branch(value(expr.test), value(expr.yes.single()),
            value(expr.no.single()), expr.span()) else throw UnsupportedNode()
        is Selection -> if (modern) Value.Match(value(expr.selector), expr.cases.map { arm ->
            val result = arm.body.statements.singleOrNull() as? Return ?: throw UnsupportedNode()
            Value.MatchCase(arm.labels.map { value(it) }, value(result.values.single()))
        }, expr.span()) else throw UnsupportedNode()
        is Literal -> {
            val token = tokens[expr.start]
            val kind = when {
                token.text == "nil" -> ValueKind.NIL
                token.text == "true" || token.text == "false" -> ValueKind.BOOLEAN
                decimal.matches(token.text) -> if (token.text.toLongOrNull() != null) ValueKind.INTEGER else ValueKind.DYNAMIC
                application && token.kind == "number" && token.text.toDoubleOrNull()?.isFinite() == true -> ValueKind.DYNAMIC
                token.kind == "string" && token.literal != null -> ValueKind.STRING
                else -> throw UnsupportedNode()
            }
            Value.Constant(token.text, kind, expr.span())
        }
        is Call -> call(expr, results)
        is Group -> value(expr.value) // Parentheses always narrow calls to one value.
        is Unary -> when {
            expr.op == "-" -> Value.Negate(value(expr.operand), expr.span())
            application && expr.op == "#" -> Value.Length(value(expr.operand), expr.span())
            application && expr.op == "not" -> Value.Not(value(expr.operand), expr.span())
            else -> throw UnsupportedNode()
        }
        is Binary -> if (application && expr.op == "??") Value.Coalesce(value(expr.left), value(expr.right), expr.span())
            else if (expr.op in binaryOperators || application && expr.op in setOf("..", "and", "or", "//", "&", "|", "<<", ">>", "~"))
            Value.Binary(value(expr.left), expr.op, value(expr.right), expr.span()) else throw UnsupportedNode()
    }

    private fun loop(stmt: Loop): Statement {
        val kind = tokens[stmt.start].text
        val repeat = kind == "repeat"
        if (kind != "while" && !application) throw UnsupportedNode()
        if (!repeat && tokens[stmt.body.start - 1].text != "do") throw UnsupportedNode()
        val numeric = kind == "for" && tokens[stmt.variables.last().stop].text == "="
        if (kind == "for" && !numeric && tokens[stmt.variables.last().stop].text != "in")
            throw UnsupportedNode()
        val scope = LoopScope(functions.size, tokens[stmt.start].start)
        loops.addLast(scope)
        val body = stmt.body.statements.map {
            // Unlike other loops, until sees body locals. A continue may not jump
            // over their declarations into their scope at the condition.
            if (repeat && scope.sites.isNotEmpty() && (it is Local || it is Defer || it is Import || it is FunctionDecl && it.local))
                throw UnsupportedNode()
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
            if (!modern || stmt.handler == null && stmt.cleanup == null) throw UnsupportedNode()
            Statement.Protect(stmt.body.statements.map(::statement), stmt.error?.let(::symbol),
                stmt.handler?.statements?.map(::statement),
                stmt.cleanup?.let { cleanup(it.start - 1, stmt.stop, it.statements) }, stmt.span())
        }
        is Defer -> {
            if (!modern || stmt.action !is Invoke && stmt.action !is Do) throw UnsupportedNode()
            Statement.Deferred(cleanup(stmt.start, stmt.stop, listOf(stmt.action)), stmt.span())
        }
        is Import -> {
            if (!modern) throw UnsupportedNode()
            val path = stmt.paths.singleOrNull() ?: throw UnsupportedNode()
            val id = tokens[stmt.alias?.start ?: path.start].start
            val bridge = Value.MemberRead(Value.Host("java", stmt.span()), "bind", stmt.span())
            val binding = Value.Apply(bridge, listOf(value(path)), Results.ONE, stmt.span())
            Statement.Declare(listOf(id), listOf(binding), stmt.span())
        }
        is Local -> {
            if (stmt.capture) throw UnsupportedNode()
            val ids = stmt.names.map(::symbol)
            if (stmt.destructure.isEmpty()) Statement.Declare(ids, values(stmt.values), stmt.span())
            else Statement.Destructure(ids, stmt.destructure.map { read ->
                val at = tokens[read.token]
                Statement.Destructure.Read(read.key, read.parent, read.binding, Span(at.start, at.end))
            }, value(stmt.values.single()), stmt.span())
        }
        is Do -> Statement.Scope(stmt.body.statements.map(::statement), stmt.span())
        is Return -> {
            if (functions.lastOrNull()?.cleanup == true) throw UnsupportedNode()
            Statement.Exit(values(stmt.values), stmt.span())
        }
        is Invoke -> Statement.Effect(call(stmt.call, Results.DISCARD), stmt.span())
        is FunctionDecl -> {
            if (stmt.local) {
                val target = symbol(stmt.target as? Name ?: throw UnsupportedNode())
                val fn = lambda(stmt.function, target)
                Statement.LocalFunction(target, fn.parameters, fn.captures, fn.body, stmt.span(), fn.async)
            } else {
                if (!application) throw UnsupportedNode()
                val target = stmt.target as? Member ?: throw UnsupportedNode()
                val slot = Destination.MemberSlot(value(target.base), tokens[target.key.start].text)
                // LuaAstBindings assigns implicit self the opening parenthesis token.
                val self = if (target.method) tokens[target.stop].start else null
                Statement.AssignList(listOf(slot), listOf(lambda(stmt.function, self = self)), stmt.span())
            }
        }
        is If -> {
            if (tokens[stmt.start].text != "if") throw UnsupportedNode()
            Statement.Choose(stmt.branches.map { branch ->
                val test = branch.test?.let {
                    if (tokens.getOrNull(it.stop)?.text != "then") throw UnsupportedNode()
                    value(it)
                }
                Arm(test, branch.body.statements.map(::statement), branch.span())
            }, stmt.span())
        }
        is Loop -> loop(stmt)
        is Transfer -> {
            val scope = loops.lastOrNull()
            if (!application || stmt.label != null || scope == null || scope.owner != functions.size)
                throw UnsupportedNode()
            val continuing = tokens[stmt.start].text == "continue"
            if (continuing) scope.sites.add(stmt.span())
            Statement.Jump(scope.offset, continuing, stmt.span())
        }
        is Assign -> if (application && stmt.op == "=") {
            Statement.AssignList(stmt.targets.map(::destination), values(stmt.values), stmt.span())
        } else {
            val lhs = stmt.targets.singleOrNull() ?: throw UnsupportedNode()
            val rhs = stmt.values.singleOrNull() ?: throw UnsupportedNode()
            if (stmt.op == "=") {
                Statement.Store(symbol(lhs as? Name ?: throw UnsupportedNode()), value(rhs), stmt.span())
            } else {
                if (stmt.op != "+=" && (!application || stmt.op !in compoundOperators)) throw UnsupportedNode()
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
                        else -> throw UnsupportedNode()
                    }
                    val close = if (lhs is Index) token(lhs.stop - 1) else null
                    Statement.Compound(target, operation, value(rhs),
                        Expansion(lhs.span(), op, rhs.span(), separator, close, (target as? Destination.MemberSlot)?.name), stmt.span())
                }
            }
        }
        else -> throw UnsupportedNode()
    }
}
