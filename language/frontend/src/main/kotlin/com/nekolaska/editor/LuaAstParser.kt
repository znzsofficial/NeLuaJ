package com.nekolaska.editor

import com.nekolaska.language.LuaToken as Token
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.LuaPrimitives
import com.nekolaska.language.SemanticType
import com.nekolaska.editor.LuaAst.*

/** Recursive descent for statements, Pratt parsing for expressions. Fragments
 * keep absolute token indices. Never consume a token beyond the caller's end. */
class LuaAstParser private constructor(
    private val tokens: List<Token>, private var pos: Int, private val limit: Int,
    private val diagnostic: Boolean = false,
    private val modern: ModernSyntax? = null
) {
    /** Opt-in side data. The default editor and compiler grammar stays unchanged. */
    internal class ModernSyntax {
        var tree: Block? = null
        val returns = mutableListOf<IntRange>()
        val annotations = mutableListOf<IntRange>()
        val contracts = mutableMapOf<Int, SemanticType>()
        sealed class TypeDeclaration(val range: IntRange, val token: Int)
        class Shape(range: IntRange, token: Int, val fields: List<IntRange>, val exported: Boolean) :
            TypeDeclaration(range, token)
        class TypeImport(range: IntRange, token: Int, val path: Int) : TypeDeclaration(range, token)
        val types = mutableListOf<TypeDeclaration>()
        val patterns = mutableListOf<Local>()
        val imports = mutableListOf<Import>()
        class FunctionSyntax(val node: FunctionExpr, val opening: Int, val closing: Int, val blockArrow: Boolean)
        val functions = mutableMapOf<FunctionExpr, FunctionSyntax>()
        val asyncDeclarations = mutableMapOf<FunctionExpr, FunctionDecl>()
        val operations = mutableListOf<Expr>()
        val guarded = mutableSetOf<Member>()
        val discarded = mutableSetOf<Call>()
    }

    companion object {
        internal const val MAX_DEPTH = 64
        internal const val NON_NULL_KEY = "non-null Map key"
        internal const val TYPE_DEPTH = "type depth"
        private const val MAX_CHAIN = 128
        private val keywords = setOf("and", "break", "case", "catch", "continue", "default", "defer",
            "do", "else", "elseif", "end", "false", "finally", "for", "function", "goto", "if", "in",
            "lambda", "local", "nil", "not", "or", "repeat", "return", "switch", "then", "true",
            "try", "until", "when", "while")
        fun reserved(name: String) = name in keywords
        private val stops = setOf("end", "else", "elseif", "until", "catch", "finally", "case", "default", "`")
        private val unary = setOf("not", "!", "#", "-", "~")
        private val pairs = setOf("~=", "!=", "<=", ">=", "<<", ">>", "//", "&&", "||",
            "+=", "-=", "*=", "/=", "%=", "^=", "&=", "|=", "..=")
        private val assignments = setOf("=", "+=", "-=", "*=", "/=", "//=", "%=", "^=", "&=", "|=",
            "~=", "..=", "<<=", ">>=")
        private val precedence = mapOf(
            "or" to 1, "||" to 1, "and" to 2, "&&" to 2,
            "<" to 3, ">" to 3, "<=" to 3, ">=" to 3, "==" to 3, "~=" to 3, "!=" to 3,
            "|" to 4, "~" to 5, "&" to 6, "<<" to 7, ">>" to 7, ".." to 8,
            "+" to 9, "-" to 9, "*" to 10, "/" to 10, "//" to 10, "%" to 10, "^" to 12
        )

        fun parse(tokens: List<Token>, start: Int = 0, stop: Int = tokens.size): Block? =
            fragment(tokens, start, stop) { block() }

        /** Strict compilation needs either a complete tree or the original point of failure.
         * Keep recovery tokens and completion probes out of the binding path. */
        fun parseUnit(tokens: List<Token>): UnitParse {
            if (tokens.size > Token.MAX_TOKENS) return UnitParse(null, Failure(Token.MAX_TOKENS))
            return LuaAstParser(tokens, 0, tokens.size).checkBlock()
        }

        internal fun parseModern(tokens: List<Token>, syntax: ModernSyntax): Failure? {
            if (tokens.size > Token.MAX_TOKENS) return Failure(Token.MAX_TOKENS)
            val result = LuaAstParser(tokens, 0, tokens.size, modern = syntax).checkBlock()
            syntax.tree = result.tree
            return result.failure
        }

        /** The compatibility adapter parses only a compact type, using the same depth budget. */
        internal fun contract(raw: String): SemanticType? {
            val tokens = try { LuaLexer.tokenize(raw, modern = true) } catch (_: IllegalStateException) { return null }
            return fragment(tokens, 0, tokens.size) { annotationType(MAX_DEPTH, allowTuple = true).type }
        }

        // Diagnostic probes are independent of completion recovery and never
        // publish a partial tree, even when their input contains virtual tokens.
        fun failure(tokens: List<Token>): Failure? {
            if (tokens.size > Token.MAX_TOKENS) return null
            return LuaAstParser(tokens, 0, tokens.size, diagnostic = true).checkBlock().failure
        }

        fun recover(tokens: List<Token>): Block? =
            fragment(tokens, 0, tokens.size) { block(recoverSuffix = true) }

        fun table(tokens: List<Token>, start: Int, stop: Int): Table? =
            fragment(tokens, start, stop) {
                if (word != "{") invalid()
                table()
            }

        fun arguments(tokens: List<Token>, start: Int, stop: Int): List<Expr>? =
            fragment(tokens, start, stop) { arguments() }

        private inline fun <T> fragment(tokens: List<Token>, start: Int, stop: Int,
                                        read: LuaAstParser.() -> T): T? {
            if (start < 0 || stop > tokens.size || stop < start || stop - start > Token.MAX_TOKENS)
                return null
            return try {
                val parser = LuaAstParser(tokens, start, stop)
                parser.read().takeIf { parser.pos == stop }
            } catch (_: Invalid) {
                null
            } catch (_: StackOverflowError) {
                null
            }
        }
    }

    data class Failure(val position: Int, val expected: String? = null, val open: Int = -1)
    class UnitParse internal constructor(val tree: Block?, val failure: Failure?)
    private fun checkBlock(): UnitParse = try {
        val tree = block()
        if (pos == limit) UnitParse(tree, null) else UnitParse(null, Failure(pos))
    } catch (error: Invalid) {
        UnitParse(null, Failure(pos, error.expected, error.open))
    } catch (_: StackOverflowError) {
        UnitParse(null, Failure(pos))
    }
    private class Invalid(val expected: String? = null, val open: Int = -1) : RuntimeException()
    private fun invalid(): Nothing = throw Invalid()
    private var depth = 0
    private inline fun <T> nested(read: () -> T): T {
        if (++depth > MAX_DEPTH) invalid()
        return read().also { depth-- }
    }

    private fun token(offset: Int = 0) = if (pos + offset < limit) tokens[pos + offset] else null
    private val word get() = token()?.text
    private val kind get() = token()?.kind
    private fun advance(): Int {
        val t = token() ?: invalid()
        if (!diagnostic && t.start == t.end) invalid()
        return pos++
    }
    private fun take(text: String): Boolean {
        if (word != text) return false
        advance()
        return true
    }
    private fun expect(text: String, open: Int = -1) {
        if (!take(text)) throw Invalid(text, open)
    }
    private fun name(member: Boolean = false): Name {
        if (kind != "name" || !member && word in keywords) throw Invalid("name")
        return Name(advance())
    }

    // The lexer already groups ==, .., ->, => and ::. Join the remaining
    // operator pieces only when they touch in the original UTF-16 source.
    private fun operator(): String? {
        val a = token() ?: return null
        if (a.kind != "symbol") return a.text
        val b = token(1) ?: return a.text
        if (a.end != b.start || b.kind != "symbol") return a.text
        val pair = a.text + b.text
        if (modern != null && (pair == "??" || pair == "?.")) return pair
        if (pair !in pairs) return a.text
        val c = token(2)
        return if (c?.text == "=" && c.start == b.end && pair + "=" in assignments) pair + "=" else pair
    }
    private fun consume(op: String) {
        var left = op.length
        while (left > 0) left -= tokens[advance()].text.length
    }

    private fun expressions(): List<Expr> {
        val result = mutableListOf(expression())
        while (take(",")) result.add(expression())
        return result
    }

    private fun expression(min: Int = 0): Expr = nested {
        val op = word
        var left = when {
            modern != null && startsArrow() -> function(pos, false, arrow = true)
            modern != null && word == "async" && startsArrow(1) ->
                function(advance(), false, arrow = true, async = true)
            startsAsync() -> { advance(); function(advance(), false, async = true) }
            startsAwait() -> awaitTask()
            op != null && op in unary -> Unary(advance(), op, expression(11))
            kind == "string" || kind == "number" || op == "nil" || op == "true" ||
                op == "false" || op == "..." -> Literal(advance())
            modern != null && (kind == "templateStart" || kind == "templateLiteral") -> template()
            op == "{" -> table()
            op == "function" -> function(advance(), false)
            op == "lambda" || op == "\\" -> function(advance(), true)
            op == "if" || op == "?" -> conditional()
            op == "when" -> selection()
            else -> primary()
        }
        var count = 0
        while (pos < limit && tokens[pos - 1].text != ";") {
            val binary = operator() ?: break
            val power = if (modern != null && binary == "??") 0 else precedence[binary] ?: break
            if (power < min) break
            if (++count > MAX_CHAIN) invalid()
            consume(binary)
            val right = expression(if (binary == "^" || binary == ".." || binary == "??") power else power + 1)
            left = Binary(left, binary, right)
            if (binary == "??") modern?.operations?.add(left)
        }
        left
    }

    private fun template(): Expr {
        val parts = mutableListOf<Int>()
        val holes = mutableListOf<Expr>()
        while (kind == "templateStart" || kind == "templateMore") {
            parts.add(advance())
            if (holes.size == MAX_CHAIN) invalid()
            holes.add(expression())
            if (kind != "templateMore" && kind != "templateEnd") throw Invalid("}", parts.last())
        }
        parts.add(advance())
        return Interpolated(parts, holes).also { modern!!.operations.add(it) }
    }

    // Only the prefix form is syntax. Calls, fields and ordinary variables named
    // await or async retain their existing meaning, including await("key", ...).
    private fun startsAsync() = modern != null && word == "async" && token(1)?.text == "function"
    private fun startsAwait() = modern != null && word == "await" &&
        token(1)?.kind == "name" && token(1)?.text !in keywords

    private fun awaitTask(): Call {
        val operator = Name(advance())
        val task = primary()
        return Call(operator, listOf(task), pos, prefixAwait = true).also { modern!!.operations.add(it) }
    }

    private fun primary(): Expr {
        val start = pos
        var base: Expr = if (take("(")) {
            val value = expression()
            expect(")", start)
            Group(start, value, pos)
        } else name()
        var count = 0
        while (pos < limit) {
            if (++count > MAX_CHAIN) invalid()
            base = when {
                modern != null && word == "?" && operator() == "?." -> {
                    consume("?.")
                    val field = Member(base, name(), false)
                    modern.guarded.add(field)
                    // The argument list belongs inside the lazy branch. Parentheses around
                    // the field, as in (x?.f)(), deliberately end the optional operation.
                    val operation = if (word == "(" || word == "{" || kind == "string") call(field) else field
                    modern.operations.add(operation)
                    operation
                }
                take(".") -> Member(base, name(member = true), false)
                take(":") -> call(Member(base, name(member = true), true))
                take("[") -> {
                    val open = pos - 1
                    val key = expression()
                    expect("]", open)
                    Index(base, key, pos)
                }
                word == "(" || word == "{" || kind == "string" -> call(base)
                else -> break
            }
        }
        return base
    }

    private fun arguments(): List<Expr> {
        val open = pos
        expect("(")
        if (take(")")) return emptyList()
        if (pos == limit) throw Invalid(")", open)
        val args = expressions()
        if (diagnostic && startsItem() && token(1)?.text in setOf(",", ")"))
            throw Invalid(",", open)
        expect(")", open)
        return args
    }

    private fun startsItem() = kind == "number" || kind == "string" ||
        kind == "name" && (word !in keywords || word == "true" || word == "false" || word == "nil")

    private fun call(base: Expr): Call {
        val args = when {
            word == "(" -> arguments()
            word == "{" -> listOf(nested { table() })
            kind == "string" -> listOf(Literal(advance()))
            else -> invalid()
        }
        return Call(base, args, pos)
    }

    private fun table(): Table {
        val start = advance()
        val fields = mutableListOf<Field>()
        while (word != "}") {
            if (pos == limit) throw Invalid("}", start)
            val keyStart = pos
            val computed = take("[")
            val key = when {
                computed -> expression().also { expect("]", keyStart); expect("=") }
                kind == "name" && token(1)?.text == "=" -> name().also { expect("=") }
                else -> null
            }
            fields.add(Field(keyStart, key, expression(), computed))
            if (!take(",") && !take(";")) break
        }
        if (diagnostic && startsItem() && token(1)?.text in setOf("=", ",", "}", ";"))
            throw Invalid(",", start)
        expect("}", start)
        return Table(start, fields, pos)
    }

    private fun conditional(): Conditional {
        val start = advance()
        val test = expression()
        if (modern != null) {
            if (tokens[start].text != "if") invalid()
            expect("then", start)
            val yes = expression()
            expect("else", start)
            val no = expression()
            return Conditional(start, test, listOf(yes), listOf(no), pos).also { modern.operations.add(it) }
        }
        val yes = expressions()
        take(";")
        if (!take("else")) expect("`")
        val no = expressions()
        take(";")
        return Conditional(start, test, yes, no, pos)
    }

    // Pair parentheses once. A grouped expression only becomes a lambda when followed by =>.
    private val arrowStarts by lazy {
        val starts = hashSetOf<Int>()
        val stack = ArrayDeque<Int>()
        for (i in 0 until limit) when (tokens[i].text) {
            "(" -> stack.addLast(i)
            ")" -> if (stack.isNotEmpty()) {
                val open = stack.removeLast()
                if (tokens.getOrNull(i + 1)?.text == "=>") starts.add(open)
            }
        }
        starts
    }

    private fun startsArrow(offset: Int = 0) = (token(offset)?.kind == "name" && token(offset + 1)?.text == "=>") ||
        (token(offset)?.text == "(" && pos + offset in arrowStarts)

    private fun function(start: Int, lambda: Boolean, arrow: Boolean = false, async: Boolean = false): FunctionExpr {
        val open = pos
        val grouped = take("(")
        if (!lambda && !grouped && !arrow) invalid()
        val params = mutableListOf<Name>()
        val defaults = linkedMapOf<Int, Expr>()
        var variadic: Int? = null
        if (!grouped || word != ")") {
            do {
                if (take("...")) {
                    variadic = pos - 1
                    break
                }
                params.add(name())
                if (!lambda) annotation(params.last())
                if (modern != null && grouped && !lambda && take("="))
                    defaults[params.last().start] = expression()
            } while ((!arrow || grouped) && take(","))
        }
        if (grouped) expect(")", open)
        val close = pos - 1
        if (!lambda && !arrow && modern != null && take(":")) {
            modern.contracts[close] = annotationType(MAX_DEPTH, allowTuple = true).type
            modern.returns.add(close until pos)
        }
        val marker = if (arrow) pos.also { expect("=>") } else null
        val blockArrow = arrow && take("do")
        val body = when {
            arrow && !blockArrow -> {
                val from = pos
                val value = expression()
                Block(from, pos, listOf(Return(from, listOf(value), pos)))
            }
            !lambda -> block().also { expect("end", start) }
            take("=>") -> single()
            take("->") || take(":") -> {
                val from = pos
                val values = expressions()
                val result = Return(from, values, pos)
                take(";")
                Block(from, pos, listOf(result))
            }
            else -> invalid()
        }
        val fn = FunctionExpr(start, params, variadic, body, pos, defaults, marker, async)
        if (modern != null && (async || arrow || defaults.isNotEmpty())) {
            modern.functions[fn] = ModernSyntax.FunctionSyntax(fn, open, close, blockArrow)
            modern.operations.add(fn)
        }
        return fn
    }

    private fun block(recoverSuffix: Boolean = false): Block = nested {
        val start = pos
        val statements = mutableListOf<Stmt>()
        while (pos < limit && word !in stops) {
            val boundary = pos
            try {
                if (take(";")) continue
                // Compile-time declarations are file-scoped. Keep type(x) and type = x ordinary Lua.
                if (modern != null && depth == 1) {
                    when {
                        word == "import" && token(1)?.text == "type" -> typeImport(modern)
                        word == "export" && token(1)?.text == "type" -> shape(modern, exported = true)
                        word == "type" && token(1)?.kind == "name" -> shape(modern, exported = false)
                    }
                    if (pos != boundary) continue
                }
                val item = statement()
                if (item is Return) take(";")
                statements.add(item)
                if (item is Return) break
            } catch (failure: Invalid) {
                if (!recoverSuffix) throw failure
                pos = boundary
                break
            }
        }
        // Only recover at the outermost level. A broken nested block has
        // unknown scope, so the entire containing statement is excluded.
        if (recoverSuffix && pos < limit) {
            statements.add(LuaAst.Error(pos, limit))
            pos = limit
        }
        Block(start, pos, statements)
    }

    private fun typeImport(syntax: ModernSyntax) {
        val start = advance()
        expect("type")
        if (kind != "string") throw Invalid("模块和类型名字符串")
        val path = advance()
        val token = if (take("as")) name().start else path
        syntax.types.add(ModernSyntax.TypeImport(start until pos, token, path))
    }

    private fun shape(syntax: ModernSyntax, exported: Boolean) {
        val start = pos
        if (exported) advance()
        expect("type")
        val token = name().start
        expect("=")
        val open = pos
        expect("{")
        val fields = mutableListOf<IntRange>()
        while (word != "}") {
            val field = name()
            if (word != ":") throw Invalid(":")
            annotation(field, fields)
            if (!take(",") && !take(";")) break
        }
        expect("}", open)
        syntax.types.add(ModernSyntax.Shape(start until pos, token, fields, exported))
    }

    private fun single(): Block = nested {
        val start = pos
        val action = statement()
        if (action is Return) take(";")
        Block(start, pos, listOf(action))
    }

    private fun statement(): Stmt {
        val start = pos
        if (startsAsync()) return asyncDeclaration(start, false)
        return when (word) {
            "local" -> local()
            "function" -> {
                advance()
                var target: Expr = name()
                while (take(".")) {
                    if (pos - start > MAX_CHAIN) invalid()
                    target = Member(target, name(member = true), false)
                }
                if (take(":")) target = Member(target, name(member = true), true)
                FunctionDecl(start, false, target, function(start, false))
            }
            "if" -> branches()
            "?" -> {
                advance()
                val arms = mutableListOf(Branch(start, expression(), single()))
                if (word == "else" || word == "`") arms.add(Branch(advance(), null, single()))
                If(start, arms, pos)
            }
            "return" -> {
                advance()
                val values = if (pos == limit || word in stops || word == ";") emptyList() else expressions()
                Return(start, values, pos)
            }
            "do" -> {
                advance()
                val body = block()
                expect("end", start)
                Do(start, body, pos)
            }
            "repeat", "while", "for" -> loop()
            "switch" -> selection()
            "try" -> attempt()
            "defer" -> {
                advance()
                Defer(start, nested { statement() })
            }
            "break", "continue", "goto", "::" -> {
                val op = word
                advance()
                val label = if (op == "goto" || op == "::") name() else null
                if (op == "::") expect("::")
                Transfer(start, label, pos)
            }
            "import" -> {
                advance()
                if (modern != null) {
                    if (kind != "string") throw Invalid("Java 类名字符串")
                    val path = Literal(advance())
                    val alias = if (take("as")) name() else null
                    return Import(start, alias, listOf(path), pos).also { modern.imports.add(it) }
                }
                val alias = if (kind == "name") name() else null
                val paths = mutableListOf<Literal>()
                do {
                    if (kind != "string") invalid()
                    paths.add(Literal(advance()))
                } while (alias == null && take(","))
                Import(start, alias, paths, pos)
            }
            else -> assignmentOrCall()
        }
    }

    private fun annotation(declaration: Name, ranges: MutableList<IntRange>? = modern?.annotations) {
        if (modern == null || !take(":")) return
        modern.contracts[declaration.start] = annotationType(MAX_DEPTH).type
        ranges?.add(declaration.start until pos)
    }

    // Parameter and result lists are siblings at the same signature depth.
    private class TypeRead<T>(val type: T, val remaining: Int)

    private fun typeList(budget: Int): TypeRead<List<SemanticType>> {
        val open = pos
        expect("(")
        var remaining = budget
        val types = buildList {
            if (!take(")")) {
                do {
                    val item = annotationType(budget)
                    remaining = minOf(remaining, item.remaining)
                    add(item.type)
                } while (take(","))
                expect(")", open)
            }
        }
        return TypeRead(types, remaining)
    }

    // Return the remaining depth along the longest branch, including postfix arrays.
    private fun annotationType(budget: Int, key: Boolean = false, allowTuple: Boolean = false): TypeRead<SemanticType> {
        var remaining = budget
        var type: SemanticType
        if (word == "(") {
            if (budget == 0) throw Invalid(TYPE_DEPTH)
            val inputs = typeList(budget - 1)
            // Only a declaration's whole return annotation can be a bare tuple.
            if (allowTuple && word != "->") return TypeRead(SemanticType.Tuple(inputs.type), inputs.remaining)
            expect("->")
            val outputs = typeList(budget - 1)
            remaining = minOf(inputs.remaining, outputs.remaining)
            type = SemanticType.Callback(inputs.type, outputs.type)
        } else if (word == "Map" && token(1)?.text == "<") {
            advance()
            if (budget == 0) throw Invalid(TYPE_DEPTH)
            val open = advance()
            val left = annotationType(budget - 1, key = true)
            expect(",", open)
            val right = annotationType(budget - 1)
            // Consume one token, never the expression operators >=, >> or >>=.
            expect(">", open)
            remaining = minOf(left.remaining, right.remaining)
            type = SemanticType.MapType(left.type, right.type)
        } else if (take("nil")) {
            type = SemanticType.Nil
        } else {
            val start = pos
            if (!take("function")) name()
            while (take(".")) name()
            val raw = if (start + 1 == pos) tokens[start].text else (start until pos).joinToString("") { tokens[it].text }
            type = SemanticType.Named(LuaPrimitives.canonical(raw))
        }
        while (true) {
            if (type !== SemanticType.Nil && take("?")) type = SemanticType.Nullable(type)
            if (word != "[") break
            if (remaining == 0) throw Invalid(TYPE_DEPTH)
            remaining--
            expect("]", advance())
            type = SemanticType.ListType(type)
        }
        if (key && (type === SemanticType.Nil || type is SemanticType.Nullable)) {
            pos-- // Report the outer '?' or 'nil', not the following comma.
            throw Invalid(NON_NULL_KEY)
        }
        return TypeRead(type, remaining)
    }

    private fun pattern(start: Int, syntax: ModernSyntax): Local {
        val bindings = hashSetOf<String>()
        val names = mutableListOf<Name>()
        val reads = mutableListOf<PatternRead>()
        fun group(parent: Int?): Unit = nested {
            val sequence = word == "["
            val close = if (sequence) "]" else "}"
            val open = advance()
            val keys = hashSetOf<String>()
            do {
                val at = pos
                val field = if (sequence) null else name()
                val key = if (sequence) (keys.size + 1).toString() else tokens[at].text
                if (!keys.add(key)) invalid()
                val explicit = sequence || take("=")
                if (explicit && (word == "{" || word == "[")) {
                    val i = reads.size
                    reads.add(PatternRead(key, parent, null, at))
                    group(i)
                } else {
                    val target = if (explicit) name() else checkNotNull(field)
                    if (!bindings.add(tokens[target.start].text)) invalid()
                    reads.add(PatternRead(key, parent, names.size, at))
                    names.add(target)
                }
            } while (take(",") && word != close)
            expect(close, open)
        }
        group(null)
        expect("=")
        val source = expression()
        return Local(start, names, listOf(source), false, pos, reads).also(syntax.patterns::add)
    }

    private fun asyncDeclaration(start: Int, local: Boolean): FunctionDecl {
        advance()
        val keyword = advance()
        var target: Expr = name()
        while (!local && take(".")) {
            if (pos - start > MAX_CHAIN) invalid()
            target = Member(target, name(member = true), false)
        }
        val fn = function(keyword, false, async = true)
        // APPLICATION has no implicit global writes. Export through a table.
        return FunctionDecl(start, target is Name, target, fn).also { modern!!.asyncDeclarations[fn] = it }
    }

    private fun local(): Stmt {
        val start = advance()
        if (startsAsync()) return asyncDeclaration(start, true)
        if (modern != null && (word == "{" || word == "[")) return pattern(start, modern)
        val capture = take(":")
        val explicit = !capture && take("function")
        val first = name()
        if (explicit || !capture && word == "(") {
            return FunctionDecl(start, true, first, function(if (explicit) start + 1 else start, false))
        }
        val names = mutableListOf(first)
        if (!capture) annotation(first)
        while (take(",")) {
            names.add(name())
            if (!capture) annotation(names.last())
        }
        val values = if (!capture && take("=")) expressions() else emptyList()
        return Local(start, names, values, capture, pos)
    }

    private fun assignmentOrCall(): Stmt {
        val first = if (startsAwait()) awaitTask() else primary()
        if (first is Call) {
            modern?.discarded?.add(first)
            return Invoke(first)
        }
        val targets = mutableListOf(first)
        while (take(",")) targets.add(primary())
        if (targets.any { it !is Name && it !is Member && it !is Index }) invalid()
        if (modern != null && targets.any { it is Member && it in modern.guarded }) invalid()
        val op = operator() ?: invalid()
        if (op !in assignments || op != "=" && targets.size != 1) invalid()
        consume(op)
        return Assign(targets, op, expressions())
    }

    private fun branches(): If {
        val start = pos
        val arms = mutableListOf<Branch>()
        do {
            val head = advance()
            val test = expression()
            take("then")
            arms.add(Branch(head, test, block()))
        } while (word == "elseif")
        if (word == "else") arms.add(Branch(advance(), null, block()))
        expect("end", start)
        return If(start, arms, pos)
    }

    private fun loop(): Loop {
        val start = pos
        val variables = mutableListOf<Name>()
        if (take("repeat")) {
            val body = block()
            expect("until")
            return Loop(start, variables, listOf(expression()), body, pos)
        }
        val inputs = if (take("for")) {
            variables.add(name())
            while (take(",")) variables.add(name())
            val numeric = take("=")
            if (!numeric && !take("in")) take(":")
            expressions().also {
                if (numeric && (variables.size != 1 || it.size !in 2..3)) invalid()
            }
        } else {
            expect("while")
            listOf(expression())
        }
        take("do")
        val body = block()
        expect("end", start)
        return Loop(start, variables, inputs, body, pos)
    }

    // A modern when has one value per arm. The synthetic return starts at the
    // arm delimiter so type checks can distinguish it from a function return.
    private fun choice(start: Int, selector: Expr, syntax: ModernSyntax): Selection {
        val cases = mutableListOf<Case>()
        fun arm(head: Int, labels: List<Expr>) {
            val delimiter = pos - 1
            val value = expression()
            val body = Block(delimiter, pos, listOf(Return(delimiter, listOf(value), pos)))
            cases.add(Case(head, labels, body))
        }
        do {
            val head = pos
            expect("case", start)
            val labels = expressions()
            expect("then", head)
            arm(head, labels)
        } while (word == "case")
        val fallback = pos
        expect("default", start)
        arm(fallback, emptyList())
        expect("end", start)
        return Selection(start, selector, cases, pos).also { syntax.operations.add(it) }
    }

    private fun selection(): Selection {
        val start = advance()
        val selector = expression()
        if (modern != null && tokens[start].text == "when") return choice(start, selector, modern)
        if (tokens[start].text == "switch") take("do")
        val cases = mutableListOf<Case>()
        while (word == "case") {
            val head = advance()
            val labels = expressions()
            take("then")
            cases.add(Case(head, labels, block()))
        }
        if (word == "default") cases.add(Case(advance(), emptyList(), block()))
        expect("end", start)
        return Selection(start, selector, cases, pos)
    }

    private fun attempt(): Try {
        val start = advance()
        val body = block()
        var error: Name? = null
        val handler = if (take("catch")) {
            if (take("(")) {
                val open = pos - 1
                if (word != ")") error = name()
                expect(")", open)
            }
            block()
        } else null
        val cleanup = if (take("finally")) block() else null
        expect("end", start)
        return Try(start, body, error, handler, cleanup, pos)
    }
}
