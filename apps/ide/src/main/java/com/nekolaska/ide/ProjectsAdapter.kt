package com.nekolaska.ide

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.ColorUtils
import com.nekolaska.config.ProjectBitmap
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.layout.ImageAsset
import kotlinx.coroutines.*
import github.znzsofficial.neluaj.R
import java.io.File
import java.time.Instant
import java.time.ZoneId

internal class ProjectsAdapter(private val scope: CoroutineScope,
                               private val more: (ProjectWorkspace.Row) -> Unit) : BaseAdapter() {
    private val decoder = Dispatchers.IO.limitedParallelism(1)
    private var generation = 0L
    private val icons = LinkedHashMap<String, Bitmap>()
    fun invalidateIcons() {
        generation++
        icons.clear()
    }

    /** At most 24 sampled icons (1.5 MiB). Retry broken assets on the next scan. */
    private suspend fun icon(path: String, expected: Long): Bitmap? {
        icons[path]?.let { return it }
        val bitmap = withContext(decoder) {
            try {
                val data = FileMutationEngine.inspect(path, null, ImageAsset.MAX_BYTES, false).bytes
                    ?: return@withContext null
                val decoded = ProjectBitmap.decode(data, 128 * 128)
                decoded.bitmap.takeIf { decoded.canBeIcon() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        } ?: return null
        if (expected != generation) return null
        if (icons.size >= 24) icons.remove(icons.keys.first())
        icons[path] = bitmap
        return bitmap
    }
    private var items = emptyList<ProjectShelf.Item>()
    private var openedAt = emptyMap<File, Long>()
    fun show(next: List<ProjectShelf.Item>, times: Map<File, Long>) {
        items = next
        openedAt = times
        notifyDataSetChanged()
    }

    private fun lastOpened(root: File): String {
        val now = System.currentTimeMillis()
        val time = openedAt[root]?.takeIf { it in 1..now } ?: return ""
        if (now - time < 60_000L) return "刚刚"
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val opened = Instant.ofEpochMilli(time).atZone(zone)
        val date = opened.toLocalDate()
        return when {
            date == today -> "%02d:%02d".format(opened.hour, opened.minute)
            date == today.minusDays(1) -> "昨天"
            date.year != today.year -> "${date.year} 年"
            else -> "${date.monthValue}/${date.dayOfMonth}"
        }
    }
    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
        return (recycled as? Tile ?: Tile(parent.context)).apply {
            bind(getItem(position), position == 0, position == items.lastIndex)
        }
    }

    private inner class Tile(c: android.content.Context) : FrameLayout(c) {
        private var request: Job? = null
        private val image = ImageView(c).apply { clipToOutline = true }
        private val name = c.label("", 15, bold = true).apply { ellipsize = TextUtils.TruncateAt.END }
        private val alternate = c.label("", 13, R.color.subtle).oneLine()
        private val detail = c.label("", 12, R.color.subtle).oneLine()
        private val resume = c.label("", 12, R.color.primary, true).oneLine()
        private var locationRequest: Job? = null
        private val status = c.label("", 12, R.color.primary).oneLine()
        private val divider = View(c).apply { setBackgroundColor(c.ideColor(R.color.line)) }
        private var bound: ProjectShelf.Item? = null
        private val options = c.iconButton(R.drawable.ic_project_options, "工程选项", R.color.subtle) {
            bound?.project?.let(more)
        }.apply { isFocusable = false }

        init {
            val column = c.stack().apply {
                pad(12, 0)
                place(name)
                place(alternate)
                place(detail.apply { setPadding(0, c.dp(3), 0, 0) })
                place(resume.apply { setPadding(0, c.dp(3), 0, 0) })
            }
            addView(c.stack(true).apply {
                minimumHeight = c.dp(77)
                setPadding(c.dp(13), c.dp(10), 0, c.dp(10))
                place(image, c.dp(43), c.dp(43))
                place(column, 0, WRAP, 1f)
                place(status, WRAP)
                place(options, c.dp(48), c.dp(48))
            })
            addView(divider, LayoutParams(FILL, c.dp(1), Gravity.BOTTOM).apply {
                marginStart = c.dp(68)
                marginEnd = c.dp(16)
            })
        }

        fun bind(item: ProjectShelf.Item, first: Boolean, last: Boolean) {
            if (bound === item) return
            bound = item
            val project = item.project
            options.contentDescription = "${project.root.name} 的工程选项"
            val top = if (first) context.dp(18).toFloat() else 0f
            val bottom = if (last) context.dp(18).toFloat() else 0f
            background = context.shape(R.color.paper).apply {
                cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            }
            divider.visibility = if (last) GONE else VISIBLE
            request?.cancel()
            val (glyph, tint) = when (project.root.name.hashCode() and 3) {
                0 -> R.drawable.ic_project_layers to R.color.primary
                1 -> R.drawable.ic_box to R.color.primary_teal
                2 -> R.drawable.ic_editor_code to R.color.primary_violet
                else -> R.drawable.ic_project_pen to R.color.code_string
            }
            val ink = context.ideColor(tint)
            image.background = context.shape(R.color.muted, 13).apply {
                setColor(ColorUtils.blendARGB(context.ideColor(R.color.paper), ink, .14f))
            }
            image.imageTintList = ColorStateList.valueOf(ink)
            image.pad(9, 9)
            image.setImageResource(glyph)
            val expected = generation
            project.icon?.let { path ->
                request = scope.launch {
                    val bitmap = icon(path, expected) ?: return@launch
                    if (bound !== item || generation != expected) return@launch
                    image.imageTintList = null
                    image.pad(0, 0)
                    image.setImageBitmap(bitmap)
                }
            }
            name.maxLines = if (item.sameTitle) 3 else 1
            name.text = item.name
            alternate.text = item.alternate
            alternate.visibility = if (item.alternate == null) GONE else VISIBLE
            detail.text = project.detail
            locationRequest?.cancel()
            resume.visibility = if (item.resume) VISIBLE else GONE
            if (item.resume) {
                resume.text = ""
                resume.visibility = GONE
                locationRequest = scope.launch {
                    val location = withContext(decoder) {
                        try { ProjectShelf.resumeLocation(context.filesDir.canonicalFile.resolve("documents"), project.root) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                    }
                    if (bound === item && location != null) {
                        resume.text = location
                        resume.visibility = VISIBLE
                    }
                }
            }
            status.text = when {
                item.resume -> "继续编辑"
                project.error != null -> "待修复"
                project.kind == ProjectWorkspace.Kind.LEGACY -> "迁移"
                project.kind == ProjectWorkspace.Kind.BOTH -> "双配置"
                else -> lastOpened(project.root)
            }
            val badge = item.resume || project.error != null || project.kind == ProjectWorkspace.Kind.LEGACY ||
                project.kind == ProjectWorkspace.Kind.BOTH
            val color = context.ideColor(when {
                project.error != null -> R.color.error_ink
                badge -> R.color.primary
                else -> R.color.subtle
            })
            status.setTextColor(color)
            status.background = if (!badge) null else context.shape(R.color.muted, 10).apply {
                setColor(ColorUtils.blendARGB(context.ideColor(R.color.paper), color, .1f))
            }
            if (badge) status.pad(8, 4) else status.pad(0, 0)
        }
    }
}
