package com.nekolaska.ide

import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.nekolaska.layout.LayoutSpec.Property
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.*

/** Switching tools replaces only the lower panel. Collapsing it keeps its
 * view hierarchy, list position and in-progress field text intact. */
internal class LayoutPanels(
    private val screen: EditorActivity, private val draft: LayoutDraft, private val values: LayoutValues,
    private val select: (Int) -> Unit, private val advanced: () -> Unit,
    private val input: (Property, String) -> Unit, private val bindings: LayoutBindings,
    private val locate: (String) -> Unit,
    private val hideKeyboard: () -> Unit
) {
    enum class Tab(val title: String) { TREE("控件树"), FIELDS("属性"), RESOURCES("资源") }

    private val body = screen.stack().apply { setBackgroundColor(screen.ideColor(R.color.paper)) }
    private val issue = screen.label("", 13, R.color.error_ink).apply {
        pad(16, 6)
        maxLines = 2
        visibility = View.GONE
    }
    private val tabs = linkedMapOf<Tab, TextView>()
    private val indicators = mutableMapOf<Tab, View>()
    private val collapse = screen.iconButton(R.drawable.ic_chevron, "收起面板") { expand(!draft.expanded) }
    private var loader: Job? = null
    private var panelVersion = 0L
    private var inline: LayoutInlineFields? = null

    fun attach(parent: LinearLayout) {
        parent.place(screen.stack(horizontal = true).apply {
            setBackgroundColor(screen.ideColor(R.color.paper))
            for (tab in Tab.values()) {
                val button = screen.label(tab.title, 15, bold = true).apply {
                    gravity = Gravity.CENTER
                    minimumHeight = screen.dp(48)
                    ripple()
                    setOnClickListener {
                        if (tab == draft.tab) expand(!draft.expanded) else switch(tab)
                    }
                }
                tabs[tab] = button
                place(screen.stack().apply {
                    place(button)
                    place(View(screen).also {
                        it.background = screen.shape(R.color.primary, 2)
                        indicators[tab] = it
                    }, screen.dp(48), screen.dp(3))
                    gravity = Gravity.CENTER_HORIZONTAL
                }, 0, WRAP, 1f)
            }
            place(collapse, screen.dp(48), screen.dp(48))
        })
        parent.place(issue)
        parent.place(body, FILL, 0, 1.1f)
        render()
    }

    fun expand(open: Boolean) {
        draft.expanded = open
        if (!open) hideKeyboard()
        body.visibility = if (open) View.VISIBLE else View.GONE
        collapse.rotation = if (open) 0f else 180f
        collapse.contentDescription = if (open) "收起面板" else "展开面板"
        collapse.tooltipText = collapse.contentDescription
        tabs.forEach { (tab, button) ->
            button.isSelected = open && tab == draft.tab
            button.setTextColor(screen.ideColor(if (button.isSelected) R.color.primary else R.color.subtle))
            indicators.getValue(tab).visibility = if (button.isSelected) View.VISIBLE else View.INVISIBLE
        }
    }

    fun close() {
        panelVersion++
        loader?.cancel()
        loader = null
    }

    fun error(key: Property?, message: String?) {
        inline?.error(key, message)
        issue.text = if (key == null) message else "${LayoutFields.name(key)}\n$message"
        issue.visibility = if (message == null || key != null && inline != null) View.GONE else View.VISIBLE
        if (message != null) expand(true)
    }

    fun fields() {
        draft.resourceField = null
        draft.scroll = 0
        draft.query = ""
        error(null, null)
        switch(Tab.FIELDS)
    }

    private fun switch(tab: Tab) {
        hideKeyboard()
        draft.tab = tab
        draft.expanded = true
        render()
    }

    private fun render() {
        close()
        inline = null
        body.removeAllViews()
        expand(draft.expanded)
        when (draft.tab) {
            Tab.FIELDS -> properties()
            Tab.TREE -> tree()
            Tab.RESOURCES -> resources()
        }
    }

    private fun properties() {
        val node = draft.session.selected
        val fields = LayoutInlineFields(screen, draft, input) { key ->
            draft.resourceField = key
            draft.query = ""
            switch(Tab.RESOURCES)
        }
        inline = fields
        val scroll = ScrollView(screen)
        scroll.addView(screen.stack().apply {
            place(screen.stack(horizontal = true).apply {
                pad(16, 4)
                place(screen.label(LayoutFields.displayType(node).take(1), 18, R.color.primary, true).apply {
                    gravity = Gravity.CENTER
                    background = screen.shape(R.color.muted, 8).apply {
                        setStroke(screen.dp(1), screen.ideColor(R.color.line))
                    }
                }, screen.dp(36), screen.dp(36))
                place(screen.stack().apply {
                    pad(10, 0)
                    place(screen.label(LayoutFields.displayType(node), 16, bold = true).apply {
                        tooltipText = LayoutFields.javaType(node)
                    })
                    place(screen.label(node.id?.let { "#$it" } ?: "第 ${node.line} 行", 13, R.color.subtle).oneLine())
                }, 0, WRAP, 1f)
                place(screen.iconButton(R.drawable.ic_more, "全部属性与结构操作", click = advanced),
                    screen.dp(48), screen.dp(48))
            })
            place(View(screen).apply { setBackgroundColor(screen.ideColor(R.color.line)) }, FILL, 1)
            val nodes = draft.session.model.nodes
            val wrapper = nodes.getOrNull(node.parentIndex)?.takeIf { it.widget?.textField() == true }
            if (wrapper != null) {
                place(screen.textAction("编辑外框、提示与计数") { select(wrapper.start) })
            } else if (node.widget?.textField() == true) {
                val input = nodes.single { it.parentIndex == node.index }
                place(screen.textAction("编辑输入框  ${LayoutFields.title(input)}") { select(input.start) })
            }
            if (node.widget != null) {
                val events = node.members.count { it.event }
                val label = if (events == 0) "Java 属性与事件" else "Java 属性与事件（已绑定 $events 个）"
                place(screen.textAction(label) {
                    if (bindings.available()) {
                        hideKeyboard()
                        memberList()
                    }
                })
            }
            place(fields.content().apply { pad(16, 0) })
            place(screen.textAction("全部属性与结构操作", advanced))
        })
        body.place(scroll, FILL, FILL)
        val y = draft.scroll
        scroll.post { scroll.scrollTo(0, y) }
        scroll.setOnScrollChangeListener { _, _, top, _, _ -> if (inline === fields) draft.scroll = top }
    }

    private data class Row(val key: String, val detail: String, val depth: Int = 0,
                           val active: Boolean = false, val line: String = "")

    private fun memberList() {
        val session = draft.session
        close()
        inline = null
        body.removeAllViews()
        body.place(screen.stack(true).apply {
            place(screen.iconButton(R.drawable.ic_back, "返回属性") { switch(Tab.FIELDS) },
                screen.dp(48), screen.dp(48))
            place(screen.label("Java 属性与事件", 15, bold = true), 0, WRAP, 1f)
        })
        loader = screen.lifecycleScope.launch {
            val items = bindings.items(session)
            if (!isActive || draft.session !== session) return@launch
            if (items.isEmpty()) {
                body.place(screen.label(if (draft.syncUi) "没有可用的扩展成员" else
                    "当前控件没有已声明的扩展成员。新增 Java 属性和事件需要同步页面。", 14, R.color.subtle)
                    .apply { pad(16, 8) })
                return@launch
            }
            val rows = items.map {
                Row(it.name, it.detail, active = it.existing != null,
                    line = it.existing?.let { saved -> "L${saved.line}" } ?: "添加")
            }
            results(rows, "搜索成员，长按已绑定项定位源码", 0,
                pick = { bindings.choose(session, items[it]) },
                hold = { bindings.locate(session, items[it]) })
        }
    }

    private fun tree() {
        val session = draft.session
        val rows = session.model.nodes.map { node ->
            val caption = node.values["text"] ?: node.values["hint"] ?: node.values["src"]
            val detail = listOfNotNull(
                node.widget?.name ?: if (draft.syncUi) LayoutFields.javaType(node).substringAfterLast('.') else null,
                caption?.take(80)).joinToString("\n")
            Row(LayoutFields.title(node), detail, node.depth, node === session.selected, "L${node.line}")
        }
        results(rows, "搜索控件、ID 或文字", session.selected.index,
            pick = { select(session.model.nodes[it].start) })
    }

    private fun resources() {
        val session = draft.session
        val node = session.selected
        val supported = node.properties.filter { it.resourceType() != null }
        val field = draft.resourceField?.takeIf { it in supported }
            ?: supported.firstOrNull { node.values[it.name]?.startsWith('@') == true }
            ?: supported.firstOrNull { it == Property.text || it == Property.src }
            ?: supported.firstOrNull()
        if (field == null || draft.session.model.catalog?.references().isNullOrEmpty()) {
            body.place(screen.label("请在 res/values 中添加适用于此控件的资源。", 14, R.color.subtle)
                .apply { pad(16, 16) })
            return
        }
        draft.resourceField = field
        body.place(screen.filterStrip(supported, field, LayoutFields::name) { key ->
            draft.resourceField = key
            draft.query = ""
            switch(Tab.RESOURCES)
        })
        loader = screen.lifecycleScope.launch {
            val rows = withContext(Dispatchers.Default) {
                values.choices(node, field).map { ref ->
                    ensureActive()
                    val detail = try { values.explain(node, field, ref).orEmpty().take(180) }
                    catch (e: IllegalArgumentException) { e.summary() }
                    Row(ref, detail,
                        active = node.values[field.name] == ref)
                }
            }
            if (!isActive || draft.resourceField != field) return@launch
            if (draft.session !== session) return@launch render()
            if (rows.isEmpty()) {
                body.place(screen.label("没有适用于此属性的资源", 14, R.color.subtle).apply { pad(16, 14) })
                return@launch
            }
            results(rows, "点按引用，长按定位定义", rows.indexOfFirst { it.active }.coerceAtLeast(0),
                pick = {
                    val value = rows[it].key
                    draft.pending[field] = value
                    switch(Tab.FIELDS)
                    input(field, value)
                }, hold = { locate(rows[it].key) })
        }
    }

    private fun results(rows: List<Row>, hint: String, selected: Int, pick: (Int) -> Unit,
                        hold: ((Int) -> Unit)? = null) {
        val version = panelVersion
        val session = draft.session
        fun current(): Boolean {
            if (version != panelVersion) return false
            if (draft.session === session) return true
            // A pending inline edit may have finished after this tab opened.
            render()
            return false
        }
        val isResource = draft.tab == Tab.RESOURCES
        val source = rows.withIndex().toList()
        val adapter = PanelRows<IndexedValue<Row>, ResultRow>(screen,
            same = { a, b -> a.index == b.index },
            create = { ResultRow(screen) },
            bind = { this.bind(it.value) },
            hold = hold?.let { action -> { item -> if (current()) action(item.index) } }
        ) { item, _ -> if (current()) pick(item.index) }
        val empty = screen.label("没有匹配项", 14, R.color.subtle).apply {
            visibility = View.GONE
            pad(IdeSpace.PAGE, IdeSpace.ROW)
        }
        fun filter(term: String) {
            if (!current()) return
            if (isResource) draft.query = term
            val matches = if (term.isEmpty()) source else source.filter { (_, row) ->
                row.key.contains(term, true) || row.detail.contains(term, true) || row.line.contains(term, true)
            }
            adapter.show(matches, if (term.isEmpty()) selected else 0) {
                if (current()) empty.visibility = if (matches.isEmpty()) View.VISIBLE else View.GONE
            }
        }
        val initial = if (isResource) draft.query else ""
        body.place(screen.inlineInput(hint).apply {
            setText(initial)
            doAfterTextChanged { filter(it.toString()) }
        })
        body.place(empty)
        body.place(adapter.list, FILL, 0, 1f)
        filter(initial)
    }

    private class ResultRow(c: EditorActivity) : LinearLayout(c) {
        private val title = c.label("", 15, bold = true).oneLine()
        private val line = c.label("", 13, R.color.subtle).oneLine()
        private val detail = c.label("", 13, R.color.subtle).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = c.dp(48)
            place(c.stack().apply {
                place(title)
                place(detail)
            }, 0, WRAP, 1f)
            place(line, WRAP)
        }

        fun bind(item: Row) {
            setPaddingRelative(context.dp(IdeSpace.PAGE + IdeSpace.ROW * item.depth.coerceAtMost(8)),
                context.dp(IdeSpace.SMALL), context.dp(IdeSpace.PAGE), context.dp(IdeSpace.SMALL))
            if (item.active) surfaceRipple(fill = context.ideColor(R.color.muted)) else surfaceRipple()
            title.text = (if (item.active) "✓ " else "") + item.key
            title.setTextColor(context.ideColor(if (item.active) R.color.primary else R.color.ink))
            detail.text = item.detail
            detail.visibility = if (item.detail.isEmpty()) GONE else VISIBLE
            line.text = item.line
        }
    }
}
