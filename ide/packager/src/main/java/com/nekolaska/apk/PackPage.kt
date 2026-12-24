package com.nekolaska.apk

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import com.nekolaska.apk.PackTimeline.Group
import com.nekolaska.config.ProjectConfig
import com.nekolaska.pack.R

/** One stable scroll surface throughout confirmation, compilation and artifact handoff. */
internal class PackPage(private val host: NeLuaPackActivity, private val install: () -> Unit,
                        private val export: (PackReceipt) -> Unit, private val openKey: () -> Unit,
                        private val generateKey: () -> Unit) {
    private val colors = PackColors(host)
    private val timeline = PackTimeline(SystemClock::elapsedRealtime)
    private fun dp(n: Int) = (n * host.resources.displayMetrics.density + .5f).toInt()
    private fun shape(fill: Int, radius: Int = 12) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }
    private fun stack(row: Boolean = false) = LinearLayout(host).apply {
        orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (row) gravity = Gravity.CENTER_VERTICAL
    }
    private fun LinearLayout.place(view: View, width: Int = -1, height: Int = -2, weight: Float = 0f, top: Int = 0) =
        addView(view, LinearLayout.LayoutParams(width, height, weight).apply { topMargin = dp(top) })
    private fun label(value: String = "", size: Int = 15, tint: Int = colors.ink, bold: Boolean = false) =
        MaterialTextView(host).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(tint)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    private fun LinearLayout.text(value: String, size: Int = 15, tint: Int = colors.ink, top: Int = 8) =
        label(value, size, tint).also { place(it, top = top) }
    private fun icon(id: Int, tint: Int = colors.ink) = ImageView(host).apply {
        setImageResource(id)
        imageTintList = ColorStateList.valueOf(tint)
    }
    private fun toolbar() = MaterialToolbar(host).apply {
        setBackgroundColor(colors.base)
        minimumHeight = dp(56)
        addView(label("打包 APK", 22).apply { ViewCompat.setAccessibilityHeading(this, true) })
        setNavigationIcon(R.drawable.pack_back)
        setNavigationIconTint(colors.ink)
        navigationContentDescription = "返回编辑器"
        setNavigationOnClickListener { host.onBackPressedDispatcher.onBackPressed() }
        menu.add("本次打包日志").apply {
            setIcon(host.getDrawable(R.drawable.pack_log)?.mutate()?.apply { setTint(colors.ink) })
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { showLog(true); true }
        }
    }
    private fun LinearLayout.button(name: String, primary: Boolean = false, plain: Boolean = false,
                                    click: () -> Unit): MaterialButton {
        val tint = if (primary) colors.onPrimary else if (plain) colors.primary else colors.ink
        val control = MaterialButton(host).apply {
            text = name
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(false)
            setTextColor(tint)
            gravity = if (plain) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
            minHeight = dp(48)
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(if (primary) 24 else 12)
            setPaddingRelative(dp(if (plain) 4 else 16), dp(12), dp(if (plain) 4 else 16), dp(12))
            iconTint = ColorStateList.valueOf(tint)
            backgroundTintList = ColorStateList.valueOf(if (primary) colors.primary else Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf((tint and 0xffffff) or 0x1c000000)
            strokeColor = ColorStateList.valueOf(colors.line)
            strokeWidth = if (primary || plain) 0 else dp(1)
            setOnClickListener { click() }
        }
        place(control, top = if (plain) 0 else 8)
        return control
    }

    private val root = stack()
    private val scroll = ScrollView(host).apply { addView(root) }
    private val identity = stack(true)
    private val configuration = stack()
    private val status = label(size = 16, bold = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val counter = label(size = 12, tint = colors.subtle).apply { setPaddingRelative(dp(8), 0, 0, 0) }
    private val spinner = LinearProgressIndicator(host).apply {
        isIndeterminate = true
        setIndicatorColor(colors.primary)
        trackColor = colors.line
        trackThickness = dp(4)
        trackCornerRadius = dp(2)
    }
    private val stages = stack()
    private val rows = Group.entries.map { group ->
        val mark = label(size = 12, bold = true).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        val duration = label(size = 12, tint = colors.subtle)
        stages.place(stack(true).apply {
            minimumHeight = dp(40)
            place(stack().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                fun connector(visible: Boolean) {
                    place(View(host).apply {
                        setBackgroundColor(if (visible) colors.line else Color.TRANSPARENT)
                    }, dp(2), 0, 1f)
                }
                connector(group != Group.CHECK)
                place(mark, dp(24), dp(24))
                connector(group != Group.SIGN)
            }, dp(24), -1)
            place(label(group.title).apply { setPaddingRelative(dp(12), dp(4), dp(8), dp(4)) }, 0, -2, 1f)
            place(duration, -2)
        })
        mark to duration
    }
    private val message = label().apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setTextIsSelectable(true)
    }
    private val actions = stack()
    private val primaryBar = stack().apply {
        visibility = View.GONE
    }
    private fun primaryAction(title: String, action: () -> Unit) {
        primaryBar.removeAllViews()
        primaryBar.button(title, primary = true, click = action)
        primaryBar.visibility = View.VISIBLE
    }
    private val log = label(size = 14, tint = colors.ink).apply {
        setTextIsSelectable(true)
        typeface = Typeface.MONOSPACE
        background = shape(colors.paper)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        visibility = View.GONE
    }
    private val toggle: MaterialButton
    private var compilation = ""
    private var outcome = ""
    private var signingValue: TextView? = null
    private val tick = object : Runnable {
        override fun run() {
            val group = timeline.current ?: return
            rows[group.ordinal].second.text = duration(group)
            stages.postDelayed(this, 250)
        }
    }

    init {
        colors.applyBars()
        // The activity handles rotation itself. Measure against the current safe width on every resize.
        val window = object : LinearLayout(host) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val gutter = when {
                    available >= dp(840) -> (available - dp(760)) / 2
                    available >= dp(600) -> dp(24)
                    else -> dp(16)
                }
                root.setPadding(gutter, dp(12), gutter, dp(24))
                primaryBar.setPadding(gutter, 0, gutter, dp(12))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.base)
            place(toolbar())
            place(scroll, -1, 0, 1f)
            place(primaryBar)
        }
        ViewCompat.setOnApplyWindowInsetsListener(window) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        root.place(identity)
        root.place(configuration)
        root.place(stack(true).apply {
            place(status, 0, -2, 1f)
            place(counter, -2)
        }, top = 16)
        root.place(spinner, -1, dp(12), top = 8)
        root.place(stages, top = 8)
        root.place(message, top = 8)
        toggle = root.button("查看日志", plain = true) { showLog(log.visibility != View.VISIBLE) }
        toggle.indicate(false)
        root.place(log)
        root.place(actions)
        host.setContentView(window)
    }

    fun close() = stages.removeCallbacks(tick)
    fun completedTimes() = timeline.completedTimes()
    fun restoreTimes(times: LongArray?) = timeline.restore(times)
    private fun duration(group: Group): String {
        val ms = timeline.elapsed(group)
        return if (ms < 1000) "$ms ms" else "${ms / 1000}.${ms / 100 % 10} s"
    }

    private fun render(title: String, completed: Boolean = false, failed: Boolean = false) {
        status.text = title
        status.setTextColor(if (failed) colors.error else colors.ink)
        val active = timeline.current
        val last = timeline.last
        spinner.visibility = if (active != null) View.VISIBLE else View.GONE
        stages.visibility = if (last != null) View.VISIBLE else View.GONE
        counter.text = if (last == null || active == null && !completed) "" else "${last.ordinal + 1} / ${rows.size}"
        for (group in Group.entries) {
            val (mark, time) = rows[group.ordinal]
            val done = completed || last != null && group < last
            val error = failed && group == last
            mark.text = when {
                done -> "✓"
                error -> "!"
                group == active -> (group.ordinal + 1).toString()
                else -> ""
            }
            mark.setTextColor(if (done) colors.onPrimary else if (error) colors.error else colors.primary)
            mark.background = shape(if (done) colors.primary else Color.TRANSPARENT).apply {
                if (!done) setStroke(dp(2), when {
                    error -> this@PackPage.colors.error
                    group == active -> this@PackPage.colors.primary
                    else -> this@PackPage.colors.muted
                })
            }
            time.text = when {
                done || error -> duration(group)
                group == active -> "进行中"
                else -> "待执行"
            }
        }
        stages.removeCallbacks(tick)
        if (active != null) stages.postDelayed(tick, 250)
        refreshLog()
    }

    private fun refreshLog() {
        log.text = listOf(timeline.log(), outcome, compilation).filter { it.isNotBlank() }.joinToString("\n\n")
        toggle.visibility = if (log.text.isEmpty()) View.GONE else View.VISIBLE
    }
    private fun showLog(expand: Boolean) {
        if (log.text.isEmpty()) return
        log.visibility = if (expand) View.VISIBLE else View.GONE
        toggle.text = if (expand) "收起日志" else "查看日志"
        toggle.indicate(expand)
        if (expand) reveal(toggle)
    }
    private fun reveal(target: View) {
        scroll.post {
            val y = (target.top - dp(12)).coerceAtLeast(0)
            if (ValueAnimator.areAnimatorsEnabled()) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
        }
    }
    fun collapseLog(): Boolean {
        if (log.visibility != View.VISIBLE) return false
        showLog(false)
        return true
    }
    fun working(active: Boolean) {
        spinner.visibility = if (active) View.VISIBLE else View.GONE
        actions.visibility = if (active) View.GONE else View.VISIBLE
        primaryBar.visibility = if (active || primaryBar.childCount == 0) View.GONE else View.VISIBLE
    }
    fun notice(value: String) {
        message.visibility = View.VISIBLE
        message.text = value
        reveal(message)
    }
    fun busy(message: String) {
        render(message)
        working(true)
    }
    fun cancelling() {
        timeline.change(null)
        busy("正在取消打包…")
    }
    fun running(step: PackStep, cancel: () -> Unit) {
        timeline.change(step)
        render(step.title)
        if (step == PackStep.TEMPLATE) {
            // After confirmation keep the live stage and result actions ahead of the configuration.
            root.removeView(configuration)
            root.place(configuration)
            scroll.scrollTo(0, 0)
        }
        if (step == PackStep.SNAPSHOT || step == PackStep.TEMPLATE) {
            actions.removeAllViews()
            primaryAction("取消打包", cancel)
        }
    }

    private fun identity(name: String, app: ApkIdentity, bitmap: Bitmap?) {
        identity.removeAllViews()
        val picture = if (bitmap != null) ImageView(host).apply { setImageBitmap(bitmap) }
            else icon(R.drawable.pack_box, colors.onPrimary).apply {
                background = shape(colors.primary, 12)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
        identity.place(picture, dp(48), dp(48))
        identity.place(stack().apply {
            setPaddingRelative(dp(12), 0, 0, 0)
            place(label(name, 16, bold = true))
            text(app.packageName, 14, colors.subtle, 4).setTextIsSelectable(true)
            text("v${app.versionName.orEmpty()} (${app.versionCode})", 12, colors.subtle, 0)
        }, 0, -2, 1f)
    }

    private fun LinearLayout.fact(resource: Int, key: String, value: String): TextView {
        val detail = label(value, 14, colors.subtle).apply { gravity = Gravity.END }
        place(stack(true).apply {
            minimumHeight = dp(40)
            setPadding(0, dp(8), 0, dp(8))
            place(icon(resource, colors.subtle), dp(24), dp(24))
            place(label(key, 14).apply { setPaddingRelative(dp(12), 0, dp(8), 0) }, -2)
            place(detail, 0, -2, 1f)
        })
        return detail
    }

    fun confirm(config: ProjectConfig, plan: String, bitmap: Bitmap?, cancel: () -> Unit, start: () -> Unit) {
        timeline.change(null)
        configuration.removeAllViews()
        identity(config.appName, ApkIdentity(config.packageName, config.versionName, config.versionCode), bitmap)
        configuration.place(label("构建配置", 16, bold = true), top = 16)
        val facts = stack().apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            fact(R.drawable.pack_runtime, "运行底包", when (config.runtime.id) {
                "androidx" -> "AndroidX"
                "material" -> "Material"
                else -> config.runtime.id.replaceFirstChar { it.uppercase() }
            })
            fact(R.drawable.pack_code, "编译模式", plan)
            signingValue = fact(R.drawable.pack_key, "签名密钥", "实验签名")
        }
        configuration.place(MaterialCardView(host).apply {
            setCardBackgroundColor(colors.paper)
            cardElevation = 0f
            radius = dp(16).toFloat()
            strokeWidth = 0
            addView(facts, -1, -2)
        }, top = 8)
        configuration.text(platformSummary(config), 14)
        val permissions = (listOf("android.permission.INTERNET") + config.permissions.sorted())
            .joinToString("、") { it.removePrefix("android.permission.") }
        configuration.text("清单权限（${config.permissions.size + 1}）  $permissions", 14, colors.subtle)
        configuration.text("返回编辑器修改 nelua.json 后可重新打包。", 12, colors.subtle)
        render("等待确认")
        stages.visibility = View.GONE
        actions.removeAllViews()
        primaryAction("开始打包", start)
        actions.text("实验签名仅供测试。打包后可用自己的 PKCS12 密钥重新签名。", 14, colors.subtle)
        actions.button("取消打包", click = cancel)
    }

    fun stopped(heading: String, details: String = "") {
        timeline.change(null)
        outcome = listOf(heading, details).filter { it.isNotEmpty() }.joinToString("\n")
        render(heading, failed = details.isNotEmpty())
        working(false)
        if (details.isNotEmpty()) notice(details)
        actions.removeAllViews()
        primaryAction("返回编辑器") { host.finish() }
    }

    private fun MaterialButton.indicate(expanded: Boolean) {
        iconGravity = MaterialButton.ICON_GRAVITY_END
        setIconResource(if (expanded) R.drawable.pack_less else R.drawable.pack_more)
    }

    private fun disclosure(name: String, verb: String = "查看", populate: LinearLayout.() -> Unit) {
        val details = stack().apply { visibility = View.GONE }
        val content by lazy { details.apply(populate) }
        lateinit var action: MaterialButton
        action = actions.button("$verb$name", plain = true) {
            val expand = details.visibility == View.GONE
            content.visibility = if (expand) View.VISIBLE else View.GONE
            action.text = if (expand) "收起$name" else "$verb$name"
            action.indicate(expand)
        }
        action.indicate(false)
        actions.place(details)
    }

    fun result(receipt: PackReceipt) {
        timeline.change(null)
        working(false)
        val result = receipt.result
        if (identity.childCount == 0) identity(result.name, result.identity, null)
        signingValue?.text = receipt.type
        outcome = "已验证 APK（${receipt.type}）"
        compilation = result.compilation
        message.visibility = View.GONE
        render(outcome, completed = true)
        actions.removeAllViews()
        actions.text(if (receipt.userSigned) "覆盖更新需要同一密钥。" else "实验签名仅供测试。发布时需使用自己的密钥。", 14, colors.subtle)
        primaryAction("安装 APK", install)
        actions.button("导出 APK") { export(receipt) }
        disclosure("发布签名", "展开") {
            text("更换密钥后，无法覆盖安装用原密钥签名的版本。", 14, colors.subtle)
            button("选择 PKCS12 并重新签名", click = openKey)
            button("生成并备份新密钥", click = generateKey)
        }
        disclosure("打包摘要") {
            text(receipt.summary(PackReceipt.Stage.BUILD), 14).setTextIsSelectable(true)
        }
        actions.button("返回编辑器", plain = true) { host.finish() }
    }
}
