package com.nekolaska.ide

import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.*

/** Work belongs to this home screen. Keep the index off the startup path. */
internal class ReferenceSearch(private val owner: AppCompatActivity, initial: String) {
    var query = initial
        private set
    private lateinit var field: EditText
    private lateinit var results: ListView
    private var book: HelpBook? = null
    private var pending: Job? = null
    private var words: List<String> = emptyList()

    fun clear(): Boolean {
        if (query.isEmpty()) return false
        field.text.clear()
        dismissKeyboard()
        return true
    }

    fun scrollToTop(): Boolean {
        if (query.isBlank()) return false
        results.setSelection(0)
        return true
    }

    private fun dismissKeyboard() {
        owner.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    fun attach(page: LinearLayout, inset: Int, guides: View) = with(owner) {
        val rows = Matches()
        field = inlineInput("搜索语法、控件或 API").apply {
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(InputFilter.LengthFilter(128))
            setTextColor(ideColor(R.color.ink))
            setHintTextColor(ideColor(R.color.subtle))
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            compoundDrawablePadding = dp(10)
            background = null
            pad(14, 0)
            textSize = 15f
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEARCH) dismissKeyboard()
                action == EditorInfo.IME_ACTION_SEARCH
            }
        }
        val reset = iconButton(R.drawable.ic_editor_close, "清空参考搜索") { clear() }
        page.place(stack().apply {
            pad(inset, 0)
            place(stack(true).apply {
                background = shape(R.color.muted)
                place(field, 0, dp(48), 1f)
                place(reset, dp(48), dp(48))
            })
        })
        page.place(guides, FILL, 0, 1f)
        val count = label("", 13, R.color.subtle).apply {
            pad(inset, 10)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val filters = stack()
        fun showMatches(hits: List<HelpBook.Chapter>) {
            val categories = hits.groupBy { it.guide }
            filters.removeAllViews()
            filters.visibility = if (categories.size > 1) View.VISIBLE else View.GONE
            fun select(guide: Guide?) {
                val matches = if (guide == null) hits else categories.getValue(guide)
                count.text = if (matches.isEmpty()) "没有匹配章节，试试更短的关键词" else "找到 ${matches.size} 个章节"
                rows.replace(matches)
                results.setSelection(0)
            }
            if (categories.size > 1) {
                val choices = listOf<Guide?>(null) + Guide.entries.filter { it in categories }
                filters.place(filterStrip(choices, null, { it?.title ?: "全部" }, ::select))
            }
            select(null)
        }
        results = ListView(this).apply {
            adapter = rows
            divider = null
            pad(inset, 0)
            setOnItemClickListener { _, view, position, _ ->
                val chapter = rows.entries.getOrNull(position) ?: return@setOnItemClickListener
                if (view.tag !== chapter) return@setOnItemClickListener
                dismissKeyboard()
                book?.let { HelpReader(owner, it).open(chapter) }
            }
        }
        page.place(count)
        page.place(filters)
        page.place(results, FILL, 0, 1f)
        field.doAfterTextChanged {
            query = it.toString()
            val key = query.trim()
            pending?.cancel()
            reset.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
            guides.visibility = if (key.isEmpty()) View.VISIBLE else View.GONE
            count.visibility = if (key.isEmpty()) View.GONE else View.VISIBLE
            results.visibility = count.visibility
            filters.visibility = View.GONE
            filters.removeAllViews()
            rows.replace(emptyList())
            if (key.isEmpty()) return@doAfterTextChanged
            count.text = "正在搜索…"
            pending = lifecycleScope.launch {
                delay(120)
                try {
                    val index = book ?: withContext(Dispatchers.IO) { readHelpBook() }.also { book = it }
                    val hits = withContext(Dispatchers.Default) { index.search(key) }
                    words = key.split(Regex("\\s+")).distinct().take(8)
                    showMatches(hits)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (problem: Exception) { count.text = "无法搜索手册：${problem.summary()}" }
            }
        }
        field.setText(query)
        field.setSelection(field.length())
    }

    private inner class Matches : BaseAdapter() {
        var entries = emptyList<HelpBook.Chapter>()
            private set
        fun replace(next: List<HelpBook.Chapter>) {
            entries = next
            notifyDataSetChanged()
        }
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? Row ?: Row()
            val entry = entries[position]
            row.tag = entry
            row.guide.text = entry.guide.title
            row.heading.text = highlight(entry.title)
            row.detail.text = highlight(entry.excerpt(query))
            return row
        }
    }

    private fun highlight(value: String): CharSequence {
        val text = SpannableString(value)
        val color = owner.ideColor(R.color.primary)
        for (word in words) {
            if (word.isEmpty()) continue
            var pos = value.indexOf(word, ignoreCase = true)
            while (pos >= 0) {
                val end = pos + word.length
                text.setSpan(ForegroundColorSpan(color), pos, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(StyleSpan(Typeface.BOLD), pos, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                pos = value.indexOf(word, end, ignoreCase = true)
            }
        }
        return text
    }

    private inner class Row : LinearLayout(owner) {
        val guide = owner.label("", 12, R.color.primary, true).apply { pad(0, 3) }
        val heading = owner.label("", 15, bold = true)
        val detail = owner.label("", 13, R.color.subtle).apply {
            maxLines = 3
            setPaddingRelative(0, owner.dp(5), 0, 0)
        }
        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            pad(12, 12)
            place(guide)
            place(heading)
            place(detail)
        }
    }
}
