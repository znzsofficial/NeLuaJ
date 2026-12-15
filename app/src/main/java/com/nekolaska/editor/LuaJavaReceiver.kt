package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token
import com.nekolaska.rules.JavaArity

/** Prove a receiver from this buffer only. The caller decides which classes are available. */
internal class LuaJavaReceiver(
    private val tokens: List<Token>,
    private val scopes: LuaScopes,
    private val catalog: JavaCatalog = JavaCatalog(),
) {
    data class Target(val name: String, val static: Boolean)

    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind

    private fun unknownEnvironment() = tokens.indices.any {
        (at(it) == "_ENV" || at(it) == "_G") && !scopes.field(it)
    }

    fun classNameCall(method: Int): Boolean {
        if (at(method) != "bindClass" || unknownEnvironment()) return false
        if (!scopes.field(method)) return at(method - 1) != "function" && bindClass(method)
        val owner = method - 2
        return at(method - 1) == "." && at(owner) == "luajava" && !scopes.field(owner) && global(owner)
    }

    fun newInstanceClass(open: Int): String? {
        if (at(open - 1) != "newInstance" || at(open - 2) != "." || at(open - 3) != "luajava" ||
            scopes.field(open - 3) || at(open + 2) != "," || unknownEnvironment() || !global(open - 3)) return null
        return literal(open + 1)
    }

    fun resolve(index: Int): Target? {
        if (unknownEnvironment()) return null
        return resolve(index, 2)
    }

    private fun resolve(index: Int, steps: Int): Target? {
        if (index !in tokens.indices) return null
        direct(index)?.let { return it }
        if (steps == 0) return null
        // Match the complete initializer of a single local, never just its prefix.
        // Each hop consumes the same budget across both locals and inline chains.
        var last = index
        if (!scopes.field(index) && kind(index) == "name") {
            val id = scopes.binding(index) ?: return null
            if (!localValue(id) || kind(id + 2) != "name") return null
            last = id + 2
            var remaining = steps
            while (scopes.field(last + 2) && kind(last + 2) == "name") {
                if (remaining-- == 0) return null
                last += 2
                if (at(last + 1) == "(") last = scopes.functionEnd(last + 1) ?: return null
            }
            if (last == id + 2 || !boundary(last + 1)) return null
        }
        val open = if (at(last) == ")") opening(last) ?: return null else null
        val member = if (open == null) last else open - 1
        if (!scopes.field(member) || kind(member) != "name" ||
            open == null && at(member - 1) != ".") return null
        val parent = resolve(member - 2, steps - 1) ?: return null
        val arity = when {
            open == null -> null
            else -> scopes.syntax.call(open)?.arguments?.size ?: return null
        }
        // No runtime dispatch. All plausible overloads must agree, and a bridge
        // conversion to a Lua scalar or an erased Object does not prove a Java type.
        val type = catalog.members(parent.name, parent.static).asSequence()
            .filter {
                it.name == at(member) && if (arity == null) it.parameters == null
                else it.parameters != null && JavaArity.accepts(it.parameters.size, it.varargs, arity)
            }
            .map { it.type }.distinct().singleOrNull() ?: return null
        if (!binaryName.matches(type) || type in uncertainReturns) return null
        return Target(type, false)
    }

    private fun opening(close: Int) = (close - 1 downTo 1).firstOrNull {
        at(it) == "(" && scopes.functionEnd(it) == close
    }

    private fun direct(index: Int, hops: Int = 4): Target? {
        if (scopes.field(index)) return null
        if (at(index) == ")") {
            val open = opening(index) ?: return null
            val start = if (at(open - 2) == ".") open - 3 else open - 1
            return call(start, index, true, hops)
        }
        if (kind(index) != "name" || at(index - 1) == "function") return null
        if (scopes.declaration(index) >= 0) return bound(index, true, hops)
        if ((at(index) == "activity" || at(index) == "this") && global(index)) {
            return Target("com.androlua.LuaActivity", false)
        }
        return null
    }

    private fun literal(i: Int): String? {
        val name = tokens.getOrNull(i)?.literal as? String ?: return null
        return name.takeIf { it.length <= 256 && binaryName.matches(it) }
    }

    private fun localValue(id: Int) = at(id - 1) == "local" && at(id + 1) == "=" &&
        !scopes.conditionalImport(id)

    // A newline alone does not end an initializer. In particular, a suffix, a second
    // argument list, an operator or a comma must not preserve the first call's type.
    private fun boundary(next: Int) = next == tokens.size || at(next) == ";" ||
        kind(next) == "name" && at(next) != "and" && at(next) != "or"

    private fun bound(index: Int, allowConstructor: Boolean, hops: Int): Target? {
        val id = scopes.binding(index)
        if (id == null) {
            if (!allowConstructor || hops == 0) return null
            val assignment = scopes.reachingAssignment(index) ?: return null
            if (assignment.target == scopes.declaration(index)) return null
            return commonInstance(assignment.paths, hops, false)
        }
        if (allowConstructor && hops > 0 && (at(id - 1) == "," || at(id + 1) == ",")) {
            val slots = scopes.flow.multiple(id)
            if (slots != null) return commonInstance(slots, hops, true)
        }
        if (localValue(id)) {
            val rhs = id + 2
            if (kind(rhs) == "name" && boundary(rhs + 1)) {
                if (hops == 0) return null
                return if (allowConstructor) direct(rhs, hops - 1) else bound(rhs, false, hops - 1)
            }
            return call(rhs, null, allowConstructor, hops)
        }
        if (allowConstructor && hops > 0) {
            val args = scopes.flow.parameter(id)
            if (args != null) return commonInstance(args, hops, true)
        }
        val source = when {
            kind(id) == "string" -> id
            at(id - 1) == "import" -> id + 1
            else -> return null
        }
        if (scopes.conditionalImport(id) || duplicateImport(tokens[index].text)) return null
        return Target(literal(source) ?: return null, true)
    }

    // Implicit imports bind the literal token in LuaScopes. A later import with
    // the same simple name may replace it without marking the new token uncertain.
    private fun duplicateImport(name: String): Boolean {
        var seen = false
        for (i in tokens.indices) {
            if (at(i) != "import" || scopes.field(i)) continue
            var p = i + 1
            if (kind(p) == "name") {
                if (at(p) != name) continue
                if (seen) return true
                seen = true
            } else while (kind(p) == "string") {
                if ((tokens[p].literal as? String)?.substringAfterLast('.') == name) {
                    if (seen) return true
                    seen = true
                }
                if (at(p + 1) != ",") break
                p += 2
            }
        }
        return false
    }

    // Aliases and local factories share a budget. A constructor must still
    // resolve to an explicit class binding, never another instance.
    private fun call(start: Int, expectedClose: Int?, allowConstructor: Boolean, hops: Int): Target? {
        if (kind(start) != "name" || scopes.field(start) || at(start - 1) == "function") return null
        val bridge = at(start) == "luajava" && at(start + 1) == "."
        val method = if (bridge) start + 2 else start
        val args = method + 1
        val grouped = at(args) == "("
        val close = when {
            grouped -> scopes.functionEnd(args) ?: return null
            kind(args) == "string" -> args
            else -> return null
        }
        if (expectedClose != null && close != expectedClose || expectedClose == null && !boundary(close + 1)) {
            return null
        }
        if (bridge || at(method) == "bindClass") {
            val static = at(method) == "bindClass"
            if (!static && (!allowConstructor || at(method) != "newInstance")) return null
            if (bridge && !global(start) || !bridge && !bindClass(start)) return null
            val first = if (grouped) args + 1 else args
            if (grouped && first + 1 != close && (static || at(first + 1) != "," || first + 2 >= close)) {
                return null
            }
            return Target(literal(first) ?: return null, static)
        }
        if (!allowConstructor) return null
        return bound(start, false, hops)?.takeIf { it.static }?.copy(static = false)
            ?: factory(start, hops)
    }

    private fun factory(start: Int, hops: Int): Target? {
        if (hops == 0) return null
        val id = scopes.binding(start) ?: return null
        val fn = scopes.flow.function(id) ?: return null
        if (fn.end >= start) return null
        val argument = scopes.flow.returnedArgument(fn, start + 1)
        if (argument != null) return commonInstance(listOf(argument), hops, true)
        return commonInstance(scopes.flow.returns(fn) ?: return null, hops, true)
    }

    private var remaining = 128

    private fun commonInstance(expressions: List<LuaValueSyntax.Expr>, hops: Int, allowName: Boolean): Target? {
        var common: Target? = null
        for ((start, stop) in expressions) {
            if (--remaining < 0 || kind(start) != "name") return null
            val result = if (allowName && stop == start + 1) direct(start, hops - 1)
                else call(start, stop - 1, true, hops - 1)
            if (result == null || result.static || common != null && common != result) return null
            common = result
        }
        return common
    }

    private fun bindClass(i: Int): Boolean {
        if (scopes.declaration(i) < 0) return global(i)
        val id = scopes.binding(i) ?: return false
        return localValue(id) && at(id + 2) == "luajava" && at(id + 3) == "." &&
            at(id + 4) == "bindClass" && boundary(id + 5) && global(id + 2)
    }

    private fun global(index: Int): Boolean {
        if (scopes.declaration(index) >= 0) return false
        val name = tokens[index].text
        for (i in tokens.indices) {
            if (at(i) != name || scopes.field(i) || scopes.declaration(i) >= 0) continue
            if (at(i - 1) == "function" || scopes.assignmentAt(i + 1) ||
                scopes.possibleAssignmentComma(i + 1) && at(i - 1) != "(" && at(i - 1) != "return") return false
            if (name == "luajava" && (at(i + 1) != "." || scopes.assignmentAt(i + 3) ||
                    scopes.possibleAssignmentComma(i + 3))) return false
        }
        return true
    }

    private companion object {
        val uncertainReturns = setOf("java.lang.Object", "java.lang.Class", "java.lang.String",
            "java.lang.Boolean", "java.lang.Byte", "java.lang.Character", "java.lang.Short",
            "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Void")
        val binaryName = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_$]*)+")
    }
}
