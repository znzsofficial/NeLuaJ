package com.nekolaska.ide

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.nekolaska.home.HomeProjectHistory
import com.nekolaska.home.LegacyProjectCopy
import com.nekolaska.home.NeLuaTemplate
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.*
import java.io.File

internal fun android.content.Context.projectHistory() =
    HomeProjectHistory(File(filesDir.canonicalFile, "home/recent-projects.json").path)

/** Launcher input is never interpreted as an open command. Only a selected workspace row
 * or a newly created directory reaches the non-exported editor. */
class ProjectsActivity : AppCompatActivity() {
    private val preferences by lazy { getSharedPreferences("workspace", MODE_PRIVATE) }
    private val compactHeader get() = resources.configuration.run { screenWidthDp / fontScale < 400 }
    private lateinit var source: Chip
    private lateinit var search: EditText
    private lateinit var searchAction: Chip
    private lateinit var groupTitle: Chip
    private enum class Filter(val title: String) { ALL("全部"), REPAIR("待修复"), LEGACY("迁移") }
    private var selected = Filter.ALL
    private lateinit var list: RecyclerView
    private lateinit var grid: GridLayoutManager
    private lateinit var clear: View
    private lateinit var skeleton: View
    private val showSkeleton = Runnable {
        if (index == null && adapter.itemCount == 0) skeleton.visibility = View.VISIBLE
    }
    private lateinit var empty: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyAction: MaterialButton
    private lateinit var archived: Chip
    private lateinit var create: ExtendedFloatingActionButton
    private lateinit var transfer: View
    private lateinit var navigation: HomeNavigation
    private lateinit var palette: IdeTheme.Palette
    private lateinit var transfers: ProjectTransfers
    private lateinit var progress: ProgressBar
    private val adapter by lazy { ProjectsAdapter(lifecycleScope, ::ready, ::select, ::projectMenu) }
    private var submitting = false
    private var resetting = false
    private var revision = 0L
    private var restorePath: String? = null
    private var restoreOffset = 0
    private fun ready() = !mutating && !submitting && pending?.isActive != true
    private var recentFirst = true
    private var scanError: String? = null
    private var reveal: File? = null
    private var index: ProjectWorkspace.Index? = null
    private var workspace: ProjectWorkspace? = null
    private var sharedWorkspace = false
    private var pending: Job? = null
    private var mutating = false

