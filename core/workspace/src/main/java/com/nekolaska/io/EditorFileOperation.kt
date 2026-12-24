package com.nekolaska.io

import com.nekolaska.io.EditorDocumentTree.Target
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

/** A file-tree confirmation captures one source revision, never an open-ended path grant. */
class EditorFileOperation internal constructor(
    private val tree: EditorDocumentTree,
    private val directory: AuthorizedProjectDirectory,
    private val store: EditorDocumentStore,
    private val lock: Any
) {
    class Source internal constructor(
        internal val owner: EditorFileOperation,
        internal val target: Target,
        internal val version: String,
        internal val parent: Any
    ) {
        val file: File get() = target.file
        val relative: String get() = target.relative
        val canMove: Boolean get() = !relative.equals("main.lua", true) && !relative.equals("nelua.json", true)
    }

    private fun requireClosed(target: Target, opened: Collection<File>) {
        if (opened.any { it.path.equals(target.file.path, ignoreCase = true) })
            throw EditorDocumentConflict("请先关闭文件：${target.relative}")
        if (store.load(target.relative)?.draft != null)
            throw EditorDocumentConflict("文件有未保存草稿，请先打开并保存或重新读取：${target.relative}")
    }

    private fun inspect(target: Target) =
        FileMutationEngine.inspect(target.path.toString(), directory, allowDirectory = false)

    fun prepare(file: File, opened: Collection<File>): Source = synchronized(lock) {
        val target = tree.target(file)
        requireClosed(target, opened)
        val parent = tree.parentKey(target.file)
        val before = inspect(target)
        if (before.kind != "file" || parent != tree.parentKey(target.file))
            throw EditorDocumentConflict("文件已变化，请刷新文件树")
        Source(this, target, before.version, parent)
    }

    fun copy(source: Source, target: File, opened: Collection<File>) = apply(source, target, opened, "write")
    fun move(source: Source, target: File, opened: Collection<File>) = apply(source, target, opened, "rename")
    fun delete(source: Source, opened: Collection<File>) = synchronized(lock) {
        require(source.owner === this && source.canMove) { "不能移除工程入口或配置" }
        requireClosed(source.target, opened)
        val before = inspect(source.target)
        if (before.version != source.version || source.parent != tree.parentKey(source.file))
            throw EditorDocumentConflict("源文件已改变，请重新选择")
        val journal = history
        val ticket = journal.prepare(TreeAction.REMOVE, source, null,
            Base64.getEncoder().encodeToString(requireNotNull(before.bytes)))()
        try { apply(source, null, opened, "delete") }
        catch (e: EditorDocumentConflict) {
            journal.consume(ticket)
            throw e
        }
        ticket
    }

    private val history get() = FileTreeHistory(store.transactionDirectory())

    fun prepareBatch(files: Collection<File>, opened: Collection<File>): List<TreeItem> = synchronized(lock) {
        require(files.size in 1..MAX_SELECTION) { "每次可选 1 到 $MAX_SELECTION 个文件" }
        files.distinct().map { file ->
            try { TreeItem(file, prepare(file, opened), null) }
            catch (e: Exception) { TreeItem(file, null, reason(e)) }
        }
    }

    private fun reason(e: Exception): String {
        if (e is java.util.concurrent.CancellationException || e is InterruptedException) throw e
        return e.message?.take(240) ?: "文件不可用，请刷新后重试"
    }

    class Preview internal constructor(val action: TreeAction, val folder: String,
        val directories: List<EditorDocumentTree.Entry>, val items: List<TreeItem>, internal val parent: Any?)

    private fun targetFor(source: Source, action: TreeAction, folder: String, names: Map<String, Int>): Target? {
        require(source.owner === this) { "工程会话已变化" }
        require(action == TreeAction.COPY || source.canMove) { "工程入口和配置不可移动或移除" }
        if (action == TreeAction.REMOVE) return null
        require(names[source.file.name.lowercase()] == 1) { "所选文件同名，目标冲突" }
        val target = tree.root.resolve(folder).resolve(source.file.name)
        require(!target.path.equals(source.file.path, true)) { "已在此目录" }
        val to = tree.target(target)
        require(!protectedName(to.relative)) { "目标为工程入口或配置" }
        return to
    }

    /** Keep the original source stamps while the user navigates. A skipped row can never become a write. */
    fun preview(items: List<TreeItem>, action: TreeAction, folder: String, opened: Collection<File>): Preview = synchronized(lock) {
        require(items.size in 1..MAX_SELECTION)
        require(folder.isEmpty() || EditorDocumentTree.allowedPath(folder, true)) { "目标目录无效" }
        val listing = if (action == TreeAction.REMOVE) null else tree.destination(tree.root.resolve(folder))
        val names = items.groupingBy { it.file.name.lowercase() }.eachCount()
        val checked = items.map { item ->
            val source = item.source ?: return@map item
            try {
                val to = targetFor(source, action, folder, names)
                if (to != null) {
                    require(to.file.name.lowercase() !in requireNotNull(listing).occupied) { "目标已有同名文件" }
                    requireClosed(to, opened)
                }
                item
            } catch (e: Exception) { TreeItem(item.file, null, reason(e)) }
        }
        Preview(action, folder, listing?.directories.orEmpty(), checked, listing?.key)
    }

    fun batch(items: List<TreeItem>, action: TreeAction, folder: String, opened: Collection<File>): List<TreeResult> =
        batch(preview(items, action, folder, opened), opened)

    fun batch(plan: Preview, opened: Collection<File>): List<TreeResult> = synchronized(lock) {
        val items = plan.items
        val action = plan.action
        require(items.size in 1..MAX_SELECTION)
        val names = items.groupingBy { it.file.name.lowercase() }.eachCount()
        items.map { item ->
            val source = item.source ?: return@map TreeResult(item.file, null, false, item.error)
            var destination: File? = null
            var committed = false
            try {
                val to = targetFor(source, action, plan.folder, names)
                val ticket = if (to == null) delete(source, opened) else {
                    destination = to.file
                    val journal = history
                    val reserve = journal.prepare(action, source, to.relative)
                    val id = UUID.randomUUID().toString()
                    var intent: TreeUndo? = null
                    apply(source, to.file, opened, if (action == TreeAction.COPY) "write" else "rename",
                        transactionId = id, expectedParent = plan.parent, beforeExecute = { intent = reserve() })
                    committed = true
                    requireNotNull(intent).also(journal::confirm)
                }
                TreeResult(item.file, destination, action != TreeAction.COPY, null, ticket)
            } catch (e: Exception) {
                TreeResult(item.file, destination, committed && action == TreeAction.MOVE,
                    (if (committed) "已${action.label}，未能保存撤销记录：" else "") + reason(e))
            }
        }
    }

    fun undoList(): List<TreeUndo> = synchronized(lock) { history.list() }

    fun restoreAs(item: TreeUndo, name: String, opened: Collection<File>): File = synchronized(lock) {
        require(item.action == TreeAction.REMOVE && item.target == null) { "请选择一条移除记录" }
        require(EditorDocumentTree.allowed(name, directory = false) && !protectedName(name)) { "请输入有效的普通文件名" }
        val journal = history
        val record = journal.find(item)
        val target = tree.root.resolve(name)
        restore(target, record.getString("content"), opened)
        try { journal.consume(item) }
        catch (e: Exception) { throw IOException("已另存为 $name，找回记录更新失败", e) }
        target
    }

    fun undo(items: List<TreeUndo>, opened: Collection<File>): List<TreeResult> = synchronized(lock) {
        require(items.size in 1..MAX_SELECTION)
        items.map { item ->
            val original = tree.root.resolve(item.source)
            val target = item.target?.let { tree.root.resolve(it) }
            var done = false
            try {
                val journal = history
                val record = journal.find(item)
                if (target == null) restore(original, record.getString("content"), opened)
                else {
                    val current = prepare(target, opened)
                    if (current.version != record.getString("version")) throw EditorDocumentConflict("目标已被改写，无法撤销")
                    if (item.action == TreeAction.MOVE) move(current, original, opened)
                    else {
                        val originalCopy = prepare(original, opened)
                        if (originalCopy.version != current.version)
                            throw EditorDocumentConflict("原文件已改变，保留副本")
                        apply(current, null, opened, "delete", originalCopy)
                    }
                }
                done = true
                journal.consume(item)
                TreeResult(target ?: original, original.takeUnless { item.action == TreeAction.COPY }, target != null, null)
            } catch (e: Exception) {
                TreeResult(target ?: original, null, done && target != null,
                    (if (done) "已撤销，记录更新失败：" else "") + reason(e))
            }
        }
    }

    private fun restore(file: File, content: String, opened: Collection<File>) {
        transaction { token, storage, backend ->
            val to = tree.target(file)
            require(!protectedName(to.relative)) { "不能写入工程入口或配置" }
            requireClosed(to, opened)
            val parent = tree.available(to)
            val missing = inspect(to)
            if (missing.kind != "missing") throw EditorDocumentConflict("原路径已被占用")
            val op = JSONObject().put("kind", "write").put("path", to.path.toString()).put("contentBase64", content)
            val expected = JSONArray().put(JSONObject().put("path", to.path.toString()).put("version", missing.version))
            val request = JSONObject().put("transactionId", UUID.randomUUID().toString())
                .put("scopeId", directory.scopeId).put("operation", op).put("expected", expected)
            val result = JSONObject(FileMutationEngine.execute(token, storage, request.toString(), backend) {
                if (parent != tree.parentKey(file)) throw EditorDocumentConflict()
            })
            if (result.getString("outcome") != "committed") throw IOException("找回未确认，请检查原路径")
        }
    }

    companion object {
        const val MAX_SELECTION = 20
        private fun protectedName(path: String) = path.equals("main.lua", true) || path.equals("nelua.json", true)
    }

    /** Resolve interrupted moves before enumerating tabs, including a crash between the two publications. */
    fun recover() = synchronized(lock) {
        if (File(store.transactionDirectory()).isDirectory) transaction { _, _, _ -> Unit }
    }

    private inline fun transaction(work: (String, String, ScopedFileMutationBackend) -> Unit) {
        val storage = store.transactionDirectory()
        val backend = ScopedFileMutationBackend(directory, storage, writable = true)
        val token = backend.tryAcquire("editor-files")
        if (token.isEmpty()) throw IOException("文件操作进行中，请稍后重试")
        try {
            if (!JSONObject(backend.recoverPending(token, storage, directory.scopeId)).optBoolean("recovered"))
                throw IOException("文件操作恢复未完成，请检查工程")
            work(token, storage, backend)
        } finally { backend.release(token) }
    }

    private fun apply(source: Source, target: File?, opened: Collection<File>, kind: String,
                      retained: Source? = null, transactionId: String = UUID.randomUUID().toString(),
                      expectedParent: Any? = null,
                      beforeExecute: () -> Unit = {}) = synchronized(lock) {
        require(source.owner === this) { "文件不属于当前工程会话" }
        require(kind == "write" || source.canMove) { "不能移动或删除工程入口和配置" }
        transaction { token, storage, backend ->
            val from = tree.target(source.file)
            val to = target?.let { tree.target(it) }
            if (to != null) require(!protectedName(to.relative)) { "目标为工程入口或配置" }
            requireClosed(from, opened)
            if (to != null) requireClosed(to, opened)
            val parent = to?.let(tree::available)
            if (expectedParent != null && expectedParent != parent)
                throw EditorDocumentConflict("目标目录已改变，请重新选择")
            val before = inspect(from)
            if (before.kind != "file" || before.version != source.version || source.parent != tree.parentKey(from.file))
                throw EditorDocumentConflict("文件已改变，请刷新后重试")
            val op = JSONObject().put("kind", kind)
            val expected = JSONArray()
            fun expect(node: Target, version: String) {
                expected.put(JSONObject().put("path", node.path.toString()).put("version", version))
            }
            if (kind == "write") {
                op.put("path", requireNotNull(to).path.toString())
                    .put("contentBase64", Base64.getEncoder().encodeToString(requireNotNull(before.bytes)))
            } else {
                op.put("path", from.path.toString())
                expect(from, source.version)
            }
            if (to != null) {
                val missing = inspect(to)
                if (missing.kind != "missing") throw EditorDocumentConflict("目标文件已存在")
                expect(to, missing.version)
                if (kind == "rename") op.put("target", to.path.toString())
            }
            val request = JSONObject().put("transactionId", transactionId)
                .put("scopeId", directory.scopeId).put("operation", op).put("expected", expected)
            beforeExecute()
            val result = JSONObject(FileMutationEngine.execute(token, storage, request.toString(), backend) {
                // The engine checks all write paths. Copy also has a read-only source.
                if (retained != null && (retained.parent != tree.parentKey(retained.file) ||
                        inspect(retained.target).version != retained.version)) throw EditorDocumentConflict()
                if (source.parent != tree.parentKey(from.file) || to != null && parent != tree.parentKey(to.file) ||
                    kind == "write" && inspect(from).version != source.version)
                    throw EditorDocumentConflict()
            })
            when (result.getString("outcome")) {
                "committed" -> check(result.getString("transactionId") == transactionId) { "事务回执不匹配，请检查文件" }
                "partial" -> throw IOException("文件操作未完全确认，请刷新并检查源文件和目标文件")
                else -> throw EditorDocumentConflict("文件操作未完成，请刷新并检查文件版本和目录权限")
            }
        }
    }
}
