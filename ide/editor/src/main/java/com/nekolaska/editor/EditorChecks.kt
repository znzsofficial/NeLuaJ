package com.nekolaska.editor

import com.nekolaska.language.ModernLua
import com.nekolaska.language.SemanticChecks
import com.nekolaska.language.NeLuaSource
import java.io.File

/** Platform-only facts can be cached with a file. Project classes must remain
 * scoped to the dependency snapshot used for their completion query. */
object EditorChecks {
    /** One immutable tab snapshot. No IO until the background check actually needs Java. */
    class Project(val root: File, val drafts: Map<File, String>)
    private val reflection = JavaCatalog()
    private val platform = reflection.restricted(allow = NativeCompletionCatalog::platformClass)

    internal class Calls(val version: String, val used: AnalysisInputs.Dependencies,
                         val warnings: List<SemanticChecks.Finding>)
    internal class CallCache {
        private val entries = LinkedHashMap<File, Calls>(8, .75f, true)
        @Synchronized fun read(file: File) = entries[file]
        @Synchronized fun publish(file: File, previous: Calls?, next: Calls) {
            if (entries[file] !== previous || !next.used.retain || Thread.currentThread().isInterrupted) return
            entries[file] = next
            if (entries.size > 8) entries.remove(entries.keys.first())
        }
    }
    private val calls = CallCache()

    private fun version(source: String) = LuaDefinitions.draftVersion(source.encodeToByteArray(throwOnInvalidSequence = true))

