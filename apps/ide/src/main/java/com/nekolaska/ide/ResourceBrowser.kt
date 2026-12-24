package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.ide.ResourceIndex.Item
import com.nekolaska.ide.ResourceIndex.Kind
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun EditorActivity.manageResources() = manageResources(null)

internal fun EditorActivity.manageResources(initial: Kind?) {
    val before = revision
    val input = buffer()
    val config = Configuration(resources.configuration)
    operation("工程资源") {
        val overlays = session.snapshot(input).await()
        var imageError: String? = null
        val paths = try {
            session.images { list() }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            imageError = e.summary()
            emptyList()
        }
        val index = withContext(Dispatchers.IO) {
            ResourceIndex(root, overlays, config.locales[0]?.toLanguageTag().orEmpty(),
                config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES, paths)
        }
        if (!current(before)) return@operation
        ResourceBrowser(this, index, initial).show(imageError) { item ->
            if (current(before)) when (item.kind) {
                Kind.IMAGE -> images.open(item.key)
                else -> operation("定位资源") {
                    val target = withContext(Dispatchers.IO) { index.target(item) }
                    if (target == null) note("资源表已变化，请重新打开工程资源")
                    else pane.post { if (current(before)) resourceNavigation.go(target) }
                }
            }
        }
    }
}

/** Both the project drawer and the editor command use this browser. Selecting a
 * reference edits its default definition. Qualified files have their own rows. */
private class ResourceBrowser(
    private val screen: EditorActivity, private val index: ResourceIndex, private var kind: Kind?
) {
    private val builder = MaterialAlertDialogBuilder(screen)
    private val c = builder.context
    private val list = ListView(c)
    private val query = TextInputEditText(c)
    private val summary = c.label("", 13, R.color.subtle)
    private val count = c.label("", 13, R.color.primary, true)
    private var rows = index.items
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
            (recycled as? ResourceRow ?: ResourceRow(c)).apply { bind(getItem(position)) }
    }

    fun show(imageError: String?, open: (Item) -> Unit) {
        val content = c.stack().apply {
            isFocusableInTouchMode = true
            query.apply {
                textSize = 15f
                setSingleLine()
                minimumHeight = c.dp(48)
                doAfterTextChanged { refresh() }
            }
            place(TextInputLayout(c).apply {
                pad(16, 8)
                hint = "搜索引用、值或路径"
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
                setStartIconDrawable(R.drawable.ic_search)
                addView(query, FILL, WRAP)
            })
            val counts = index.items.groupingBy { it.kind }.eachCount()
            val categories = listOf(null) + Kind.values().filter { it in counts || it == Kind.IMAGE }
            place(c.filterStrip(categories, kind?.takeIf { it in categories }, { it?.label ?: "全部" }) {
                kind = it
                refresh()
            })
            val warnings = listOfNotNull(index.issue, imageError)
            if (warnings.isNotEmpty()) place(c.label(warnings.joinToString("\n"), 13, R.color.error_ink).apply {
                maxLines = 3
                pad(18, 4)
            })
            place(c.stack(horizontal = true).apply {
                pad(16, 8)
                place(summary, 0, WRAP, 1f)
                place(count, WRAP)
            })
            list.adapter = adapter
            list.divider = null
            place(list, FILL, WRAP)
        }
        refresh()
        val dialog = builder.setTitle("工程资源").setView(content)
            .setPositiveButton("导入图片") { _, _ -> screen.images.importImage() }
            .setNegativeButton("关闭", null).create()
        list.setOnItemClickListener { _, _, i, _ ->
            val item = rows[i]
            dialog.dismiss()
            open(item)
        }
        dialog.show()
    }

    private fun refresh() {
        rows = index.search(query.text.toString(), kind)
        count.text = if (rows.isEmpty()) "" else "${rows.size} 项"
        summary.text = when {
            rows.isNotEmpty() -> when (kind) {
                Kind.IMAGE -> "点按预览图片"
                Kind.TABLE -> "点按编辑资源表"
                null -> "点按查看源码或预览图片"
                else -> "点按编辑默认定义"
            }
            !query.text.isNullOrBlank() -> "没有匹配项，请更换关键词或分类"
            kind == Kind.IMAGE -> "请导入 PNG、JPEG 或 WebP 图片"
            else -> "在 res/values 下创建 strings.json 或 strings.chat.json 等资源分片。相同配置中的资源名不能重复。"
        }
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }
}

private class ResourceRow(c: Context) : LinearLayout(c) {
    private var key = ""
    private val badge = c.label("", 13, R.color.primary, true).apply { gravity = Gravity.CENTER }
    private val name = c.label("", 15, bold = true).oneLine()
    private val detail = c.label("", 13, R.color.subtle).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val copy = c.iconButton(R.drawable.ic_resource_copy, "复制", R.color.subtle) {
        val clipboard = c.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) c.note("无法访问剪贴板")
        else {
            clipboard.setPrimaryClip(ClipData.newPlainText("资源", key))
            if (Build.VERSION.SDK_INT < 33) c.note("已复制 $key")
        }
    }
    init {
        gravity = Gravity.CENTER_VERTICAL
        pad(12, 6)
        place(badge, c.dp(36), c.dp(36))
        place(c.stack().apply {
            pad(10, 4)
            place(name)
            place(detail)
        }, 0, WRAP, 1f)
        copy.isFocusable = false
        place(copy, c.dp(48), c.dp(48))
    }

    fun bind(item: Item) {
        key = item.key
        name.text = item.title
        name.ellipsize = if (item.kind == Kind.TABLE || item.kind == Kind.IMAGE)
            android.text.TextUtils.TruncateAt.MIDDLE else android.text.TextUtils.TruncateAt.END
        detail.text = item.detail.take(240).dropLastWhile { it.isHighSurrogate() }
        badge.text = when {
            item.color != null -> ""
            item.kind == Kind.IMAGE -> key.substringAfterLast('.').uppercase()
            else -> item.kind.mark
        }
        badge.textSize = if (item.kind == Kind.IMAGE) 10f else 13f
        badge.background = context.shape(R.color.muted, 10).apply {
            item.color?.let {
                setColor(Color.parseColor(it))
                setStroke(context.dp(1), context.ideColor(R.color.line))
            }
        }
        copy.contentDescription = "复制 " + item.key
        copy.tooltipText = copy.contentDescription
    }
}
