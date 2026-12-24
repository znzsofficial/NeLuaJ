package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val READING = "guideReading"

internal fun AppCompatActivity.lastGuideChapter(): Pair<String, String>? {
    val state = getSharedPreferences(READING, android.content.Context.MODE_PRIVATE)
    val href = state.getString("href", null) ?: return null
    return href to (state.getString("label", null) ?: return null)
}

private data class ReadingPoint(val href: String, val block: Int = 0, val offset: Int = 0)

class GuideActivity : AppCompatActivity() {
    private lateinit var book: HelpBook
    private lateinit var list: RecyclerView
    private val rowsLayout by lazy { LinearLayoutManager(this) }
    private val titleView by lazy { label("", 16, bold = true).oneLine() }
    private val position by lazy { label("", 12, R.color.subtle).oneLine() }
    private val trail = ArrayDeque<ReadingPoint>()
    private val reading by lazy { getSharedPreferences(READING, MODE_PRIVATE) }
    private var entry: HelpBook.Chapter? = null
    private var pending: ReadingPoint? = null
    private var restoring: Bundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        IdeTheme.apply(this)
        super.onCreate(savedInstanceState)
        titleView.text = "开发参考"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val previous = trail.removeLastOrNull() ?: return finish()
                display(previous)
            }
        })
        restoring = savedInstanceState
        referenceTask {
            book = withContext(Dispatchers.IO) { readHelpBook() }
            if (isDestroyed || isFinishing) return@referenceTask
            list = RecyclerView(this).apply {
                layoutManager = rowsLayout
                itemAnimator = null
                isVerticalScrollBarEnabled = true
                val side = dp(maxOf(IdeSpace.PAGE, (resources.configuration.screenWidthDp - 680) / 2))
                setPadding(side, 0, side, dp(IdeSpace.PAGE))
                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> pending = null }
            }
            val header = stack(true).apply {
                place(iconButton(R.drawable.ic_back, "返回") { onBackPressedDispatcher.onBackPressed() }, dp(48), dp(48))
                place(stack().apply { place(titleView); place(position) }, 0, WRAP, 1f)
                place(iconButton(R.drawable.ic_book, "目录") { HelpReader(this@GuideActivity, book).contents(entry?.guide) }, dp(48), dp(48))
                place(iconButton(R.drawable.ic_search, "搜索手册") { HelpReader(this@GuideActivity, book).search() }, dp(48), dp(48))
                place(iconButton(R.drawable.ic_editor_close, "关闭") { finish() }, dp(48), dp(48))
            }
            setContentView(stack().apply {
                fitContent(this)
                setBackgroundColor(ideColor(R.color.paper))
                header.minimumHeight = dp(60)
                place(header)
                place(list, FILL, 0, 1f)
            })
            val paths = savedInstanceState?.getStringArrayList("paths").orEmpty()
            val blocks = savedInstanceState?.getIntArray("blocks")
            val offsets = savedInstanceState?.getIntArray("offsets")
            paths.forEachIndexed { i, path ->
                trail.addLast(ReadingPoint(path, blocks?.getOrNull(i) ?: 0, offsets?.getOrNull(i) ?: 0))
            }
            val href = savedInstanceState?.getString("chapter") ?: intent.getStringExtra("chapter").orEmpty()
            val point = when {
                savedInstanceState != null -> ReadingPoint(href, savedInstanceState.getInt("block"), savedInstanceState.getInt("offset"))
                href == reading.getString("href", null) -> ReadingPoint(href, reading.getInt("block", 0), reading.getInt("offset", 0))
                else -> ReadingPoint(href)
            }
            display(point)
            restoring = null
        }
    }

    internal fun navigate(href: String) {
        val current = entry ?: return
        if (href == current.href || book.lookup(href) == null) return
        if (trail.size >= 48) trail.removeFirst()
        trail.addLast(location(current))
        display(ReadingPoint(href))
    }

    private fun location(current: HelpBook.Chapter): ReadingPoint {
        pending?.let { return it }
        val index = rowsLayout.findFirstVisibleItemPosition()
        val row = rowsLayout.findViewByPosition(index) ?: return ReadingPoint(current.href)
        return ReadingPoint(current.href, index, row.top - list.paddingTop)
    }

    private fun display(point: ReadingPoint) {
        val chapter = book.lookup(point.href) ?: book.chapters.first()
        entry = chapter
        titleView.text = chapter.title
        val chapters = book.chapters.filter { it.guide == chapter.guide }
        position.text = if (chapters.size == 1) chapter.guide.title
            else "${chapter.guide.title}（${chapters.indexOf(chapter) + 1}/${chapters.size}）"
        list.stopScroll()
        list.adapter = GuideRows(book, chapter, ::navigate,
            { source -> if (entry === chapter) copy(chapter, source,
                if (chapter.guide == Guide.AI) "原文已复制" else "代码已复制") },
            { copyContract(chapter) })
        val target = if (point.href == chapter.href && point.block in 0..chapter.blocks.size + 1) point
            else ReadingPoint(chapter.href)
        pending = target
        rowsLayout.scrollToPositionWithOffset(target.block, target.offset)
    }

    private fun copyContract(chapter: HelpBook.Chapter) {
        referenceTask {
            val json = withContext(Dispatchers.IO) {
                val data = assets.open("nelua-api.json").bufferedReader().use { it.readText() }
                AgentContract.extract(org.json.JSONObject(data), chapter.anchor)?.toString()
            }
            if (entry === chapter && json != null && !isFinishing && !isDestroyed)
                copy(chapter, json, "接口契约已复制")
        }
    }

    private fun copy(chapter: HelpBook.Chapter, source: String, message: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(chapter.title, source))
        note(message)
    }

    override fun onPause() {
        entry?.let {
            val point = location(it)
            reading.edit().putString("href", it.href).putString("label", it.label)
                .putInt("block", point.block).putInt("offset", point.offset).apply()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = entry ?: run {
            restoring?.let { outState.putAll(it) }
            return
        }
        val point = location(current)
        outState.putString("chapter", point.href)
        outState.putInt("block", point.block)
        outState.putInt("offset", point.offset)
        outState.putStringArrayList("paths", ArrayList(trail.map { it.href }))
        outState.putIntArray("blocks", trail.map { it.block }.toIntArray())
        outState.putIntArray("offsets", trail.map { it.offset }.toIntArray())
    }
}
