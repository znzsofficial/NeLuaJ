package com.nekolaska.ide

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView
import com.nekolaska.home.NeLuaTemplate.Preset
import github.znzsofficial.neluaj.R

/** Static illustrations only. Never load project code or create a runtime to select a template. */
internal class TemplateGallery(c: Context, initial: Preset, choose: (Preset) -> Unit) : HorizontalScrollView(c) {
    private val cards = linkedMapOf<Preset, MaterialCardView>()
    private val accent = c.ideColor(R.color.primary)
    private val paper = c.ideColor(R.color.paper)

    init {
        isHorizontalScrollBarEnabled = false
        val strip = c.stack(true)
        addView(strip)
        val options = listOf(initial) + (Preset.entries - initial)
        for (option in options) {
            val card = MaterialCardView(c).apply {
                radius = c.dp(18).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(paper)
                isFocusable = true
                contentDescription = option.title
                addView(c.stack().apply {
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    pad(8, 8)
                    place(illustration(option), FILL, c.dp(132))
                    place(c.stack(true).apply {
                        setPaddingRelative(c.dp(5), c.dp(9), c.dp(4), c.dp(2))
                        place(c.label(option.title, 14, bold = true), 0, WRAP, 1f)
                        place(ImageView(c).apply {
                            setImageResource(R.drawable.ic_check)
                            imageTintList = ColorStateList.valueOf(c.ideColor(R.color.on_primary))
                            background = c.shape(R.color.primary, 12)
                            pad(3, 3)
                            visibility = INVISIBLE
                            tag = option
                        }, c.dp(20), c.dp(20))
                    })
                })
                setOnClickListener {
                    if (!this@TemplateGallery.isEnabled) return@setOnClickListener
                    mark(option)
                    choose(option)
                    smoothScrollTo((left - (this@TemplateGallery.width - width) / 2).coerceAtLeast(0), 0)
                }
            }
            strip.addView(card, LinearLayout.LayoutParams(c.dp(144), WRAP).apply {
                if (cards.isNotEmpty()) marginStart = c.dp(12)
            })
            cards[option] = card
        }
        mark(initial)
    }

    private fun mark(selected: Preset) {
        cards.forEach { (option, card) ->
            val active = option == selected
            card.isSelected = active
            card.strokeWidth = context.dp(if (active) 2 else 1)
            card.strokeColor = if (active) accent else context.ideColor(R.color.line)
            card.findViewWithTag<View>(option).visibility = if (active) VISIBLE else INVISIBLE
        }
    }

    private fun illustration(preset: Preset) = with(context) {
        // Keep miniature typography at the illustration scale. The card's label scales normally.
        fun line(title: String, size: Int, color: Int = R.color.ink) = label(title, color = color).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            typeface = Typeface.DEFAULT_BOLD
        }
        fun button(title: String) = line(title, 10, R.color.on_primary).apply {
            gravity = Gravity.CENTER
            background = shape(R.color.primary, 14)
        }
        stack().apply {
            background = shape(R.color.muted, 12).apply {
                setColor(ColorUtils.blendARGB(paper, accent, .13f))
            }
            pad(10, 10)
            place(stack().apply {
                background = shape(R.color.paper, 9)
                pad(9, 9)
                place(line(preset.title, 12), FILL, dp(19))
                when (preset) {
                    Preset.COUNTER -> {
                        place(line("0", 25, R.color.primary), FILL, 0, 1f)
                        place(button("+1"), FILL, dp(25))
                    }
                    Preset.STARTER -> place(View(context).apply {
                        background = shape(R.color.muted, 1)
                    }, FILL, dp(1))
                    Preset.FORM -> {
                        place(line("请输入姓名", 9, R.color.subtle), FILL, 0, 1f)
                        place(View(context).apply { setBackgroundColor(accent) }, FILL, dp(1))
                        place(View(context), FILL, dp(8))
                        place(stack(true).apply {
                            place(button("提交"), 0, FILL, 1f)
                            place(View(context), dp(4))
                            place(button("清空"), 0, FILL, 1f)
                        }, FILL, dp(24))
                    }
                    Preset.ANDROID, Preset.PAGES -> {
                        val timer = preset == Preset.ANDROID
                        place(line(if (timer) "点击按钮，试试一秒计时。" else "等待详情页确认", 10,
                            R.color.subtle), FILL, 0, 1f)
                        place(button(if (timer) "开始计时" else "打开详情"), FILL, dp(25))
                    }
                }
            }, FILL, FILL)
        }
    }
}