    internal fun frozen(source: String, modern: ModernLua.Result, context: Project, path: String,
                        inputs: AnalysisInputs, used: AnalysisInputs.Dependencies): List<SemanticChecks.Finding> {
        val findings = SemanticChecks.modern(source, modern)
        if (findings.size >= 32 || '(' !in source) return findings
        val file = context.root.resolve(path)
        val members = ProjectJavaMembers(context.root.path, file.path, context.drafts,
            lazyOf(ProjectJavaHints.frozen(inputs.config)), frozen = inputs, dependencies = used)
        val catalog = reflection.restricted(members) { name ->
            inputs.profile.allowsClass(name).also { used.visibility[name] = it }
        }
        return try {
            val previous = calls.read(file)
            val version = version(source)
            val warnings = if (previous != null && previous.version == version && previous.used.matches(inputs)) {
                used.copyFrom(previous.used)
                previous.warnings
            } else javaCalls(source, modern, catalog, lazy { inputs.syncUi.also { used.syncUi = it } }).also {
                calls.publish(file, previous, Calls(version, used, it))
            }
            (warnings + findings).sortedBy { it.start }.take(32)
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
          catch (_: Exception) { used.complete = false; findings }
          catch (_: StackOverflowError) { used.complete = false; findings }
    }

    /** Replay observed queries with the current drafts before reusing call warnings. */
    internal fun project(root: File, file: File, source: String, drafts: Map<File, String>,
                         modern: ModernLua.Result = NeLuaSource.analyze(source)): List<SemanticChecks.Finding> {
        if (!file.name.endsWith(".lua") || '(' !in source) return emptyList()
        return try {
            val config = lazy { ProjectJavaHints.read(root.path, file.path, source, drafts) }
            if (modern.issues.isNotEmpty()) return emptyList()
            val previous = calls.read(file)
            val version = version(source)
            fun valid(project: ProjectJavaMembers) = config.value.validate?.invoke(drafts) == true &&
                (!project.used || project.validate(drafts))
            if (previous != null && previous.version == version) {
                val probe = AnalysisInputs.Dependencies()
                val live = ProjectJavaMembers(root.path, file.path, drafts, config, dependencies = probe)
                if (previous.used.matches(config.value.profile, config.value.syncUi, live::lookup) && probe.complete)
                    return if (valid(live)) previous.warnings else emptyList()
            }
            val used = AnalysisInputs.Dependencies()
            val project = ProjectJavaMembers(root.path, file.path, drafts, config, dependencies = used)
            val catalog = reflection.restricted(project) { name ->
                config.value.profile.allowsClass(name).also { used.visibility[name] = it }
            }
            val warnings = javaCalls(source, modern, catalog, lazy { config.value.syncUi.also { used.syncUi = it } })
            if (used.classes.isEmpty() && used.visibility.isEmpty() && used.syncUi == null && warnings.isEmpty()) return warnings
            if (!valid(project)) return emptyList()
            calls.publish(file, previous, Calls(version, used, warnings))
            warnings
        } catch (e: java.util.concurrent.CancellationException) { throw e }
          catch (_: Exception) { emptyList() }
          catch (_: StackOverflowError) { emptyList() }
    }

    @JvmStatic @JvmOverloads fun inspect(source: String, modern: ModernLua.Result,
            context: Project? = null, path: String = ""): List<SemanticChecks.Finding> {
        val findings = SemanticChecks.modern(source, modern)
        if (modern.issues.isNotEmpty() || findings.size >= 32 || '(' !in source) return findings
        return try {
            val calls = if (context == null) javaCalls(source, modern, platform)
                else project(context.root, File(path), source, context.drafts, modern)
            (calls + findings).sortedBy { it.start }.take(32)
        } catch (e: java.util.concurrent.CancellationException) { throw e }
          catch (_: IllegalStateException) { findings }
          catch (_: StackOverflowError) { findings }
    }

    private fun javaCalls(source: String, modern: ModernLua.Result, catalog: JavaCatalog,
                           syncUi: Lazy<Boolean> = lazyOf(false)): List<SemanticChecks.Finding> {
        val parsed = modern.parsed ?: return emptyList()
        val session = LuaAnalysisSession.read(EditorCompletion.javaProjection(source, modern)) ?: return emptyList()
        val tokens = session.tokens
        val scopes = LuaScopes(tokens)
        val receiver = LuaJavaReceiver(tokens, scopes, catalog, syncUi, modern)
        val warnings = mutableListOf<SemanticChecks.Finding>()
        var budget = 128
        fun report(resolution: JavaCalls.Resolution, member: Int, args: List<LuaValueSyntax.Expr>) {
            val match = resolution.match
            if (match.candidates.isNotEmpty()) return
            val slot = match.rejectedAt
            val token = tokens[if (slot == null) member else args[minOf(slot, args.lastIndex)].start]
            if (token.end > source.length || !source.regionMatches(token.start, token.text, 0, token.text.length)) return
            val name = resolution.group.name ?: tokens[member].text
            val example = resolution.group.entries.minBy { kotlin.math.abs(it.parameters!!.size - match.count) }
                .parameters!!.joinToString(", ", "(", ")") { it.substringAfterLast('.') }
            warnings.add(SemanticChecks.Finding(SemanticChecks.Kind.OPERATION, token.start, token.end, token.text,
                "$name 没有匹配的 Java 重载，${match.reason}。参考 $name$example", null))
        }
        parsed.index.visit { node ->
            if (warnings.size >= 12 || budget <= 0) return@visit
            if (node is LuaAst.Assign) {
                val write = receiver.calls.property(parsed, node) ?: return@visit
                budget--
                report(write.resolution, write.member, listOf(write.argument))
                return@visit
            }
            if (node !is LuaAst.Call || node.prefixAwait) return@visit
            val callee = node.callee
            if (callee !is LuaAst.Name && callee !is LuaAst.Member) return@visit
            val offset = parsed.tokens.getOrNull(callee.stop)?.start ?: return@visit
            val open = tokens.binarySearchBy(offset) { it.start }
            if (open < 1 || tokens[open].text != "(") return@visit
            val member = tokens[open - 1]
            if (member.kind != "name") return@visit
            val group = receiver.calls.at(open) ?: return@visit
            budget--
            val args = scopes.syntax.call(open)?.arguments ?: return@visit
            report(receiver.calls.resolve(group, args) ?: return@visit, open - 1, args)
        }
        return warnings
    }
}
