package com.nekolaska.ide

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import github.znzsofficial.neluaj.R

/** The home destination and editor picker share the reader and reference actions. */
internal class ReferencePage(private val owner: AppCompatActivity, initialQuery: String) {
    private val search = ReferenceSearch(owner, initialQuery)
    val query get() = search.query
    fun clearSearch() = search.clear()
    private lateinit var scroll: ScrollView
    fun scrollToTop() {
        if (!search.scrollToTop()) scroll.smoothScrollTo(0, 0)
    }
    fun create(): View = with(owner) {
        val inset = IdeSpace.PAGE
        val resume = stack().apply {
            setPaddingRelative(0, dp(IdeSpace.PAGE), 0, 0)
        }
        var shown: Pair<String, String>? = null
        fun refresh() {
            val history = owner.lastGuideChapter()
            val recent = history ?: (Guide.LANGUAGE.file to "从语言入门开始")
            if (recent == shown) return
            shown = recent
            resume.removeAllViews()
            resume.place(com.google.android.material.card.MaterialCardView(owner).apply {
                setCardBackgroundColor(ideColor(R.color.primary))
                radius = dp(IdeSize.CARD).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                isClickable = true
                isFocusable = true
                rippleColor = ColorStateList.valueOf((ideColor(R.color.on_primary) and 0xffffff) or 0x1c000000)
                setOnClickListener { owner.openChapter(recent.first) }
                addView(stack(true).apply {
                    pad(IdeSpace.PAGE, IdeSpace.PAGE)
                    place(stack().apply {
                        val caption = if (history == null) "初次使用 NeLua" else "继续阅读"
                        place(label(caption, IdeSize.CAPTION, R.color.on_primary).apply { alpha = .85f })
                        place(label(recent.second, IdeSize.TITLE, R.color.on_primary, true).apply {
                            setPaddingRelative(0, dp(5), dp(10), 0)
                        })
                    }, 0, WRAP, 1f)
                    place(ImageView(context).apply {
                        setImageResource(R.drawable.ic_pref_right)
                        imageTintList = ColorStateList.valueOf(ideColor(R.color.on_primary))
                    }, dp(24), dp(24))
                }, FILL, WRAP)
            })
        }
        val content = stack().apply {
            setPaddingRelative(dp(inset), 0, dp(inset), dp(20))
            place(resume)
            section("开发参考") {
                place(action(R.drawable.ic_book, Guide.API.title, "签名、调用环境、返回值与错误行为") {
                    openGuide(Guide.API)
                })
                place(action(R.drawable.ic_project_layers, Guide.LAYOUT.title, "控件、事件、主题与资源") {
                    openGuide(Guide.LAYOUT)
                })
            }
            section("指南与迁移") {
                place(action(R.drawable.ic_editor_code, Guide.LANGUAGE.title, "语法、Java 调用、异步任务与网络") {
                    openGuide(Guide.LANGUAGE)
                })
                place(action(R.drawable.ic_folder, Guide.PROJECT.title, "新建工程、配置依赖与导出 APK") {
                    openGuide(Guide.PROJECT)
                })
                place(action(R.drawable.ic_transfer, Guide.LEGACY.title, "对照旧接口，查找新版用法") {
                    openGuide(Guide.LEGACY)
                })
            }
            section("Agent 与 AI 编码") {
                place(action(R.drawable.ic_book, Guide.AI.title, "供编程助手使用的语法与 API 速查") { openGuide(Guide.AI) })
                place(action(R.drawable.ic_file, ReferenceTool.COPY.title) { openTool(ReferenceTool.COPY) })
                place(action(R.drawable.ic_file, ReferenceTool.CONTRACT.title, "供工具按接口名称检索") {
                    openTool(ReferenceTool.CONTRACT)
                })
            }
            section("关于") {
                place(action(R.drawable.ic_book, ReferenceTool.NOTICES.title) { openTool(ReferenceTool.NOTICES) })
            }
        }
        scroll = object : ScrollView(owner) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus && isShown) refresh()
            }
            override fun onVisibilityAggregated(isVisible: Boolean) {
                super.onVisibilityAggregated(isVisible)
                if (isVisible) refresh()
            }
        }.apply { addView(content) }
        stack().apply {
            setBackgroundColor(ideColor(R.color.base))
            place(stack(true).apply {
                pad(inset, 0)
                minimumHeight = dp(60)
                place(label("开发者中心", IdeSize.HEADING, bold = true), 0, WRAP, 1f)
                place(textAction(ReferenceTool.API.title) { openTool(ReferenceTool.API) }, WRAP)
            })
            search.attach(this, inset, scroll)
        }
    }

    private fun LinearLayout.section(title: String, rows: LinearLayout.() -> Unit) = with(owner) {
        place(label(title, IdeSize.LABEL, R.color.primary, true).apply {
            setPaddingRelative(dp(IdeSpace.TIGHT), dp(IdeSpace.SECTION), 0, dp(IdeSpace.SMALL))
        })
        place(settingsCard(stack().apply(rows)))
    }

    private fun AppCompatActivity.action(icon: Int, title: String, detail: String? = null, click: () -> Unit): View =
        stack(true).apply {
            pad(IdeSpace.PAGE, IdeSpace.ROW)
            minimumHeight = dp(56)
            surfaceRipple()
            setOnClickListener { click() }
            place(ImageView(context).apply {
                background = shape(R.color.muted, IdeSize.FIELD)
                pad(8, 8)
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(ideColor(R.color.primary))
            }, dp(36), dp(36))
            place(stack().apply {
                pad(12, 0)
                place(label(title, 15, bold = true))
                if (detail != null) place(label(detail, 13, R.color.subtle).apply {
                    setPaddingRelative(0, dp(3), 0, 0)
                })
            }, 0, WRAP, 1f)
            place(ImageView(context).apply {
                setImageResource(R.drawable.ic_pref_right)
                imageTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            }, dp(16), dp(16))
        }
}
