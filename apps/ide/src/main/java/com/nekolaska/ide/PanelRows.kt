package com.nekolaska.ide

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/** Keep the previous results visible but inert until the latest query commits. */
internal class PanelRows<T : Any, V : View>(
    context: Context,
    same: (T, T) -> Boolean,
    private val create: () -> V,
    private val bind: V.(T) -> Unit,
    private val hold: ((T) -> Unit)? = null,
    private val pick: (T, Int) -> Unit
) : ListAdapter<T, PanelRows.Holder<V>>(object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T, newItem: T) = same(oldItem, newItem)
    override fun areContentsTheSame(oldItem: T, newItem: T) = oldItem == newItem
}) {
    private val layout = LinearLayoutManager(context)
    val list = RecyclerView(context).apply {
        layoutManager = this@PanelRows.layout
        itemAnimator = null
        adapter = this@PanelRows
    }
    private var accepting = false
    private var submitting = false

    fun invalidateResults() {
        accepting = false
        // Supersede an in-flight diff even during the debounce before the next submit.
        if (submitting) submitList(currentList)
        submitting = false
    }

    fun show(items: List<T>, first: Int = 0, offset: Int = 0, done: () -> Unit = {}) {
        accepting = false
        submitting = true
        submitList(items) {
            submitting = false
            accepting = true
            if (first in items.indices) layout.scrollToPositionWithOffset(first, offset)
            done()
        }
    }

    fun anchor(): Pair<Int, Int> {
        val first = layout.findFirstVisibleItemPosition().coerceAtLeast(0)
        return first to (layout.findViewByPosition(first)?.top ?: 0)
    }

    class Holder<V : View>(val row: V) : RecyclerView.ViewHolder(row)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(create().apply {
        layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
        isFocusable = true
    })

    override fun onBindViewHolder(holder: Holder<V>, position: Int) {
        val item = getItem(position)
        holder.row.cancelPendingInputEvents()
        bind(holder.row, item)
        fun activate(longPress: Boolean) {
            val index = holder.bindingAdapterPosition
            if (!accepting || !holder.row.isShown) return
            val current = currentList.getOrNull(index) ?: return
            if (current != item) return
            if (longPress) hold?.invoke(current) else pick(current, index)
        }
        holder.row.setOnClickListener { activate(false) }
        if (hold != null) holder.row.setOnLongClickListener { activate(true); true }
    }
}
