package com.nekolaska.editor

import java.io.File

/** A unique source location or a class/member query for the API browser. */
internal class JavaDefinition private constructor(
    val owner: String, val member: String, val source: LuaDefinitions.Target?,
    val signatures: List<EditorCompletion.Row>, val mismatch: String?,
    val validate: (Map<File, String>) -> Boolean
) {
    companion object {
        fun resolve(platform: JavaCatalog, root: File, document: SourceSnapshot, caret: Int,
                    drafts: Map<File, String>): JavaDefinition? {
            val text = document.source
            val file = File(document.path)
            if (caret !in 0..text.length || text.length > LuaBufferTokens.MAX_UNITS ||
                !LuaDefinitions.consistent(file, text, drafts) || !LuaDefinitions.inProject(root.path, file.path)) return null
            val syntax = document.analysis
            val parsed = syntax.parsed ?: return null
            val word = parsed.tokens.firstOrNull { it.kind == "name" && caret in it.start..it.end } ?: return null
            val session = LuaAnalysisSession.read(EditorCompletion.javaProjection(text, syntax)) ?: return null
            val tokens = session.tokens
            val at = tokens.binarySearchBy(word.start) { it.start }
            if (at < 0 || tokens[at].text != word.text) return null
            val scopes = LuaScopes(tokens)
            val config = lazy { ProjectJavaHints.read(root.path, file.path, text, drafts) }
            val project = ProjectJavaMembers(root.path, file.path, drafts, config, trackDefinitions = true)
            val catalog = platform.restricted(project) { config.value.profile.allowsClass(it) }
            val receiver = LuaJavaReceiver(tokens, scopes, catalog, lazy { config.value.syncUi }, syntax)
            val owner: LuaJavaReceiver.Target
            val member: String
            val constructor: Boolean
            val candidates: List<JavaCatalog.Member>
            val mismatch: String?
            val open = at + 1
            val resolution = if (tokens.getOrNull(open)?.text == "(") {
                val group = receiver.calls.at(open) ?: return null
                val args = scopes.syntax.call(open)?.arguments ?: return null
                receiver.calls.resolve(group, args) ?: return null
            } else if (tokens.getOrNull(open)?.text == "=") {
                var assignment: LuaAst.Assign? = null
                parsed.index.visit { node ->
                    if (node !is LuaAst.Assign) return@visit
                    val target = node.targets.singleOrNull() as? LuaAst.Member ?: return@visit
                    if (parsed.tokens[target.key.start].start == word.start) assignment = node
                }
                assignment?.let { receiver.calls.property(parsed, it)?.resolution }
            } else null
            if (resolution != null) {
                val group = resolution.group
                owner = group.owner
                constructor = group.name == null
                member = group.name ?: owner.name.substringAfterLast('.').substringAfterLast('$')
                val match = resolution.match
                candidates = match.candidates.ifEmpty { group.entries }
                mismatch = if (match.candidates.isEmpty()) match.reason else null
            } else {
                if (at < 2 || tokens[at - 1].text != "." || !scopes.field(at)) return null
                owner = receiver.resolve(at - 2) ?: return null
                constructor = false
                val entries = catalog.members(owner.name, owner.static).filter { it.name == word.text }
                val field = entries.singleOrNull { it.parameters == null }
                val getter = if (entries.isEmpty()) {
                    var write = false
                    parsed.index.visit { node ->
                        if (node is LuaAst.Assign && node.targets.any { it is LuaAst.Member &&
                                parsed.tokens[it.key.start].start == word.start }) write = true
                    }
                    if (write) return null
                    receiver.getter(owner, word.text) ?: return null
                } else null
                member = getter?.name ?: word.text
                candidates = (field ?: getter)?.let { listOf(it) } ?: entries
                mismatch = null
            }
            val selected = if (mismatch == null) candidates.singleOrNull() else null
            val location = selected?.let { project.definition(owner.name, it, owner.static, constructor) }
            val check = config.value.validate ?: return null
            return JavaDefinition(owner.name, member, location, EditorCompletion.signatureRows(candidates), mismatch) { current ->
                LuaDefinitions.consistent(file, text, current) && check(current) && (!project.used || project.validate(current))
            }
        }
    }
}