    private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (granted()) choose(true) else note("未授权，仍可使用本机工程")
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) choose(true) else note("未授权，仍可使用本机工程")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        palette = IdeTheme.apply(this)
        super.onCreate(savedInstanceState)
        recentFirst = preferences.getBoolean("recentFirst", true)
        selected = Filter.values().find { it.name == savedInstanceState?.getString("filter") } ?: Filter.ALL
        restorePath = savedInstanceState?.getString("firstProject")
        restoreOffset = savedInstanceState?.getInt("projectOffset") ?: 0
        reveal = savedInstanceState?.getString("reveal")?.let(::File)
        create = ExtendedFloatingActionButton(this).apply {
            text = "新建"
            setIconResource(R.drawable.ic_plus)
            contentDescription = "新建工程"
            setOnClickListener { if (ready()) chooseTemplate() }
        }
        transfer = iconButton(R.drawable.ic_transfer, "导入或导出工程源码") {
            if (ready()) index?.let { transfers.selectImport(it.directory, sharedWorkspace, it.rows) }
        }
        fun filterChip(action: () -> Unit) = Chip(this).apply {
            isCheckable = false
            textSize = IdeSize.LABEL.toFloat()
            chipMinHeight = dp(32).toFloat()
            setEnsureMinTouchTargetSize(true)
            setOnClickListener { action() }
        }
        source = filterChip { chooseStorage() }
        clear = iconButton(R.drawable.ic_editor_close, "清空搜索") { search.text.clear() }
        search = inlineInput(if (compactHeader) "搜索工程" else "搜索工程、包名或目录").apply {
            filters = arrayOf(InputFilter.LengthFilter(240))
            textSize = 15f
            compoundDrawableTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            setPaddingRelative(dp(12), 0, dp(8), 0)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            setText(savedInstanceState?.getString("query").orEmpty())
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                clearFocus()
                true
            }
            doAfterTextChanged {
                if (!resetting) filter(toTop = true)
            }
        }
        searchAction = filterChip { chooseOrder() }
        grid = GridLayoutManager(this, 1)
        list = object : RecyclerView(this@ProjectsActivity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val cell = (View.MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight) / 2 - dp(8)
                // Icon, overflow and padding take 110dp. Leave room for the scaled title.
                val enough = cell >= dp(110) + dp(126) * resources.configuration.fontScale
                val columns = if (windowTier() != WindowTier.COMPACT && enough) 2 else 1
                if (grid.spanCount != columns) grid.spanCount = columns
                super.onMeasure(widthSpec, heightSpec)
            }
        }.apply {
            layoutManager = grid
            itemAnimator = null
            clipToPadding = false
            setPadding(dp(12), 0, dp(12), dp(96))
            adapter = this@ProjectsActivity.adapter
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: android.graphics.Rect, view: View,
                                            parent: RecyclerView, state: RecyclerView.State) {
                    val gap = dp(4)
                    outRect.set(gap, gap, gap, gap)
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                    if (dy < 0 || !view.canScrollVertically(-1)) create.extend()
                    else if (dy > 0) create.shrink()
                }
            })
        }
        empty = label("", 15, R.color.subtle).apply {
            gravity = Gravity.CENTER
            pad(24, 8)
        }
        emptyAction = textAction("") {
            val data = index
            if (!mutating && pending?.isActive != true) when {
                data == null -> refresh()
                data.rows.isEmpty() -> transfers.selectImport(data.directory, sharedWorkspace)
                else -> { resetFilters(); filter(toTop = true) }
            }
        }
        archived = filterChip { if (ready()) index?.let(::showArchive) }.apply {
            visibility = View.GONE
        }
        progress = busyIndicator(3)
        skeleton = projectPlaceholders()
        val projects = stack().apply {
            setBackgroundColor(ideColor(R.color.base))
            place(stack().apply {
                setPaddingRelative(dp(16), dp(12), dp(8), 0)
                place(stack(true).apply {
                    place(ImageView(context).apply {
                        setImageResource(R.drawable.ide_mark)
                        contentDescription = "NeLua IDE"
                        setPaddingRelative(0, 0, dp(10), 0)
                    }, dp(42), dp(32))
                    place(search, 0, WRAP, 1f)
                    place(clear, dp(48), dp(48))
                    place(transfer, dp(48), dp(48))
                })
                groupTitle = filterChip { chooseFilter() }
                place(HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(ChipGroup(context).apply {
                        isSingleLine = true
                        addView(groupTitle)
                        addView(source)
                        addView(searchAction)
                        addView(archived)
                    })
                })
            })
            place(progress, FILL, dp(3))
            emptyState = stack().apply {
                visibility = View.GONE
                gravity = Gravity.CENTER
                place(empty)
                place(emptyAction, WRAP)
            }
            place(FrameLayout(context).apply {
                addView(list, FILL, FILL)
                addView(skeleton, FILL, FILL)
                addView(emptyState, FILL, FILL)
                addView(create, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END or Gravity.BOTTOM).apply {
                    marginEnd = dp(16)
                    bottomMargin = dp(16)
                })
            }, FILL, 0, 1f)
        }
        navigation = HomeNavigation(this, projects, savedInstanceState) { list.smoothScrollToPosition(0) }
        fitContent(navigation.view)
        setContentView(navigation.view)
        transfers = ProjectTransfers(this, { working ->
            mutating = working
            busy(working)
        }) { created ->
            if (created != null) {
                resetFilters()
                reveal = created
            }
            refresh()
        }
    }

    private fun projectPlaceholders() = stack().apply {
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        pad(16, 4)
        repeat(3) {
            place(stack(true).apply {
                background = shape(R.color.paper, 16)
                pad(12, 0)
                place(View(context).apply { background = shape(R.color.muted, 12) }, dp(40), dp(40))
                place(stack().apply {
                    pad(12, 0)
                    place(View(context).apply { background = shape(R.color.muted, 8) }, dp(96), dp(14))
                    place(View(context), FILL, dp(8))
                    place(View(context).apply { background = shape(R.color.muted, 8) }, dp(128), dp(12))
                }, 0, WRAP, 1f)
            }, FILL, dp(76))
            place(View(context), FILL, dp(8))
        }
    }

    private fun note(text: String) {
        Snackbar.make(navigation.view, text, Snackbar.LENGTH_SHORT).apply {
            navigation.feedbackAnchor(create)?.let { setAnchorView(it) }
        }.show()
    }

    override fun onResume() {
        super.onResume()
        navigation.editorMayHaveChangedSettings()
        if (!mutating && palette != IdeTheme.current(this)) {
            recreate()
            return
        }
        if (!mutating) refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", search.text.toString())
        outState.putString("filter", selected.name)
        val first = grid.findFirstVisibleItemPosition()
        val path = adapter.currentList.getOrNull(first)?.item?.project?.root?.path
        outState.putString("firstProject", path ?: restorePath)
        outState.putInt("projectOffset", grid.findViewByPosition(first)?.let { grid.getDecoratedTop(it) - dp(4) } ?: restoreOffset)
        outState.putString("reveal", reveal?.path)
        navigation.save(outState)
        super.onSaveInstanceState(outState)
    }

    private fun granted() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun chooseStorage() {
        popup(source, listOf("本机工程（卸载后删除）", "共享工程（LuaJ/Projects）"), if (sharedWorkspace) 1 else 0) { which ->
                when {
                    which == 0 -> choose(false)
                    granted() -> choose(true)
                    else -> MaterialAlertDialogBuilder(this).setTitle("打开共享工程")
                        .setMessage("访问 LuaJ/Projects 需要文件管理权限。内置试运行与 IDE 共享权限，请只运行可信代码。也可继续使用本机目录。")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("去授权") { _, _ ->
                            if (Build.VERSION.SDK_INT < 30) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            else try {
                                settings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:$packageName")))
                            } catch (_: android.content.ActivityNotFoundException) {
                                note("请在系统设置中为 NeLua IDE 授予文件管理权限")
                            }
                        }.show()
                }
        }
    }

    private fun choose(shared: Boolean) {
        preferences.edit().putBoolean("shared", shared).apply()
        resetFilters()
        refresh()
    }

    private fun refresh() {
        pending?.cancel()
        revision++
        submitting = false
        scanError = null
        val preferred = preferences.getBoolean("shared", false)
        val shared = preferred && granted()
        if (preferred && !shared) {
            preferences.edit().putBoolean("shared", false).apply()
            note("共享目录权限已失效，已切换到本机工程。原目录没有改动。")
        }
        val changed = sharedWorkspace != shared
        sharedWorkspace = shared
        val storage = if (shared) "共享工程" else "本机工程"
        source.text = if (compactHeader) storage.removeSuffix("工程") else storage
        source.contentDescription = "工程目录，$storage"
        workspace = null
        if (changed || index == null) {
            index = null
            filter()
            list.removeCallbacks(showSkeleton)
            list.postDelayed(showSkeleton, 250)
        }
        busy(true)
        val app = applicationContext
        pending = lifecycleScope.launch {
            try {
                val (next, data) = withContext(Dispatchers.IO) {
                    val base = if (shared) Environment.getExternalStorageDirectory().resolve("LuaJ")
                        else app.filesDir.canonicalFile
                    val history = if (shared) HomeProjectHistory(base.resolve("agents/kv/home/recent-projects.json").path)
                        else null
                    val repo = ProjectWorkspace(base.resolve("Projects"), app.projectHistory(), history,
                        app.filesDir.canonicalFile.resolve("documents"))
                    repo to repo.scan()
                }
                workspace = next
                index = data
                adapter.invalidateIcons()
                filter()
                data.moveIssue?.let { message("工程移动待核对", it) }
                if (data.historyError) note("最近记录不可读，已保留原文件")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { index = null; scanError = e.summary(); filter() }
            finally {
                if (isActive) {
                    list.removeCallbacks(showSkeleton)
                    skeleton.visibility = View.GONE
                    busy(false)
                }
            }
        }
    }

    private fun resetFilters() {
        selected = Filter.ALL
        // The scan owns the next submission; an old snapshot must never consume reveal.
        resetting = true
        try { search.text.clear() } finally { resetting = false }
        clear.visibility = View.GONE
    }

    private fun filter(toTop: Boolean = false) {
        val data = index
        val query = search.text.toString()
        clear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        searchAction.text = if (recentFirst) "最近" else "名称"
        searchAction.contentDescription = "工程排序，${searchAction.text}"
        val recent = data?.recent.orEmpty()
        val matches = ProjectShelf.items(data?.rows.orEmpty(), recent, query, recentFirst).filter {
            when (selected) {
                Filter.ALL -> true
                Filter.REPAIR -> it.project.error != null
                Filter.LEGACY -> it.project.kind == ProjectWorkspace.Kind.LEGACY
            }
        }
        // Search suppresses the resume label; still honour the visible sort control.
        val items = if (recentFirst && query.isNotBlank()) {
            val rank = recent.mapIndexed { i, row -> row.root to i }.toMap()
            matches.sortedBy { rank[it.project.root] ?: Int.MAX_VALUE }
        } else matches
        groupTitle.text = "${selected.title} ${items.size}"
        groupTitle.contentDescription = "筛选工程，${selected.title}，${items.size} 项"
        submitting = true
        val token = ++revision
        adapter.show(items, data?.openedAt.orEmpty()) {
            if (token != revision || isDestroyed) return@show
            submitting = false
            emptyState.visibility = if (items.isEmpty() && (data != null || scanError != null)) View.VISIBLE else View.GONE
            if (data != null) {
                val target = reveal?.path ?: restorePath
                val position = if (target == null) -1 else adapter.currentList.indexOfFirst { it.item.project.root.path == target }
                if (position >= 0) grid.scrollToPositionWithOffset(position, if (reveal == null) restoreOffset else 0)
                else if (toTop && items.isNotEmpty()) grid.scrollToPositionWithOffset(0, 0)
                restorePath = null
                reveal = null
            }
        }
        val saved = data?.archived.orEmpty()
        archived.visibility = if (saved.isNotEmpty()) View.VISIBLE else View.GONE
        archived.text = "归档 ${saved.size}"
        archived.contentDescription = "已归档工程（${saved.size}）"
        empty.text = when {
            data == null -> scanError.orEmpty()
            data.rows.isEmpty() && data.archived.isNotEmpty() -> "当前目录没有工程"
            data.rows.isEmpty() -> "还没有工程\n可从模板新建工程，也可以导入 ZIP"
            else -> "没有匹配的工程"
        }
        emptyAction.text = when {
            data == null -> if (scanError == null) "" else "重试"
            data.rows.isEmpty() && data.archived.isNotEmpty() -> ""
            data.rows.isEmpty() -> "导入 ZIP"
            else -> if (selected == Filter.ALL) "清空搜索" else "清除筛选和搜索"
        }
        emptyAction.visibility = if (emptyAction.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun popup(anchor: View, titles: List<String>, checked: Int? = null, action: (Int) -> Unit) {
        PopupMenu(this, anchor).apply {
            titles.forEachIndexed { i, title -> menu.add(0, i + 1, i, title) }
            if (checked != null) {
                menu.setGroupCheckable(0, true, true)
                menu.getItem(checked).isChecked = true
            }
            setOnMenuItemClickListener {
                if (!mutating && pending?.isActive != true) action(it.itemId - 1)
                true
            }
        }.show()
    }

    private fun chooseFilter() {
        popup(groupTitle, listOf("全部工程", "待修复", "可迁移"), selected.ordinal) {
            selected = Filter.values()[it]
            filter(toTop = true)
        }
    }

    private fun chooseOrder() {
        popup(searchAction, listOf("最近打开优先", "按名称排列"), if (recentFirst) 0 else 1) {
            recentFirst = it == 0
            preferences.edit().putBoolean("recentFirst", recentFirst).apply()
            filter(toTop = true)
        }
    }

    private fun projectMenu(anchor: View, row: ProjectWorkspace.Row) {
        val data = index ?: return
        if (mutating || pending?.isActive == true || data.rows.none { it === row }) return
        val choices = linkedMapOf<String, () -> Unit>()
        if (row.kind == ProjectWorkspace.Kind.FOLDER) {
            message(row.root.name, row.detail)
            return
        }
        val open = when {
            row.kind == ProjectWorkspace.Kind.LEGACY -> "迁移到 NeLua"
            row.error != null -> "检查配置"
            else -> "打开工程"
        }
        choices[open] = { select(row.root) }
        if (row.kind != ProjectWorkspace.Kind.LEGACY) {
            row.source?.let { source -> choices["重命名工程目录"] = { nameProject(data, source) } }
            choices["创建工程副本"] = { transfers.duplicate(data.directory, row.root) }
            choices["导出源码 ZIP"] = { transfers.exportProject(row.root) }
            row.source?.let { source -> choices["归档工程"] = { archive(data, source) } }
        }
        popup(anchor, choices.keys.toList()) { which ->
            if (index === data && ready()) choices.values.elementAt(which)()
            else note("工程目录已刷新，请重新选择")
        }
    }

    private fun archive(data: ProjectWorkspace.Index, source: ProjectMoves.Source) {
        MaterialAlertDialogBuilder(this).setTitle("归档 ${source.root.name}？")
            .setMessage("整个目录会移出工程列表，保留草稿和试运行数据。可在「已归档工程」中找回。")
            .setPositiveButton("归档") { _, _ -> relocate(data, source, null, null) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showArchive(data: ProjectWorkspace.Index) {
        if (data !== index || !ready()) return
        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        val labels = data.archived.map { "${it.name}\n${date.format(java.util.Date(it.time))}" }
        showChoiceSheet("已归档工程（${labels.size}）", labels) { position ->
            if (!ready() || data !== index) {
                note("工程目录已刷新，请重新选择")
                return@showChoiceSheet
            }
            val item = data.archived[position]
            showChoiceSheet(labels[position], listOf("找回工程", "永久删除…")) { action ->
                if (!ready() || data !== index) note("工程目录已刷新，请重新选择")
                else if (action == 0) nameProject(data, item.source, item.name)
                else deleteArchived(data, item)
            }
        }
    }

    private fun deleteArchived(data: ProjectWorkspace.Index, item: ProjectMoves.Archived,
                               plan: ProjectMoves.Deletion? = null, confirmation: String = "") {
        val repo = workspace
        if (repo == null || data !== index || mutating || pending?.isActive == true) {
            note("工程目录已刷新，请重新选择")
            return
        }
        mutating = true
        busy(true)
        lifecycleScope.launch {
            try {
                if (plan == null) {
                    val preview = withContext(Dispatchers.IO) { repo.moves.previewDeletion(data.directory, item) }
                    Form(this@ProjectsActivity, "永久删除工程", "永久删除",
                        "将删除归档目录 ${item.source.root.name} 及其中全部 ${preview.versions.size} 个文件，无法撤销。" +
                            "本地历史也将清空，试运行数据会保留。请输入原目录名「${item.name}」确认。",
                        listOf(Input("原目录名", "", preserveSpaces = true))) { form, fields ->
                        if (fields.single() != item.name) form.error("请完整输入原目录名")
                        else {
                            form.close()
                            deleteArchived(data, item, preview, fields.single())
                        }
                    }
                } else {
                    withContext(Dispatchers.IO) { repo.moves.deleteArchived(data.directory, plan, confirmation) }
                    note("已永久删除归档工程 ${item.name}")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message(if (plan == null) "暂不能删除" else "删除未完成，请核对剩余文件", e.summary())
            } finally {
                mutating = false
                if (isActive && plan != null) refresh() else if (isActive) busy(false)
            }
        }
    }

    private fun nameProject(data: ProjectWorkspace.Index, source: ProjectMoves.Source, restore: String? = null) {
        val action = if (restore == null) "重命名" else "找回"
        val description = if (restore == null) "仅修改目录名，应用名和包名由 nelua.json 决定。"
            else "找回到当前工程目录。同名工程可另取目录名。"
        Form(this, if (restore == null) "重命名工程目录" else "找回工程", action, description,
            listOf(Input("目录名", restore ?: source.root.name))) { form, fields ->
            relocate(data, source, fields.single(), form)
        }
    }

    private fun relocate(data: ProjectWorkspace.Index, source: ProjectMoves.Source, name: String?, form: Form?) {
        val repo = workspace
        if (repo == null || data !== index || mutating || pending?.isActive == true) {
            form?.close()
            note("工程目录已刷新，请重新选择")
            return
        }
        mutating = true
        busy(true)
        form?.busy(true)
        lifecycleScope.launch {
            var reload = true
            try {
                val target = withContext(Dispatchers.IO) {
                    val recent = data.openedAt[source.root]
                    if (name == null) repo.moves.archive(data.directory, source, recent)
                    else repo.moves.rename(data.directory, source, name, recent)
                }
                form?.close()
                resetFilters()
                if (name != null) reveal = target
                note(when {
                    name == null -> "已归档 ${source.root.name}"
                    ProjectMoves.archiveName(source.root.name) != null -> "已找回 $name"
                    else -> "目录已更名为 $name"
                })
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) {
                if (form != null) { reload = false; form.error(e.summary()) }
                else message("归档未完成", e.summary())
            } catch (e: Exception) {
                form?.close()
                message("工程移动未完成", e.summary())
            } finally {
                mutating = false
                if (isActive && reload) refresh() else if (isActive) busy(false)
            }
        }
    }

    private fun busy(value: Boolean) {
        progress.visibility = if (value) View.VISIBLE else View.INVISIBLE
        list.isEnabled = !value
        search.isEnabled = !value
        clear.isEnabled = !value
        groupTitle.isEnabled = !value
        searchAction.isEnabled = !value
        emptyAction.isEnabled = !value
        source.isEnabled = !value
        archived.isEnabled = !value
        create.isEnabled = !value && workspace != null
        transfer.isEnabled = !value && workspace != null
        navigation.setAvailable(!value)
    }

    private fun select(root: File) {
        val repo = workspace ?: return
        if (!ready() || index?.rows?.any { it.root == root } != true) return
        pending = lifecycleScope.launch {
            busy(true)
            try {
                when (val next = withContext(Dispatchers.IO) { repo.destination(root) }) {
                    is ProjectWorkspace.Destination.Migrate -> migrate(next.preview)
                    is ProjectWorkspace.Destination.Edit -> {
                        if (next.notice == null) open(next.root, false)
                        else MaterialAlertDialogBuilder(this@ProjectsActivity).setTitle(root.name)
                            .setMessage(next.notice)
                            .setPositiveButton(if (next.repair) "编辑配置" else "打开工程") { _, _ ->
                                open(next.root, next.repair)
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message("无法打开工程", e.summary()) }
            finally { if (isActive) busy(false) }
        }
    }

    private fun chooseTemplate() {
        if (mutating) return
        val parent = index?.directory ?: return
        val form = ProjectStartForm(this, sharedWorkspace)
        form.create { preset, profile, name, pkg, folder ->
            val files = applicationContext.assets
            publishProject(name, null, form::close, form::error) { cancelled ->
                NeLuaTemplate.create(parent, folder, name, pkg, cancelled, preset, profile) {
                    files.open("templates/nelua/$it").bufferedReader().use { reader -> reader.readText() }
                }
            }
        }
    }

    private fun migrate(old: LegacyProjectCopy.Preview) {
        val inputs = listOf(Input("应用名", old.appName), Input("包名", old.packageName),
            Input("目录名", old.folderName), Input("版本名", old.versionName), Input("版本码", old.versionCode, number = true))
        val introduction = buildString {
            append("从 ${old.source.name} 复制 ${old.fileCount} 个文件，另建 nelua.json。原工程保持不变。")
            old.warnings.forEachIndexed { i, warning -> append("\n\n${i + 1}. ").append(warning) }
            if (!sharedWorkspace) append("\n卸载 IDE 会删除本机工程。")
        }
        Form(this, "迁移到 NeLua", "创建副本", introduction, inputs) { form, fields ->
            val name = fields[0]
            val folder = fields[2].ifEmpty { name }
            form.busy(true)
            publishProject(name, old, form::close, form::error) { cancelled ->
                LegacyProjectCopy.create(old, folder, name, fields[1], fields[3], fields[4], cancelled)
            }
        }
    }

    private fun publishProject(name: String, old: LegacyProjectCopy.Preview?, close: () -> Unit,
                               error: (String) -> Unit, create: (() -> Boolean) -> File) {
        mutating = true
        busy(true)
        lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    create { !job.isActive }
                }
                close()
                resetFilters()
                reveal = root
                if (old == null) open(root, false, name)
                else {
                    MaterialAlertDialogBuilder(this@ProjectsActivity)
                        .setTitle("已创建迁移副本「${root.name}」")
                        .setMessage(old.summary)
                        .setPositiveButton("打开副本") { _, _ -> open(root, false, name) }
                        .setNegativeButton("返回首页") { _, _ -> refresh() }
                        .setOnCancelListener { refresh() }.show()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error(e.summary()) }
            finally {
                mutating = false
                busy(false)
            }
        }
    }

    private fun open(root: File, repair: Boolean, name: String? = index?.rows?.firstOrNull { it.root == root }?.title) {
        startActivity(Intent(this, EditorActivity::class.java)
            .putExtra(EditorActivity.PROJECT_TITLE, name)
            .putExtra(EditorActivity.ROOT_STAMP, index?.rows?.firstOrNull { it.root == root }?.source?.stamp)
            .putExtra(EditorActivity.ROOT, root.path).putExtra(EditorActivity.REPAIR, repair))
    }
}
