package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token

/** Lexical identity for the supported Lua subset. Indices refer to declaration tokens,
 * not spellings. Reject unpaired blocks rather than leaking locals into another scope. */
internal class LuaScopeIndex(
    private val tokens: List<Token>,
    onName: ((Int, Int, Boolean) -> Unit)? = null,
    pairingOnly: Boolean = false
) {
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind
    private val separators = mutableSetOf<Int>()
    private val readCommas = mutableSetOf<Int>()
    private val lambdas = mutableMapOf<Int, Int>()
    private val conditionals = mutableMapOf<Int, Int>()
    private val alternatives = mutableSetOf<Int>()
    private val questionEnds = mutableMapOf<Int, Int>()
    private val questionBodies = mutableSetOf<Int>()
    private val headerEnds = mutableMapOf<Int, Int>()
    fun field(i: Int) = at(i - 1) == "." || at(i - 1) == ":" && i - 1 !in separators
    private fun shortFunction(i: Int) = at(i) == "local" && kind(i + 1) == "name" &&
        at(i + 1) != "function" && at(i + 2) == "("
    private val end = IntArray(tokens.size) { -1 }
    private val inTable = BooleanArray(tokens.size)
    private val depth = IntArray(tokens.size)
    fun depthAt(i: Int) = depth[i]
    fun moduleReturn() = moduleReturns.singleOrNull()
    private val moduleReturns = mutableListOf<Int>()
    private val owner = IntArray(tokens.size) { -1 }
    private val receivers = mutableMapOf<Int, Int>()
    private val declarations = BooleanArray(tokens.size)
    private val uncertain = BooleanArray(tokens.size)
    // A lexical reference can only see declarations in its own frame or an
    // ancestor. Equal frame levels therefore exclude captured and branch writes.
    private val frameLevel = ByteArray(tokens.size)
    private val redeclared = mutableSetOf<Int>()
    private val environment = BooleanArray(tokens.size)
    private var globalChanged = false
    private var resourcesChanged = false

    fun functionEnd(i: Int) = end[i].takeIf { it >= 0 }
    fun lambdaEnd(i: Int) = if (i in lambdas) end[i] else null
    fun declaration(i: Int) = owner[i]
    fun possibleReceiver(i: Int) = receivers[owner[i]] ?: if (declarations[i]) receivers[i] else null
    fun sameLevel(id: Int, use: Int) = frameLevel[id] == frameLevel[use]
    fun directStatement(id: Int, at: Int) = sameLevel(id, at) &&
        depth[id] == depth[at] && at !in questionBodies && !conditionalImport(at)

    fun stable(id: Int) = !uncertain[id] && !conditionalImport(id)
    fun valueEnd(start: Int) = afterExpression(start, false)
    fun binding(i: Int) = owner[i].takeIf { it >= 0 && !uncertain[it] }
    fun globalRequire(i: Int) = owner[i] < 0 && !environment[i] && !globalChanged && !declarations[i]
    fun globalResources(i: Int) = owner[i] < 0 && !environment[i] && !resourcesChanged &&
        !declarations[i] && !field(i)
    fun possibleAssignmentComma(i: Int) = at(i) == "," && i !in readCommas
    fun questionStatement(i: Int) = at(i) == "?" && i in questionEnds
    fun conditionalImport(id: Int) = id - 2 in questionEnds && !questionStatement(id - 2)

    fun assignmentAt(i: Int): Boolean {
        val op = at(i)
        return op == "=" || op in compound && at(i + 1) == "=" ||
            op in shiftsOrFloor && at(i + 1) == op && at(i + 2) == "="
    }

    init {
        pair(pairingOnly)
        if (!pairingOnly) resolve(onName)
    }

    private fun finishValues(pending: ArrayDeque<Int>, after: Int) {
        // Walk implicit ends inside out so a nested value
        // can be skipped without recursion, even for a long chain of alternatives.
        while (pending.isNotEmpty() && pending.last() > after) {
            val i = pending.removeLast()
            if (at(i) == "?" && i !in conditionals) {
                val first = afterExpression(i + 1, false)
                val split = afterBranch(first)
                questionEnds[i] = split
                val stop = if (at(split) == "else" || at(split) == "`") {
                    // A nested statement consumes its own alternative first.
                    check(split !in alternatives && split !in questionEnds)
                    afterBranch(split + 1).also { questionEnds[split] = it }
                } else split
                end[i] = stop - 1
                continue
            }
            val alternative = conditionals[i]
            val marker = alternative ?: lambdas.getValue(i)
            if (alternative != null) {
                val first = afterExpression(i + 1, false)
                check(first < marker && afterExpression(first, true, reads = true) == marker)
            }
            val body = marker + 1
            val stop = if (at(marker) == "=>") afterStatement(body)
                else afterExpression(body, true, reads = alternative != null)
            check(stop > body && !assignmentAt(stop))
            // LuaJ++ parses value lambdas and conditional values as returns.
            // Their semicolon belongs to the inner return, so an enclosing
            // question statement can still claim the following else.
            val returns = at(marker) != "=>" || at(body) == "return"
            end[i] = if (returns && at(stop) == ";") stop else stop - 1
        }
    }

    private fun lambdaHeader(i: Int) {
        val grouped = at(i + 1) == "("
        var p = i + if (grouped) 2 else 1
        if (!grouped || at(p) != ")") {
            while (true) {
                if (at(p) == "...") {
                    p++
                    break
                }
                check(kind(p) == "name" && at(p) !in reserved)
                p++
                if (at(p) != ",") break
                p++
            }
        }
        if (grouped) {
            check(at(p) == ")")
            p++
        }
        check(at(p) == "->" || at(p) == "=>" || at(p) == ":")
        separators.add(p)
        lambdas[i] = p
    }

    // A statement if owns an end; the expression form owns only its separator.
    // In particular, "else if" can also open a new statement in an ordinary block.
    private fun expectsValue(i: Int, parent: Int?): Boolean {
        val prev = at(i - 1)
        // Before the separator the enclosing expression can only take values,
        // except directly after a statement lambda's arrow.
        if (parent != null && parent in conditionals && prev != "=>") return true
        return i - 1 in alternatives || prev in valuePrefixes || prev in binary || prev in unary ||
            prev == ":" && i - 1 in separators
    }

    internal class Unclosed(val starts: List<Int>) : IllegalStateException("Missing Lua delimiters")

    private fun pair(pairingOnly: Boolean) {
        val opens = ArrayDeque<Int>()
        val pending = ArrayDeque<Int>()
        val withDefault = mutableSetOf<Int>()
        for (i in tokens.indices) {
            depth[i] = opens.size
            inTable[i] = opens.lastOrNull()?.let { at(it) == "{" } == true
            // The completion probe still contains annotations. Count : ( ... )
            // and leave type arrows unclaimed; real lambda headers own their arrows.
            if (field(i) && !(pairingOnly && at(i) == "(" && at(i - 1) == ":")) continue
            if (pairingOnly && at(i) == "?" && at(i - 1) == ">") continue
            val word = if (shortFunction(i)) "function" else at(i)
            if ((word == "?" || word == "if") && expectsValue(i, opens.lastOrNull())) {
                check(opens.size < MAX_NESTING)
                conditionals[i] = -1
                pending.addLast(i)
                opens.addLast(i)
                continue
            }
            if (word == "else" || word == "`") {
                val start = opens.lastOrNull()
                if (start != null && start in conditionals) {
                    conditionals[opens.removeLast()] = i
                    alternatives.add(i)
                }
                continue
            }
            if (word == "local" && at(i + 1) == ":") separators.add(i + 1)
            if (word == "for") {
                val separator = lastName(i + 1) + 1
                if (at(separator) == ":") separators.add(separator)
            }
            // Loops and switch own one end, with or without do. A later do opens a block.
            if (word == "do" && at(i - 1) != "=>") {
                val parent = opens.lastOrNull()
                if (parent != null && (at(parent) == "for" || at(parent) == "while" || at(parent) == "switch")) {
                    // A bare conditional or lambda in the header needs its end
                    // before we can decide whether this do introduces a block.
                    if (parent !in headerEnds) finishValues(pending, parent)
                    if (headerEnd(parent) == i) continue
                }
            }
            when (word) {
                "(", "[", "{", "function", "if", "do", "repeat", "try", "for", "while", "switch", "when" -> {
                    check(opens.size < MAX_NESTING)
                    opens.addLast(i)
                }
                ")", "]", "}", "end", "until" -> {
                    val start = opens.removeLast()
                    check(start !in conditionals)
                    val expected = when (at(start)) {
                        "(" -> ")"
                        "[" -> "]"
                        "{" -> "}"
                        "repeat" -> "until"
                        else -> "end"
                    }
                    check(word == expected)
                    end[start] = i
                }
                "lambda", "\\" -> {
                    lambdaHeader(i)
                    pending.addLast(i)
                }
                "?" -> pending.addLast(i)
                "->", "=>" -> check(i in separators || pairingOnly && word == "->")
                "case", "default" -> {
                    val parent = opens.last()
                    check((at(parent) == "switch" || at(parent) == "when") && parent !in withDefault)
                    if (word == "default") withDefault.add(parent)
                }
            }
        }
        if (opens.isNotEmpty()) {
            check(opens.none { it in conditionals })
            throw Unclosed(opens.toList())
        }
        if (!pairingOnly) finishValues(pending, -1)
    }

    private fun afterPair(i: Int): Int {
        check(end[i] > i)
        return end[i] + 1
    }

    private fun lastName(start: Int): Int {
        var p = start
        while (at(p + 1) == ",") p += 2
        return p
    }

    // Called when the header's parentheses and nested closures have been paired.
    // Cache the boundary so sibling do blocks don't rescan the same header.
    private fun headerEnd(i: Int): Int = headerEnds.getOrPut(i) {
        if (at(i) != "for") return@getOrPut afterExpression(i + 1, false)
        val separator = lastName(i + 1) + 1
        when (at(separator)) {
            "=" -> {
                check(separator == i + 2)
                val comma = afterExpression(separator + 1, false)
                check(at(comma) == ",")
                val limit = afterExpression(comma + 1, false)
                val stop = if (at(limit) == ",") afterExpression(limit + 1, false) else limit
                check(at(stop) != ",")
                stop
            }
            "in", ":" -> afterExpression(separator + 1, true)
            else -> afterExpression(separator, true)
        }
    }

    private fun checkSelector(i: Int) {
        var first = headerEnd(i)
        if (at(i) == "switch" && at(first) == "do") first++
        check(first == end[i] || at(first) == "case" || at(first) == "default")
    }

    private fun checkCase(i: Int, stop: Int) {
        var p = afterExpression(i + 1, false)
        while (at(p) == ",") {
            // Only commas between labels are known reads. Keep commas in the
            // body (including those in a multi-target assignment) conservative.
            readCommas.add(p)
            p = afterExpression(p + 1, false)
        }
        check(p <= stop && !assignmentAt(p) && at(p) != ":")
    }

    // A question branch accepts exactly one statement. A return consumes
    // its trailing semicolon; after a call it separates an enclosing else.
    private fun afterBranch(start: Int): Int {
        questionBodies.add(start)
        return when (at(start)) {
            "local" -> when {
                at(start + 1) == ":" -> lastName(start + 2) + 1
                shortFunction(start) -> afterPair(start)
                at(start + 1) == "function" -> afterPair(start + 1)
                else -> {
                    val next = lastName(start + 1) + 1
                    if (at(next) == "=") afterExpression(next + 1, true) else next
                }
            }
            "function", "while", "for" -> afterPair(start)
            "return" -> {
                val value = start + 1
                val stop = if (value == tokens.size || at(value) in returnTerminators) value
                    else afterExpression(value, true)
                if (at(stop) == ";") stop + 1 else stop
            }
            else -> afterStatement(start)
        }
    }

    // Unlike -> and :, => takes a single statement. An operator following a
    // call belongs to the enclosing expression, but an assignment owns its RHS.
    private fun afterStatement(start: Int): Int {
        when (at(start)) {
            "?" -> {
                check(questionStatement(start))
                return afterPair(start)
            }
            "do", "if", "switch" -> return afterPair(start)
            "return" -> return afterExpression(start + 1, true)
        }
        check(at(start) == "(" || kind(start) == "name" && at(start) !in reserved)
        val p = afterPrimary(start)
        if (assignmentAt(p)) {
            val equals = when {
                at(p) == "=" -> p
                at(p + 1) == "=" -> p + 1
                else -> p + 2
            }
            return afterExpression(equals + 1, true)
        }
        check(at(p) != "," && (at(p - 1) == ")" || at(p - 1) == "}" || kind(p - 1) == "string"))
        return p
    }

    private fun afterPrimary(start: Int): Int {
        // A literal cannot be a method receiver without parentheses. In particular,
        // do not consume the colon of an invalid "case 1: ..." as a method call.
        if (kind(start) == "number" || kind(start) == "string" ||
            at(start) == "true" || at(start) == "false" || at(start) == "nil") return start + 1
        var p = when (at(start)) {
            "if", "?" -> {
                check(start in conditionals)
                return afterPair(start)
            }
            "(", "{", "function", "lambda", "\\", "when" -> afterPair(start)
            "..." -> start + 1
            else -> {
                check(kind(start) == "name" && at(start) !in reserved)
                start + 1
            }
        }
        if (at(p - 1) == ";") return p
        while (true) {
            when {
                at(p) == "." || at(p) == ":" -> {
                    check(kind(p + 1) == "name")
                    if (at(p) == ":") check(at(p + 2) == "(" || at(p + 2) == "{" || kind(p + 2) == "string")
                    p += 2
                }
                at(p) == "(" || at(p) == "[" || at(p) == "{" -> p = afterPair(p)
                kind(p) == "string" -> p++
                else -> return p
            }
        }
    }

    // Only a boundary is needed. Skip complete calls, tables, subscripts and closures
    // in constant time. A newline is neither necessary nor sufficient to end an initializer.
    private fun afterExpression(start: Int, list: Boolean, reads: Boolean = false): Int {
        var p = start
        while (true) {
            while (at(p) in unary) p++
            p = afterPrimary(p)
            if (at(p - 1) == ";") return p
            val op = at(p)
            if (op !in binary && !(list && op == ",")) return p
            if (reads && op == ",") readCommas.add(p)
            p++
            if (op in comparisons && at(p) == "=" || op in doubled && at(p) == op) p++
        }
    }

    private class Frame(val block: String, val stop: Int, val locals: MutableMap<String, Int> = mutableMapOf(),
                        val parameterStart: Int = -1)

    private fun possibleWrite(i: Int): Boolean =
        assignmentAt(i + 1) || at(i - 1) == "function" && at(i + 1) == "(" ||
            !inTable[i] && possibleAssignmentComma(i + 1) && at(i - 1) != "(" && at(i - 1) != "return"

    fun reachingAssignment(use: Int, syntax: LuaValueSyntax): LuaScopes.Assignment? {
        val id = owner[use]
        if (id < 1 || id in redeclared || !uncertain[id] || !sameLevel(id, use) ||
            at(id - 1) != "local" || at(id + 1) == "," || conditionalImport(id)) return null
        val writes = mutableListOf<Int>()
        var choice = -1
        var firstChoice = -1
        var lastChoiceEnd = -1
        for (i in tokens.indices) {
            if (at(i) == "goto" || at(i) == "::" || at(i) == "defer") return null
            if (i in (id + 1) until use && at(i) == "if" && i !in conditionals &&
                directStatement(id, i) && !field(i)) choice = i
            if (owner[i] != id || !possibleWrite(i)) continue
            if (writes.size >= 64 || at(i + 1) != "=" || at(i - 1) == "," || at(i - 1) == "function") return null
            if (!directStatement(id, i)) {
                if (choice < 0 || end[choice] <= i || end[choice] >= use) return null
                if (writes.isEmpty()) firstChoice = choice
                lastChoiceEnd = end[choice]
            }
            writes.add(i)
        }
        if (writes.isEmpty()) return null
        if (lastChoiceEnd >= 0) {
            if (writes.last() >= use) return null
            val start = if (firstChoice >= 0) firstChoice else writes.first()
            val stop = if (lastChoiceEnd > writes.last()) lastChoiceEnd + 1
                else syntax.expression(writes.last() + 2).stop
            if (stop > use || at(stop) == ",") return null
            val block = syntax.block(start, stop) ?: return null
            val initial = syntax.local(id)?.values?.singleOrNull()?.let { LuaValueSyntax.Expr(it.start, it.stop) }
            return LuaAssignmentFlow(tokens, writes).resolve(block, initial)
        }
        val target = writes.lastOrNull { it < use } ?: id
        if (at(target + 1) != "=") return null
        val expr = syntax.expression(target + 2)
        if (expr.stop > use || at(expr.stop) != ";" && kind(expr.stop) != "name") return null
        return LuaScopes.Assignment(target, listOf(expr))
    }

    private fun resolve(onName: ((Int, Int, Boolean) -> Unit)?) {
        val frames = mutableListOf(Frame("chunk", tokens.size))
        val pending = mutableMapOf<Int, MutableList<Pair<Frame, Int>>>()
        fun lookup(name: String): Int {
            for (n in frames.lastIndex downTo 0) frames[n].locals[name]?.let { return it }
            return -1
        }
        fun bind(frame: Frame, id: Int) {
            if (frame.locals.put(tokens[id].text, id) != null) {
                uncertain[id] = true
                redeclared.add(id)
            }
        }
        fun declare(i: Int, from: Int? = null) {
            check(kind(i) == "name" && at(i) !in statementKeywords)
            declarations[i] = true
            onName?.invoke(i, i, false)
            if (frames.last().block == "questionElse") uncertain[i] = true
            if (from == null) bind(frames.last(), i)
            else pending.getOrPut(from) { mutableListOf() }.add(frames.last() to i)
        }
        fun openFunction(i: Int) {
            var p = i + 1
            if (kind(p) == "name") {
                p++
                while (at(p) == "." || at(p) == ":") p += 2
            }
            check(at(p) == "(")
            val frame = Frame("function", end[i], parameterStart = p)
            if (p >= i + 4 && at(p - 2) == ":") {
                // self may mutate the receiver but callers can supply a different object.
                // Track possible writes without treating self as a proven import.
                val receiver = if (p == i + 4) lookup(tokens[i + 1].text) else -1
                if (receiver >= 0) receivers[p] = receiver
                frame.locals["self"] = p
            }
            frames.add(frame)
            for (id in p + 1 until end[p] step 2) {
                check(id + 1 == end[p] || id + 2 < end[p] && at(id + 1) == ",")
                if (at(id) == "...") check(id + 1 == end[p]) else declare(id, end[p])
            }
        }
        for (i in tokens.indices) {
            // A lambda initializer can end exactly when its enclosing local becomes
            // visible. Install it in the frame where the declaration was encountered.
            pending.remove(i)?.forEach { (frame, id) -> bind(frame, id) }
            while (frames.last().stop <= i) frames.removeAt(frames.lastIndex)
            check(frames.size <= MAX_NESTING + 1)
            frameLevel[i] = frames.lastIndex.toByte()
            depth[i] = maxOf(depth[i], frames.lastIndex)
            if (i in alternatives) continue
            val branchEnd = questionEnds[i]
            if (branchEnd != null) {
                check(branchEnd <= frames.last().stop)
                // The compiler opens a fresh block only for the first statement.
                // A direct local in the alternative shadows later uses, but its
                // initialization is conditional and cannot prove a new binding.
                frames.add(if (questionStatement(i)) Frame("question", branchEnd)
                    else Frame("questionElse", branchEnd, frames.last().locals))
                continue
            }
            check(at(i) != "`")
            if (i in conditionals) {
                val stop = afterPair(i)
                check(stop <= frames.last().stop)
                frames.add(Frame("function", stop))
                continue
            }
            val marker = lambdas[i]
            if (marker != null) {
                val stop = afterPair(i)
                check(stop <= frames.last().stop)
                frames.add(Frame("function", stop, parameterStart = i))
                val grouped = at(i + 1) == "("
                val first = if (grouped) i + 2 else i + 1
                val limit = if (grouped) marker - 1 else marker
                for (id in first until limit step 2) if (at(id) != "...") declare(id)
                continue
            }
            if (kind(i) != "name" || field(i) || declarations[i] ||
                inTable[i] && at(i + 1) == "=" && at(i - 1) != "=>" && i !in questionBodies) continue
            val word = tokens[i].text
            when (word) {
                // A when expression returns its own value. A switch statement
                // can return from the containing function or module.
                "return" -> if (frames.none { it.block == "function" || it.block == "when" }) moduleReturns.add(i)
                "local" -> {
                    // Bind recursive names in the enclosing frame, before the parameters.
                    if (at(i + 1) == ":") {
                        // local:x,y creates fresh locals. Treat any existing table
                        // as potentially aliased, without guessing its new value.
                        val last = lastName(i + 2)
                        for (id in i + 2..last step 2) {
                            val previous = lookup(tokens[id].text)
                            if (previous >= 0) {
                                uncertain[previous] = true
                                receivers[id] = previous
                            }
                            declare(id, last + 1)
                        }
                    } else if (shortFunction(i)) {
                        declare(i + 1)
                        openFunction(i)
                    } else if (at(i + 1) == "function") {
                        declare(i + 2)
                    } else {
                        val last = lastName(i + 1)
                        check(at(last + 1) != "(" && at(last + 1) != "<")
                        val from = if (at(last + 1) == "=") afterExpression(last + 2, true) else last + 1
                        for (id in i + 1..last step 2) declare(id, from)
                    }
                }
                "function" -> openFunction(i)
                "for", "while" -> {
                    val stop = headerEnd(i)
                    val body = if (at(stop) == "do") stop + 1 else stop
                    check(body <= end[i])
                    frames.add(Frame(word, end[i]))
                    if (word == "for") {
                        for (id in i + 1..lastName(i + 1) step 2) declare(id, body)
                    }
                }
                "repeat" -> frames.add(Frame(word, afterExpression(end[i] + 1, false)))
                "switch", "when" -> {
                    checkSelector(i)
                    frames.add(Frame(word, end[i]))
                }
                "case", "default" -> {
                    val frame = frames.last()
                    check(frame.block == "switch" || frame.block == "when")
                    // Even the next case's label expressions see the parent bindings.
                    frame.locals.clear()
                    if (word == "case") checkCase(i, frame.stop)
                    else check(at(i + 1) != "then" && at(i + 1) != ":")
                }
                "if", "do", "try" -> if (end[i] >= 0) frames.add(Frame(word, end[i]))
                "elseif", "else", "catch", "finally" -> {
                    val frame = frames.last()
                    check(frame.block == if (word == "elseif" || word == "else") "if" else "try")
                    frame.locals.clear()
                    if (word == "catch" && at(i + 1) == "(") {
                        if (end[i + 1] != i + 2) {
                            check(end[i + 1] == i + 3)
                            declare(i + 2, i + 3)
                        }
                    }
                }
                "import" -> {
                    var p = i + 1
                    if (kind(p) == "name") {
                        check(kind(p + 1) == "string")
                        declare(p, p + 2)
                    } else while (kind(p) == "string") {
                        val key = (tokens[p].literal as? String)?.substringAfterLast('.') ?: error("Unknown import")
                        if (key != "*") frames.last().locals[key] = p
                        if (at(p + 1) != ",") break
                        p += 2
                    }
                }
                else -> {
                    val id = lookup(word)
                    owner[i] = id
                    // Highlight lexical storage, not the value. Reassignment may invalidate an
                    // import for navigation without changing whether the name is a local.
                    if (onName != null && word !in reserved && word != "defer" &&
                        at(i - 1) != "goto" && at(i - 1) != "::" && at(i + 1) != "::") {
                        if (id >= 0) {
                            // Function receivers precede the parameter list and still belong
                            // to the outer scope. Ordinary blocks do not capture anything.
                            val function = frames.lastOrNull { it.parameterStart in 0..i }
                            onName(i, id, function != null && id < function.parameterStart)
                        } else if (word != "_ENV" && lookup("_ENV") < 0) {
                            onName(i, -1, false)
                        }
                    }
                    if (word == "require" || word == "res") environment[i] = lookup("_ENV") >= 0
                    if (possibleWrite(i)) {
                        if (id >= 0) uncertain[id] = true
                        else {
                            if (word == "require" || word == "_ENV") globalChanged = true
                            if (word == "res" || word == "_ENV") resourcesChanged = true
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_NESTING = 128
        val returnTerminators = setOf(";", "else", "`", "elseif", "end", "until", "case", "default")
        val valuePrefixes = setOf("=", "(", "[", "{", ",", "return", "->", "if", "elseif",
            "while", "until", "in", "switch", "when", "case", "?")
        val unary = setOf("not", "-", "~", "!", "#")
        val compound = setOf("+", "-", "*", "/", "%", "^", "..", "&", "|", "~")
        val shiftsOrFloor = setOf("<", ">", "/")
        val comparisons = setOf(">", "<", "~", "!")
        val doubled = setOf("<", ">", "/", "&", "|")
        val binary = comparisons + doubled + setOf("+", "-", "*", "%", "^", "..", "==", "and", "or")
        val statementKeywords = setOf("local", "if", "else", "elseif", "then", "return", "end", "until",
            "do", "for", "while", "switch", "case", "default")
        val reserved = statementKeywords + setOf("and", "or", "not", "nil", "false", "true", "break", "in",
            "function", "repeat", "goto", "lambda", "try", "catch", "finally", "when", "continue")
    }
}
