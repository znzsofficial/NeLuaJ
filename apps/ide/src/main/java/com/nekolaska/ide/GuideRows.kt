package com.nekolaska.ide

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import github.znzsofficial.neluaj.R

/** Only visible blocks are materialized. Wide examples and tables scroll inside their row. */
internal class GuideRows(
    private val book: HelpBook,
    private val chapter: HelpBook.Chapter,
    private val navigate: (String) -> Unit,
    private val copy: (String) -> Unit,
    private val contract: () -> Unit
) : RecyclerView.Adapter<GuideRows.Holder>() {
    class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    override fun getItemCount() = chapter.blocks.size + 2

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(parent.context.stack().apply {
        layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
        pad(0, IdeSpace.TIGHT)
    })

    override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.row) {
        removeAllViews()
        when (position) {
            0 -> place(context.label(chapter.title, IdeSize.HEADING, bold = true).apply {
                pad(0, IdeSpace.SMALL)
                setTextIsSelectable(true)
            })
            itemCount - 1 -> {
                if (chapter.guide == Guide.API && chapter.anchor.isNotEmpty())
                    place(context.textAction("复制此接口的 JSON", contract), WRAP)
                val index = book.chapters.indexOf(chapter)
                for (step in listOf(-1, 1)) {
                    val target = book.chapters.getOrNull(index + step) ?: continue
                    val direction = if (step < 0) "上一篇" else "下一篇"
                    place(context.textAction("$direction  ${target.title}") { navigate(target.href) }.apply {
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setSingleLine(false)
                    })
                }
            }
            else -> when (val block = chapter.blocks[position - 1]) {
                is HelpBook.Text -> place(context.paragraph(block))
                is HelpBook.Code -> place(context.example(block))
                is HelpBook.Table -> place(context.table(block))
            }
        }
    }

    private fun Context.paragraph(block: HelpBook.Text): View {
        val body = guideText(block.runs, navigate)
        when (block.style) {
            "heading" -> {
                body.textSize = 18f
                body.setTypeface(body.typeface, Typeface.BOLD)
                body.pad(0, IdeSpace.SMALL)
            }
            "quote" -> {
                body.background = shape(R.color.base, IdeSize.SMALL)
                body.pad(IdeSpace.ROW, IdeSpace.SMALL)
            }
        }
        if (block.prefix.isEmpty()) return body
        return stack(true).apply {
            gravity = Gravity.TOP
            place(label(block.prefix, 16, R.color.subtle).apply { setPadding(0, 0, dp(6), 0) }, WRAP)
            place(body, 0, WRAP, 1f)
        }
    }

    private fun Context.example(block: HelpBook.Code) = stack().apply {
        background = shape(R.color.base, IdeSize.FIELD)
        val markdown = block.language == "markdown"
        place(stack(true).apply {
            pad(IdeSpace.SMALL, 0)
            place(label(block.language.ifEmpty { "代码" }, 13, R.color.subtle).apply { pad(6, 0) }, 0, WRAP, 1f)
            place(textAction(if (markdown) "复制原文" else "复制代码") { copy(block.source) }, WRAP)
        })
        val body = guideCode(block).apply { setPadding(dp(14), 0, dp(14), dp(14)) }
        if (markdown) place(body)
        else place(HorizontalScrollView(context).apply { addView(body, WRAP, WRAP) })
    }

    private fun Context.table(block: HelpBook.Table) = HorizontalScrollView(this).apply {
        val columns = block.rows.first().indices.map { column ->
            val length = block.rows.maxOf { row -> row[column].sumOf { it.text.length } }
            dp((length.coerceAtMost(20) * 14 + 24).coerceIn(112, 288))
        }
        addView(stack().apply {
            block.rows.forEachIndexed { index, cells ->
                place(stack(true).apply {
                    gravity = Gravity.TOP
                    if (index % 2 == 0) setBackgroundColor(ideColor(if (index == 0) R.color.muted else R.color.base))
                    cells.forEachIndexed { column, runs ->
                        place(guideText(runs, navigate).apply {
                            textSize = 14f
                            if (index == 0) setTypeface(typeface, Typeface.BOLD)
                            pad(IdeSpace.ROW, IdeSpace.SMALL)
                        }, columns[column])
                    }
                }, WRAP)
            }
        }, WRAP, WRAP)
    }
}
