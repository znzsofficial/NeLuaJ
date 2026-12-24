package com.nekolaska.ide

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import github.znzsofficial.neluaj.R

internal fun BottomSheetDialog.showChoices(title: String, list: View) {
    val c = context
    val content = c.stack().apply {
        pad(IdeSpace.SMALL, IdeSpace.SMALL)
        place(c.stack(true).apply {
            place(c.label(title, IdeSize.TITLE, bold = true).apply {
                pad(IdeSpace.ROW, IdeSpace.SMALL)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                tooltipText = title
            }, 0, WRAP, 1f)
            place(c.iconButton(R.drawable.ic_editor_close, "关闭面板") { dismiss() },
                c.dp(IdeSize.TARGET), c.dp(IdeSize.TARGET))
        })
        place(list)
    }
    setContentView(content)
    fitKeyboard()
    behavior.skipCollapsed = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED
    show()
}

/** Dismiss before invoking the original index so a choice can open another sheet or form. */
internal fun Context.showChoiceSheet(title: String, choices: List<String>, onChoose: (Int) -> Unit) {
    if (choices.isEmpty()) return
    val sheet = BottomSheetDialog(this)
    val rows = choices.toList()
    class Row(val label: TextView) : RecyclerView.ViewHolder(label) {
        init {
            label.setOnClickListener {
                val index = bindingAdapterPosition
                if (!sheet.isShowing || index == RecyclerView.NO_POSITION) return@setOnClickListener
                sheet.dismiss()
                onChoose(index)
            }
        }
    }
    val list = RecyclerView(sheet.context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = object : RecyclerView.Adapter<Row>() {
            override fun getItemCount() = rows.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                Row(parent.context.label("", IdeSize.BODY_LARGE).apply {
                    layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
                    minimumHeight = context.dp(IdeSize.TARGET)
                    gravity = Gravity.CENTER_VERTICAL
                    pad(IdeSpace.ROW, IdeSpace.SMALL)
                    surfaceRipple()
                })

            override fun onBindViewHolder(holder: Row, position: Int) {
                holder.label.text = rows[position]
            }
        }
    }
    sheet.showChoices(title, list)
}
