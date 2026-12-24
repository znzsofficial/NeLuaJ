package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.ApplicationNames
import com.nekolaska.language.ModernLua
import com.nekolaska.language.SemanticModel
import com.nekolaska.language.SemanticType
import com.nekolaska.rules.JavaSetterRules

/** Prove a receiver from this buffer only. The caller decides which classes are available. */
internal class LuaJavaReceiver(
    private val tokens: List<Token>,
    private val scopes: LuaScopes,
    private val catalog: JavaCatalog = JavaCatalog(),
    private val syncUi: Lazy<Boolean>? = null,
    private val modern: ModernLua.Result? = null,
) {
    val calls by lazy(LazyThreadSafetyMode.NONE) { JavaCalls(tokens, scopes, catalog, this) }
    private val environmentUnknown by lazy(LazyThreadSafetyMode.NONE) { unknownEnvironment() }

    fun scalar(arg: LuaValueSyntax.Expr): String? {
        if (arg.stop > arg.start + 1) {
            val node = scopes.syntax.node(arg.start, arg.stop)
            if (node is LuaAst.Call) javaResult(node)?.let { return it }
            if (node is LuaAst.Member && !environmentUnknown)
                resolve(arg.stop - 1, 4, 4, arg.start, true)?.takeUnless { it.static }?.let { return it.name }
            val range = tokens[arg.start].start until tokens[arg.stop - 1].end
            modern?.argumentTypes?.get(range)?.let { return it }
        }
        if (arg.stop == arg.start + 1 && kind(arg.start) == "name") {
            val id = scopes.binding(arg.start) ?: return null
            val type = modern?.semanticModel?.symbolAt(tokens[arg.start].start)?.type
            when ((type as? SemanticType.Named)?.name) {
                "string" -> return "string"
                "integer", "float", "number" -> return "number"
                "boolean" -> return "boolean"
            }
            return declarationType(id)
        }
        return null
    }

    private val openTail = SemanticModel.Returns(emptyList(), true)
    private val tails = mutableMapOf<LuaValueSyntax.Expr, SemanticModel.Returns>()
    fun tailResults(tail: LuaValueSyntax.Expr): SemanticModel.Returns? {
        val expandable = when (val node = scopes.syntax.node(tail.start, tail.stop)) {
            is LuaAst.Call -> javaResult(node) == null
            null -> at(tail.start) == "..." || at(tail.stop - 1) == ")" && opening(tail.stop - 1) != tail.start
            else -> tail.stop == tail.start + 1 && at(tail.start) == "..."
        }
        if (!expandable) return null
        return tails.getOrPut(tail) {
            val range = tokens[tail.start].start until tokens[tail.stop - 1].end
            modern?.semanticModel?.returnsAt(range) ?: openTail
        }
    }

    // JavaMethod always returns one Lua value, even for void. A non-unique
    // return type still fixes arity; an unproven call may expand in tail position.
    private val results = mutableMapOf<LuaAst.Call, String?>()
    private fun javaResult(call: LuaAst.Call): String? {
        if (call.prefixAwait || environmentUnknown) return null
        if (call in results) return results[call]
        if (--remaining < 0) return null
        results[call] = null
        val callee = call.callee
        val result = when (callee) {
            is LuaAst.Name -> resolve(callee.start)?.takeIf { it.static }?.name
            is LuaAst.Member -> {
                val base = callee.base
                val parent = resolve(base.stop - 1, 4, 4, base.start) ?: return null
                val args = call.arguments.map { LuaValueSyntax.Expr(it.start, it.stop) }
                val resolved = calls.resolve(parent, tokens[callee.key.start].text, args) ?: return null
                resolved.resultType ?: "unknown"
            }
            else -> null
        }
        results[call] = result
        return result
    }
    data class Target(val name: String, val static: Boolean, val element: String? = null)

    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind

    private fun unknownEnvironment() = tokens.indices.any {
        (at(it) == "_ENV" || at(it) == "_G") && !scopes.field(it)
    }

    fun classNameCall(method: Int): Boolean {
        if (unknownEnvironment()) return false
        val owner = method - 2
        if (nativeBind(owner)) return !scopes.field(owner) && global(owner)
        if (at(method) != "bindClass") return false
        if (!scopes.field(method)) return at(method - 1) != "function" && bindClass(method)
        return at(method - 1) == "." && at(owner) == "luajava" && !scopes.field(owner) && global(owner)
    }

    private fun nativeBind(owner: Int) =
        at(owner) == "java" && at(owner + 1) == "." && at(owner + 2) == "bind"

    fun newInstanceClass(open: Int): String? {
        if (at(open - 1) != "newInstance" || at(open - 2) != "." || at(open - 3) != "luajava" ||
            scopes.field(open - 3) || at(open + 2) != "," || unknownEnvironment() || !global(open - 3)) return null
        return literal(open + 1)
    }

    fun resolve(index: Int): Target? {
        if (environmentUnknown) return null
        return resolve(index, 4, 4)
    }

    // An expression passed by flow analysis must be consumed completely.
    // In particular, do not infer the trailing receiver of "other or F().method()".
    private fun resolve(index: Int, steps: Int, hops: Int, first: Int? = null, scalarResult: Boolean = false): Target? {
        if (index !in tokens.indices || first != null && index < first || --remaining < 0) return null
        if (first == null || first == index) direct(index, hops)?.let { return it }
        else if (at(index) == ")" || kind(index) == "string")
            call(first, index, true, hops)?.let { return it }
        if (steps == 0) return null
        if (at(index) == "]") {
            val element = scopes.syntax.indexed(index) ?: return null
            val start = element.start
            if (first != null && first != start) return null
            val array = resolve(element.base.stop - 1, steps - 1, hops, start) ?: return null
            if (array.static || !array.name.endsWith("[]")) return null
            return instance(array.name.dropLast(2))
        }
        val open = if (at(index) == ")") opening(index) ?: return null else null
        val member = if (open == null) index else open - 1
        if (!scopes.field(member) || kind(member) != "name" ||
            open == null && at(member - 1) != ".") return null
        val parent = resolve(member - 2, steps - 1, hops, first) ?: return null
        val args = if (open == null) null else scopes.syntax.call(open)?.arguments ?: return null
        val candidates: List<JavaCatalog.Member>
        val type = if (args == null) {
            val key = tokens[member].text
            val field = catalog.members(parent.name, parent.static).singleOrNull { it.name == key && it.parameters == null }
            if (field != null) {
                candidates = listOf(field)
                field.type
            } else {
                val getter = getter(parent, key) ?: return null
                candidates = listOf(getter)
                catalog.getterResult(getter)
            }
        } else {
            val call = calls.resolve(parent, tokens[member].text, args) ?: return null
            candidates = call.match.candidates
            val raw = call.resultType ?: return null
            if (raw == "java.lang.Object" && at(member) == "get" && args.size == 1) parent.element ?: raw else raw
        }
        if (scalarResult) when (type) {
            "boolean" -> return Target("boolean", false)
            "int", "byte", "short", "long", "char" -> return Target("integer", false)
            "float", "double" -> return Target("float", false)
            "java.lang.String" -> return Target("string", false)
        }
        val target = instance(type)?.copy(element = candidates.map { it.element }.distinct().singleOrNull()) ?: return null
        return if (parent.static && args == null && catalog.resourceGroup(parent.name)) target.copy(static = true) else target
    }

    fun getter(parent: Target, key: String): JavaCatalog.Member? =
        if (parent.static || syncUi?.value != true) null else catalog.getter(parent.name, key)

    private fun instance(type: String): Target? = if (binaryName.matches(type.removeSuffix("[]")) &&
        type !in uncertainReturns) Target(type, false) else null

    private val nativeParameters by lazy(LazyThreadSafetyMode.NONE) {
        modern?.parsed?.let(ApplicationNames::nativeParameters).orEmpty()
    }

    private fun callbackType(id: Int, hops: Int): String? {
        if (hops <= 0 || !scopes.stable(id)) return null
        if (at(id - 1) == "(" && at(id - 2) in ApplicationNames.syncHooks && syncUi?.value == true)
            nativeParameters[tokens[id].start]?.let { return it }
        val callback = scopes.syntax.callback(id) ?: return null
        val base = callback.setter.base
        val owner = resolve(base.stop - 1, 4, hops - 1, base.start) ?: return null
        if (owner.static) return null
        val members = catalog.members(owner.name, false)
        val key = at(callback.setter.key.start) ?: return null
        val name = if (callback.property) {
            if (syncUi?.value != true) return null
            val ordinary = JavaSetterRules.setterName(key)
            if (members.any { it.name == key && it.parameters == null || it.name == ordinary && it.parameters != null }) return null
            JavaSetterRules.listenerName(key) ?: return null
        } else key
        val setter = members.singleOrNull {
            it.name == name && it.parameters != null && (!callback.property || it.listenerSetter)
        }?.takeIf { it.listenerSetter } ?: return null
        val listener = setter.parameters?.singleOrNull() ?: return null
        val method = catalog.members(listener, false).singleOrNull {
            it.abstractMethod && (callback.method == null || it.name == callback.method)
        } ?: return null
        return method.parameters?.getOrNull(callback.position)
    }

    private val openings by lazy(LazyThreadSafetyMode.NONE) {
        IntArray(tokens.size) { -1 }.also { result ->
            for (i in tokens.indices) if (at(i) == "(")
                scopes.functionEnd(i)?.let { if (it in result.indices) result[it] = i }
        }
    }

    private fun opening(close: Int) = openings[close].takeIf { it >= 1 }

    private fun direct(index: Int, hops: Int): Target? {
        if (scopes.field(index)) return null
        if (at(index) == ")") {
            val open = opening(index) ?: return null
            val start = if (at(open - 2) == ".") open - 3 else open - 1
            return call(start, index, true, hops)
        }
        if (kind(index) != "name" || at(index - 1) == "function") return null
        if (scopes.declaration(index) >= 0) return bound(index, true, hops)
        if ((at(index) == "activity" || at(index) == "this") && global(index)) {
            if (syncUi != null) return if (at(index) == "activity" && syncUi.value)
                Target("android.app.Activity", false) else null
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

    fun declarationType(id: Int): String? {
        if (environmentUnknown || !scopes.stable(id) || --remaining < 0) return null
        if (!localValue(id)) return callbackType(id, 4)
        val value = scopes.syntax.local(id)?.values?.singleOrNull() ?: return null
        if (value !is LuaAst.Call && value !is LuaAst.Member && value !is LuaAst.Index) return null
        return resolve(value.stop - 1, 4, 4, value.start, true)?.takeUnless { it.static }?.name
    }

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
                return if (allowConstructor) resolve(rhs, 2, hops - 1) else bound(rhs, false, hops - 1)
            }
            call(rhs, null, allowConstructor, hops)?.let { return it }
            if (!allowConstructor || hops == 0 || kind(rhs) != "name") return null
            val stop = scopes.syntax.expression(rhs).stop
            if (stop <= rhs + 1 || !boundary(stop)) return null
            return resolve(stop - 1, 4, hops - 1, rhs)
        }
        if (allowConstructor && hops > 0) {
            callbackType(id, hops)?.let { return instance(it) }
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
        val pageBind = nativeBind(start)
        val activity = at(start) == "ui" && at(start + 1) == "." && at(start + 2) == "activity"
        val bridge = activity || pageBind || at(start) == "luajava" && at(start + 1) == "."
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
        if (activity) return if (allowConstructor && grouped && close == args + 1 && global(start))
            Target("android.app.Activity", false) else null
        if (bridge || at(method) == "bindClass") {
            val static = pageBind || at(method) == "bindClass"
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
            if (!allowName && stop == start + 1) return null
            val result = resolve(stop - 1, 2, hops - 1, start)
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

    fun hostGlobal(index: Int) = !scopes.field(index) && !unknownEnvironment() && global(index)

    private fun global(index: Int): Boolean {
        if (scopes.declaration(index) >= 0) return false
        val name = tokens[index].text
        for (i in tokens.indices) {
            if (at(i) != name || scopes.field(i) || scopes.declaration(i) >= 0) continue
            if (at(i - 1) == "function" || scopes.assignmentAt(i + 1) ||
                scopes.possibleAssignmentComma(i + 1) && at(i - 1) != "(" && at(i - 1) != "return") return false
            if (name == "luajava" && (at(i + 1) != "." || scopes.assignmentAt(i + 3) ||
                    scopes.possibleAssignmentComma(i + 3))) return false
            // java.bind returns a class only while the page's global bridge is
            // intact. A dynamic access, alias or member write invalidates it.
            if ((name == "java" || name == "ui") && (at(i + 1) != "." || kind(i + 2) != "name" ||
                    at(i + 3) != "(" && kind(i + 3) != "string")) return false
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
