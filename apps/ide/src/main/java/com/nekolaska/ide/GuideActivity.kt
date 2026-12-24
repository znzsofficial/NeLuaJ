package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

private const val READING = "guideReading"

internal fun AppCompatActivity.lastGuideChapter(): Pair<String, String>? {
    val state = getSharedPreferences(READING, android.content.Context.MODE_PRIVATE)
    val href = state.getString("href", null) ?: return null
    return href to (state.getString("label", null) ?: return null)
}

/** The WebView holds one packaged chapter. Native navigation owns the history
 * and resolves every request against the book, never against the filesystem. */
class GuideActivity : AppCompatActivity() {
    private lateinit var book: HelpBook
    private lateinit var web: WebView
    private val titleView by lazy { label("", 16, bold = true).oneLine() }
    private val position by lazy { label("", 12, R.color.subtle).oneLine() }
    private val trail = ArrayDeque<Pair<String, Int>>()
    private val reading by lazy { getSharedPreferences(READING, MODE_PRIVATE) }
    private var entry: HelpBook.Chapter? = null
    private var snippets = emptyList<String>()
    private var loading: Job? = null
    private var restoreY: Int? = null
    private var serial = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        IdeTheme.apply(this)
        super.onCreate(savedInstanceState)
        titleView.text = "开发参考"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val previous = trail.removeLastOrNull() ?: return finish()
                display(previous.first, previous.second)
            }
        })
        referenceTask {
            book = withContext(Dispatchers.IO) { readHelpBook() }
            if (isDestroyed || isFinishing) return@referenceTask
            web = WebView(this).apply {
                setBackgroundColor(ideColor(R.color.paper))
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.javaScriptEnabled = false
                webViewClient = LocalLinks()
            }
            val header = stack(true).apply {
                place(iconButton(R.drawable.ic_back, "返回") { onBackPressedDispatcher.onBackPressed() }, dp(48), dp(48))
                place(stack().apply { place(titleView); place(position) }, 0, WRAP, 1f)
                place(iconButton(R.drawable.ic_book, "目录") { HelpReader(this@GuideActivity, book).contents(entry?.guide) }, dp(48), dp(48))
                place(iconButton(R.drawable.ic_search, "搜索手册") { HelpReader(this@GuideActivity, book).search() }, dp(48), dp(48))
                place(iconButton(R.drawable.ic_editor_close, "关闭") { finish() }, dp(48), dp(48))
            }
            setContentView(stack().apply {
                fitsSystemWindows = true
                setBackgroundColor(ideColor(R.color.paper))
                place(header, FILL, dp(60))
                place(web, FILL, 0, 1f)
            })
            val paths = savedInstanceState?.getStringArrayList("paths").orEmpty()
            val offsets = savedInstanceState?.getIntArray("offsets")
            paths.forEachIndexed { i, path -> trail.addLast(path to (offsets?.getOrNull(i) ?: 0)) }
            val href = savedInstanceState?.getString("chapter") ?: intent.getStringExtra("chapter").orEmpty()
            val y = savedInstanceState?.getInt("scroll") ?: if (href == reading.getString("href", null))
                reading.getInt("scroll", 0) else 0
            display(href, y)
        }
    }

    internal fun navigate(href: String) {
        val current = entry ?: return
        if (href == current.href || book.lookup(href) == null) return
        if (trail.size >= 48) trail.removeFirst()
        trail.addLast(current.href to scrollPosition())
        display(href, 0)
    }

    private fun scrollPosition() = restoreY ?: web.scrollY

    private fun display(href: String, y: Int) {
        val chapter = book.lookup(href) ?: book.chapters.first()
        entry = chapter
        titleView.text = chapter.title
        val chapters = book.chapters.filter { it.guide == chapter.guide }
        position.text = "${chapter.guide.title}（${chapters.indexOf(chapter) + 1}/${chapters.size}）"
        snippets = emptyList()
        restoreY = y
        val url = "https://nelua.invalid/reader-${++serial}"
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val accent = ideColor(R.color.primary)
        loading?.cancel()
        loading = referenceTask {
            val page = withContext(Dispatchers.Default) { book.render(chapter, dark, accent) }
            snippets = page.snippets
            web.loadDataWithBaseURL(url, page.html, "text/html", "utf-8", null)
        }
    }

    private inner class LocalLinks : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            if (url != "https://nelua.invalid/reader-$serial") return
            val y = restoreY ?: return
            view.post {
                if (!isDestroyed && url == "https://nelua.invalid/reader-$serial") {
                    view.scrollTo(0, y)
                    restoreY = null
                }
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (!request.isForMainFrame || uri.scheme != "https" || uri.authority != "nelua.invalid" ||
                uri.query != null || restoreY != null) return true
            val path = uri.path.orEmpty().removePrefix("/")
            val chapter = entry ?: return true
            if (chapter.guide == Guide.API && path == "contract") {
                referenceTask {
                    val json = withContext(Dispatchers.IO) {
                        val data = assets.open("nelua-api.json").bufferedReader().use { it.readText() }
                        AgentContract.extract(org.json.JSONObject(data), chapter.anchor)?.toString()
                    }
                    if (entry === chapter && json != null && !isFinishing && !isDestroyed) {
                        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(chapter.title, json))
                        note("接口契约已复制")
                    }
                }
                return true
            }
            val copy = "copy/${book.chapters.indexOf(chapter)}/"
            if (path.startsWith(copy)) {
                val i = path.removePrefix(copy).toIntOrNull() ?: return true
                val source = snippets.getOrNull(i) ?: return true
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(chapter.title, source))
                note("代码已复制")
            } else navigate(path + (uri.fragment?.let { "#$it" } ?: ""))
            return true
        }
    }

    override fun onPause() {
        entry?.let {
            reading.edit().putString("href", it.href).putString("label", it.label)
                .putInt("scroll", scrollPosition()).apply()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = entry ?: return
        outState.putString("chapter", current.href)
        outState.putInt("scroll", scrollPosition())
        outState.putStringArrayList("paths", ArrayList(trail.map { it.first }))
        outState.putIntArray("offsets", trail.map { it.second }.toIntArray())
    }

    override fun onDestroy() {
        loading?.cancel()
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }
}
