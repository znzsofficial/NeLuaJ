package com.nekolaska.ide

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.nekolaska.config.ProjectBitmap
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.layout.ImageAsset
import kotlinx.coroutines.*
import github.znzsofficial.neluaj.R
import java.io.File
import java.time.Instant
import java.time.ZoneId

internal class ProjectsAdapter(private val scope: CoroutineScope,
                               private val ready: () -> Boolean,
                               private val open: (File) -> Unit,
                               private val more: (View, ProjectWorkspace.Row) -> Unit) :
    ListAdapter<ProjectsAdapter.Card, ProjectsAdapter.Tile>(Diff) {
    data class Card(val item: ProjectShelf.Item, val status: String, val assetRevision: Long)

    private object Diff : DiffUtil.ItemCallback<Card>() {
        override fun areItemsTheSame(oldItem: Card, newItem: Card) =
            oldItem.item.project.root == newItem.item.project.root
        override fun areContentsTheSame(oldItem: Card, newItem: Card) = oldItem == newItem
    }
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
    fun show(next: List<ProjectShelf.Item>, times: Map<File, Long>, committed: () -> Unit) {
        val now = System.currentTimeMillis()
        submitList(next.map { item ->
            val project = item.project
            val status = when {
                item.resume -> "继续编辑"
                project.error != null -> "待修复"
                project.kind == ProjectWorkspace.Kind.LEGACY -> "迁移"
                project.kind == ProjectWorkspace.Kind.BOTH -> "双配置"
                else -> lastOpened(times[project.root], now)
            }
            // Both assets can change on disk while their paths stay the same.
            Card(item, status, if (item.resume || project.icon != null) generation else 0L)
        }) { committed() }
    }

    private fun lastOpened(value: Long?, now: Long): String {
        val time = value?.takeIf { it in 1..now } ?: return ""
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
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Tile(parent.context)
    override fun onBindViewHolder(holder: Tile, position: Int) = holder.bind(getItem(position))
    override fun onViewRecycled(holder: Tile) = holder.recycle()

    inner class Tile(c: android.content.Context) : RecyclerView.ViewHolder(MaterialCardView(c)) {
        private val context = c
        private var request: Job? = null
        private val image = ImageView(c).apply { clipToOutline = true }
        private val name = c.label("", IdeSize.BODY_LARGE, bold = true).apply { ellipsize = TextUtils.TruncateAt.END }
        private val detail = c.label("", IdeSize.CAPTION, R.color.subtle).oneLine()
        private val resume = c.label("", IdeSize.CAPTION, R.color.primary, true).oneLine().apply {
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        private var locationRequest: Job? = null
        private val status = c.label("", IdeSize.CAPTION, R.color.primary).oneLine()
        private var bound: ProjectShelf.Item? = null
        private val options = c.iconButton(R.drawable.ic_project_options, "工程选项", R.color.subtle) {
            showOptions()
        }

        private fun current(): ProjectWorkspace.Row? {
            if (!ready()) return null
            return currentList.getOrNull(bindingAdapterPosition)?.item?.project
                ?.takeIf { it.root == bound?.project?.root }
        }

        private fun showOptions() {
            current()?.let { more(options, it) }
        }

        init {
            val column = c.stack().apply {
                setPaddingRelative(c.dp(IdeSpace.ROW), 0, 0, 0)
                place(name)
                place(detail.apply { setPadding(0, c.dp(IdeSpace.TIGHT), 0, 0) })
                place(c.stack(true).apply {
                    setPadding(0, c.dp(IdeSpace.TIGHT), 0, 0)
                    place(status, WRAP)
                    place(resume.apply { setPaddingRelative(c.dp(IdeSpace.SMALL), 0, 0, 0) }, 0, WRAP, 1f)
                })
            }
            val row = c.stack(true).apply {
                minimumHeight = c.dp(76)
                setPaddingRelative(c.dp(IdeSpace.ROW), c.dp(IdeSpace.SMALL), 0, c.dp(IdeSpace.SMALL))
                place(image, c.dp(40), c.dp(40))
                place(column, 0, WRAP, 1f)
                place(options, c.dp(IdeSize.TARGET), c.dp(IdeSize.TARGET))
            }
            (itemView as MaterialCardView).apply {
                layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
                radius = c.dp(IdeSize.CARD).toFloat()
                cardElevation = 0f
                clipToOutline = true
                setCardBackgroundColor(c.ideColor(R.color.paper))
                rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(c.ideColor(R.color.ink), 0x1c))
                strokeWidth = c.dp(2)
                setStrokeColor(ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(c.ideColor(R.color.primary), Color.TRANSPARENT)
                ))
                isFocusable = true
                addView(row, FILL, WRAP)
                setOnClickListener { current()?.let { open(it.root) } }
                setOnLongClickListener { showOptions(); true }
            }
        }

        fun recycle() {
            bound = null
            request?.cancel()
            locationRequest?.cancel()
            image.setImageDrawable(null)
        }

        fun bind(card: Card) {
            recycle()
            val item = card.item
            bound = item
            val project = item.project
            options.contentDescription = "${project.root.name} 的工程选项"
            options.tooltipText = options.contentDescription
            val (glyph, tint) = when (project.root.name.hashCode() and 3) {
                0 -> R.drawable.ic_project_layers to R.color.primary
                1 -> R.drawable.ic_box to R.color.primary_teal
                2 -> R.drawable.ic_editor_code to R.color.primary_violet
                else -> R.drawable.ic_project_pen to R.color.code_string
            }
            val ink = context.ideColor(tint)
            image.background = context.shape(R.color.muted, IdeSize.FIELD).apply {
                setColor(ColorUtils.blendARGB(context.ideColor(R.color.paper), ink, .14f))
            }
            image.imageTintList = ColorStateList.valueOf(ink)
            image.pad(IdeSpace.SMALL, IdeSpace.SMALL)
            image.setImageResource(glyph)
            val expected = card.assetRevision
            project.icon?.let { path ->
                request = scope.launch {
                    val bitmap = icon(path, expected) ?: return@launch
                    if (bound !== item || generation != expected) return@launch
                    image.imageTintList = null
                    image.pad(0, 0)
                    image.setImageBitmap(bitmap)
                }
            }
            name.maxLines = 1
            name.text = item.name
            detail.text = listOfNotNull(item.alternate, project.detail).joinToString(" · ")
            resume.visibility = View.GONE
            if (item.resume) {
                resume.text = ""
                locationRequest = scope.launch {
                    val location = withContext(decoder) {
                        try { ProjectShelf.resumeLocation(context.filesDir.canonicalFile.resolve("documents"), project.root) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                    }
                    if (bound === item && generation == expected && location != null) {
                        resume.text = location
                        resume.visibility = View.VISIBLE
                    }
                }
            }
            status.text = card.status
            status.visibility = if (card.status.isEmpty()) View.GONE else View.VISIBLE
            val badge = item.resume || project.error != null || project.kind == ProjectWorkspace.Kind.LEGACY ||
                project.kind == ProjectWorkspace.Kind.BOTH
            val color = context.ideColor(when {
                project.error != null -> R.color.error_ink
                badge -> R.color.primary
                else -> R.color.subtle
            })
            status.setTextColor(color)
            status.background = if (!badge) null else context.shape(R.color.muted, IdeSize.SMALL).apply {
                setColor(ColorUtils.blendARGB(context.ideColor(R.color.paper), color, .1f))
            }
            if (badge) status.pad(IdeSpace.SMALL, IdeSpace.TIGHT) else status.pad(0, 0)
        }
    }
}
