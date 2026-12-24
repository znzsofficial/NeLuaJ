package com.nekolaska.editor

import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.editor.LuaJavaReceiver.Target
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.rules.JavaSetterRules
import com.nekolaska.language.ModernLua

/** One request and one restricted catalog. Display ranking never selects a return type. */
internal class JavaCalls(private val tokens: List<Token>, private val scopes: LuaScopes,
                         private val catalog: JavaCatalog, private val receiver: LuaJavaReceiver) {
    private val arguments = JavaArguments(tokens, scopes, receiver)
    data class Group(val owner: Target, val name: String?, val entries: List<Member>)
    data class Resolution(val group: Group, val match: JavaArguments.Match) {
        val resultType: String? get() {
            if (match.candidates.isEmpty()) return null
            if (group.name == null) return group.owner.name
            return match.candidates.map {
                if (it.type == "void" && !group.owner.static) group.owner.name else it.type
            }.distinct().singleOrNull()
        }
    }

    private val groups = mutableMapOf<Pair<Target, String?>, Group>()
    private fun group(owner: Target, name: String?): Group = groups.getOrPut(owner to name) {
        val entries = if (name == null) catalog.constructors(owner.name)
            else catalog.members(owner.name, owner.static).filter { it.name == name && it.parameters != null }
        Group(owner, name, entries)
    }

    fun at(open: Int): Group? {
        if (open < 1 || tokens[open - 1].kind != "name") return null
        if (scopes.field(open - 1)) {
            if (open < 3) return null
            return group(receiver.resolve(open - 3) ?: return null, tokens[open - 1].text)
        }
        val target = receiver.resolve(open - 1)?.takeIf { it.static } ?: return null
        return group(target, null)
    }

    fun rank(entries: List<Member>, completed: List<Expr>) = arguments.rank(entries, completed)
    /** JavaObject checks fields before setters. A single assignment adjusts a Lua
     * call to one value even when its last argument would otherwise expand. */
    class Write(val resolution: Resolution, val member: Int, val argument: Expr)

    fun property(parsed: ModernLua.Parsed, node: LuaAst.Assign): Write? {
        if (node.op != "=") return null
        val target = node.targets.singleOrNull() as? LuaAst.Member ?: return null
        val value = node.values.singleOrNull() ?: return null
        val keyToken = parsed.tokens[target.key.start]
        val key = keyToken.text
        val member = tokens.binarySearchBy(keyToken.start) { it.start }
        if (member < 2 || tokens[member - 1].text != "." || tokens[member].text != key) return null
        val start = tokens.binarySearchBy(parsed.tokens[value.start].start) { it.start }
        val end = tokens.binarySearchBy(parsed.tokens[value.stop - 1].end) { it.end }
        if (start < 0 || end < start) return null
        val arg = Expr(start, end + 1)
        val owner = receiver.resolve(member - 2)?.takeUnless { it.static } ?: return null
        val name = JavaSetterRules.setterName(key) ?: return null
        val members = catalog.members(owner.name, false)
        if (members.any { it.name == key && it.parameters == null }) return null
        val group = group(owner, name)
        if (group.entries.none { it.parameters?.size == 1 }) return null
        return Write(Resolution(group, arguments.match(group.entries, listOf(arg), expandTail = false)), member, arg)
    }
    fun resolve(owner: Target, name: String?, args: List<Expr>) = resolve(group(owner, name), args)

    fun resolve(group: Group, args: List<Expr>): Resolution? {
        if (group.entries.isEmpty()) return null
        return Resolution(group, arguments.match(group.entries, args))
    }
}
