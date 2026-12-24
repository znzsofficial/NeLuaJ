package com.nekolaska.ide

import com.nekolaska.editor.EditorTextTools
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CancellationException

/** Passive search: opening a document here would change the editor's recovery focus. */
internal object ProjectTextSearch {
    const val MAX_HITS = 100
    private const val MAX_ENTRIES = 4096
    private const val TIME_NS = 2_000_000_000L

    data class Hit(val location: NeLuaRun.Location, val start: Int, val end: Int, val label: String,
                   val prefix: String = "", val matched: String = "", val suffix: String = "") {
        fun diff(replacement: String): String {
            fun snippet(value: String): String {
                val short = if (value.length <= 40) value else value.take(39).dropLastWhile { it.isHighSurrogate() } + "…"
                return short.replace("\r\n", "↵").replace('\r', '↵').replace('\n', '↵')
            }
            return "${location.line}  − $prefix${snippet(matched)}$suffix\n     + $prefix${snippet(replacement)}$suffix"
        }
    }
    data class Result(val hits: List<Hit>, val truncated: Boolean, val unreadable: Int) {
        fun complete(): List<Hit> {
            require(!truncated && unreadable == 0) { "$summary，请缩小查找范围或处理不可读文件后重试" }
            return hits
        }
        val summary get() = buildString {
            append("工程内找到 ${hits.size} 处")
            if (truncated) append("，结果已截断")
            if (unreadable > 0) append("，$unreadable 项不可读")
        }
    }

    /** Restrict the ordinary literal search before counting or truncating hits.
     * The same predicates run on the fresh snapshot just before a draft edit. */
    interface Scope {
        val atomic: Boolean get() = false
        fun validate(root: File)
        fun checkHits(root: File, hits: List<Hit>) {}
        fun accepts(file: File): Boolean
        fun locations(root: File, file: File, text: String): Set<Int>
    }
    class Unsafe(message: String) : IllegalArgumentException(message)

    fun find(root: File, overlays: Map<File, String>, term: String, matchCase: Boolean, wholeWord: Boolean,
             restrict: Scope? = null,
             clock: () -> Long = System::nanoTime): Result {
        require(term.length in 1..4096) { "请输入 1 至 4096 个字符" }
        val pattern = EditorTextTools.Literal(term, matchCase, wholeWord)
        val started = clock()
        val scope = AuthorizedProjectDirectory(root.path)
        restrict?.validate(root)
        val hits = mutableListOf<Hit>()
        var unreadable = 0
        var entries = 0
        var truncated = false
        fun stop(): Boolean {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            if (clock() - started >= TIME_NS) truncated = true
            return truncated
        }

        fun search(file: File, relative: String) {
            if (restrict != null && !restrict.accepts(file)) return
            val disk = FileMutationEngine.inspect(file.path, scope, allowDirectory = false)
            val text = overlays[file] ?: disk.bytes?.let(FileMutationEngine::decodeUtf8)
            if (disk.bytes == null || text == null || '\u0000' in text || text.startsWith('\u001b') ||
                text.startsWith("\ufeff\u001b")) {
                unreadable++
                return
            }
            val accepted = restrict?.locations(root, file, text)
            if (accepted != null && accepted.isEmpty()) return
            val draft by lazy { overlays[file]?.let(NeLuaRun::fingerprint) }
            var line = 1
            var lineStart = 0
            var cursor = 0
            pattern.scan(text, stop = ::stop) { start, end ->
                if (accepted != null && start !in accepted) return@scan
                if (hits.size == MAX_HITS) {
                    truncated = true
                    return
                }
                while (cursor < start) {
                    val c = text[cursor++]
                    if (c == '\r' || c == '\n') {
                        if (c == '\r' && text.getOrNull(cursor) == '\n') cursor++
                        line++
                        lineStart = cursor
                    }
                }
                val left = maxOf(lineStart, start - 12)
                val right = minOf(text.length, start + 32)
                val preview = text.substring(if (text[left].isLowSurrogate()) left + 1 else left,
                    if (text[right - 1].isHighSurrogate()) right - 1 else right)
                    .takeWhile { it != '\r' && it != '\n' }.trim()
                val label = "$relative:$line:${start - lineStart + 1}  $preview"
                val location = NeLuaRun.Location(file.path, line, disk.version, start, draft)
                val prefix = text.substring(left, start).dropWhile { it.isLowSurrogate() }
                val suffix = text.substring(end, minOf(text.length, end + 16)).dropLastWhile { it.isHighSurrogate() }
                    .takeWhile { it != '\r' && it != '\n' }
                hits.add(Hit(location, start, end, label, prefix, text.substring(start, end), suffix))
            }
        }

        val folders = ArrayDeque<File>()
        folders.add(root)
        while (folders.isNotEmpty() && !stop()) {
            val folder = folders.removeFirst()
            try {
                scope.requireActive()
                val path = scope.path(folder.path, allowRoot = true)
                val children = mutableListOf<String>()
                Files.newDirectoryStream(path).use { stream ->
                    for (child in stream) {
                        if (++entries > MAX_ENTRIES) { truncated = true; break }
                        if (stop()) break
                        children.add(child.fileName.toString())
                    }
                }
                for (name in children.sorted()) {
                    if (stop()) break
                    val file = folder.resolve(name)
                    val relative = file.relativeTo(root).invariantSeparatorsPath
                    if (!EditorDocumentTree.allowedPath(relative, directory = true) &&
                        !EditorDocumentTree.allowedPath(relative)) continue
                    try {
                        val info = Files.readAttributes(scope.path(file.path), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                        if (info.isDirectory && EditorDocumentTree.allowedPath(relative, directory = true)) folders.add(file)
                        else if (info.isRegularFile && EditorDocumentTree.allowedPath(relative)) search(file, relative)
                        else if (!info.isDirectory && !info.isRegularFile) unreadable++
                    } catch (error: Unsafe) { throw error }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { unreadable++ }
                }
            } catch (error: Unsafe) { throw error }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { unreadable++ }
        }
        scope.requireActive()
        stop()
        return Result(hits, truncated, unreadable)
    }

    fun confirm(root: File, overlays: Map<File, String>, hit: Hit): Boolean {
        val location = hit.location
        val file = File(location.path)
        if (!EditorDocumentTree.allowedPath(file.relativeTo(root).invariantSeparatorsPath)) return false
        val disk = FileMutationEngine.inspect(file.path, AuthorizedProjectDirectory(root.path), allowDirectory = false)
        return disk.bytes != null && disk.version == location.version &&
            overlays[file]?.let(NeLuaRun::fingerprint) == location.draft
    }
}
