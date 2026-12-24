package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.*

internal enum class ReferenceTool(val title: String) {
    SEARCH("搜索全部手册"), API("Android API 浏览"), NOTICES("第三方声明与许可"),
    COPY("复制 AI 参考原文"), CONTRACT("复制 API 契约 JSON")
}

internal fun AppCompatActivity.showHelp() {
    val titles = Guide.entries.map { it.title } + ReferenceTool.entries.map { it.title }
    MaterialAlertDialogBuilder(this).setTitle("开发参考")
        .setItems(titles.toTypedArray()) { _, item ->
            val guide = Guide.entries.getOrNull(item)
            if (guide != null) openGuide(guide)
            else openTool(ReferenceTool.entries[item - Guide.entries.size])
        }.show()
}

internal fun AppCompatActivity.referenceTask(action: suspend () -> Unit) =
    lifecycleScope.launch {
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (!isFinishing && !isDestroyed) message("无法打开帮助", e.summary()) }
    }

// Immutable packaged chapters shared by the reader, search and editor. No Activity is retained.
private object GuideIndex {
    private var book: HelpBook? = null
    @Synchronized fun read(assets: android.content.res.AssetManager): HelpBook =
        book ?: HelpBook { assets.open("res/doc/$it").bufferedReader().use { reader -> reader.readText() } }
            .also { book = it }
}

internal fun AppCompatActivity.readHelpBook() = GuideIndex.read(applicationContext.assets)

internal fun AppCompatActivity.openChapter(href: String) {
    if (isFinishing || isDestroyed) return
    if (this is GuideActivity) navigate(href)
    else startActivity(Intent(this, GuideActivity::class.java).putExtra("chapter", href))
}

internal fun AppCompatActivity.searchGuide(query: String) {
    referenceTask {
        val term = query.trim().take(128)
        val book = withContext(Dispatchers.IO) { readHelpBook() }
        val hits = withContext(Dispatchers.Default) { if (term.isEmpty()) emptyList() else book.search(term) }
        if (!isFinishing && !isDestroyed) {
            val reader = HelpReader(this@searchGuide, book)
            if (hits.isEmpty()) reader.search(term) else reader.matches(term, hits)
        }
    }
}

internal fun AppCompatActivity.openGuide(guide: Guide?) = referenceTask {
    val book = withContext(Dispatchers.IO) { readHelpBook() }
    if (!isFinishing && !isDestroyed) {
        val reader = HelpReader(this, book)
        if (guide == null) reader.search() else reader.contents(guide)
    }
}

internal fun AppCompatActivity.openTool(tool: ReferenceTool) {
    when (tool) {
        ReferenceTool.SEARCH -> openGuide(null)
        ReferenceTool.API -> AndroidApiBrowser(this).search()
        ReferenceTool.NOTICES -> referenceTask {
            val notices = withContext(Dispatchers.IO) { ThirdPartyNotice.read(applicationInfo.sourceDir) }
            if (!isFinishing && !isDestroyed) showNotices(notices)
        }
        ReferenceTool.COPY, ReferenceTool.CONTRACT -> referenceTask {
            val file = if (tool == ReferenceTool.CONTRACT) "nelua-api.json" else "NELUA.md"
            val text = withContext(Dispatchers.IO) { assets.open(file).bufferedReader().use { it.readText() } }
            if (!isFinishing && !isDestroyed) {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(file, text))
                note("已复制 $file")
            }
        }
    }
}

private fun AppCompatActivity.showNotices(notices: List<ThirdPartyNotice>) {
    MaterialAlertDialogBuilder(this).setTitle(ReferenceTool.NOTICES.title)
        .setItems(notices.map { it.title }.toTypedArray()) { _, index ->
            val notice = notices[index]
            MaterialAlertDialogBuilder(this).setTitle(notice.title).setMessage(notice.text)
                .setNeutralButton("复制原文") { _, _ ->
                    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newPlainText(notice.title, notice.text))
                    note("已复制声明")
                }
                .setNegativeButton("返回列表") { _, _ -> showNotices(notices) }
                .setPositiveButton("关闭", null).show()
        }
        .setNegativeButton("关闭", null).show()
}

internal class HelpReader(private val owner: AppCompatActivity, private val book: HelpBook) {
    private var query = ""

    fun contents(guide: Guide? = null) {
        val entries = book.chapters.filter { guide == null || guide == it.guide }
        MaterialAlertDialogBuilder(owner).setTitle(guide?.title ?: "全部章节")
            .setItems(entries.map { if (guide == null) it.label else it.title }.toTypedArray()) { _, i -> open(entries[i]) }
            .setNeutralButton("搜索") { _, _ -> search() }
            .setNegativeButton("取消", null).show()
    }

    fun search(initial: String = query) {
        query = initial
        Form(owner, "搜索全部手册", "搜索", "可输入 API、报错或控件名。多个词用空格分隔。",
            listOf(Input("关键词", query))) { form, fields ->
            query = fields.single()
            if (query.length !in 1..128) return@Form form.error("请输入 1 至 128 个字符")
            val hits = book.search(query)
            if (hits.isEmpty()) return@Form form.error("没有匹配章节，请缩短关键词")
            form.close()
            matches(query, hits)
        }
    }

    fun matches(term: String, hits: List<HelpBook.Chapter>) {
        val labels = hits.map { it.label + "\n" + it.excerpt(term) }
        MaterialAlertDialogBuilder(owner).setTitle("找到 ${hits.size} 个章节")
            .setItems(labels.toTypedArray()) { _, i -> open(hits[i]) }
            .setNeutralButton("重新搜索") { _, _ -> search(term) }
            .setNegativeButton("取消", null).show()
    }

    fun open(entry: HelpBook.Chapter) = owner.openChapter(entry.href)
}
