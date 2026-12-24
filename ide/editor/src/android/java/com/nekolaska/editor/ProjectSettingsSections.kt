package com.nekolaska.editor

import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.nekolaska.config.ProjectConfig
import github.znzsofficial.neluaj.R

/** Pages remain mounted so tab changes preserve each scroll position and uncommitted value. */
internal class ProjectSettingsSections(form: View, selected: Set<String>, showLinks: () -> Unit) {
    private val tabs = form.findViewById<TabLayout>(R.id.nelua_settings_tabs)
    private val pages = listOf(R.id.nelua_tab_app, R.id.nelua_tab_runtime, R.id.nelua_tab_permissions, R.id.nelua_tab_links)
        .map { form.findViewById<ScrollView>(it) }
    private val boxes = linkedMapOf<String, MaterialCheckBox>()
    val permissions get() = boxes.filterValues { it.isChecked }.keys

    init {
        for (title in listOf(R.string.nelua_settings_tab_app, R.string.nelua_settings_tab_runtime,
                R.string.nelua_settings_tab_permissions, R.string.nelua_settings_tab_links))
            tabs.addTab(tabs.newTab().setText(title))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (pages[tab.position].id == R.id.nelua_tab_links) showLinks()
                pages.forEachIndexed { index, page ->
                    page.visibility = if (index == tab.position) View.VISIBLE else View.GONE
                }
            }
            override fun onTabReselected(tab: TabLayout.Tab) = pages[tab.position].smoothScrollTo(0, 0)
            override fun onTabUnselected(tab: TabLayout.Tab) {
                pages[tab.position].findFocus()?.let {
                    it.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
                    it.clearFocus()
                }
            }
        })
        val list = form.findViewById<LinearLayout>(R.id.nelua_permissions)
        val filter = form.findViewById<EditText>(R.id.nelua_filter)
        val active = form.findViewById<MaterialSwitch>(R.id.nelua_selected_only)
        val empty = form.findViewById<TextView>(R.id.nelua_no_permissions)
        val context = form.context
        val groups = listOf(R.string.nelua_settings_dangerous to ProjectConfig.DANGEROUS_PERMISSIONS,
            R.string.nelua_settings_normal to ProjectConfig.NORMAL_PERMISSIONS).map { (label, names) ->
            val title = TextView(context).apply {
                setText(label)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            }
            list.addView(title)
            val px = context.resources.displayMetrics.density
            title.setPadding(0, (16 * px).toInt(), 0, (6 * px).toInt())
            for (permission in names.sorted()) {
                val api = ProjectConfig.permissionApi(permission)
                val suffix = when {
                    permission == "android.permission.READ_EXTERNAL_STORAGE" -> "  API 26–32"
                    api > ProjectConfig.MIN_SDK -> "  API $api+"
                    else -> ""
                }
                val short = permission.substringAfterLast('.')
                val label = try {
                    val pm = context.packageManager
                    pm.getPermissionInfo(permission, 0).loadLabel(pm).toString()
                } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                    short.replace('_', ' ').lowercase()
                }
                boxes[permission] = MaterialCheckBox(context).apply {
                    val caption = android.text.SpannableString("$label\n$short$suffix")
                    caption.setSpan(android.text.style.RelativeSizeSpan(0.78f), label.length + 1, caption.length, 0)
                    text = caption
                    minimumHeight = (62 * px).toInt()
                    setPaddingRelative((8 * px).toInt(), (6 * px).toInt(), 0, (6 * px).toInt())
                    isChecked = permission in selected
                    list.addView(this)
                }
            }
            title to names
        }
        fun update() {
            val query = filter.text.toString().trim()
            active.text = context.getString(R.string.nelua_settings_selected, boxes.values.count { it.isChecked })
            for ((key, box) in boxes) {
                val matches = (key.contains(query, true) || box.text.contains(query, true)) &&
                    (!active.isChecked || box.isChecked)
                box.visibility = if (matches) View.VISIBLE else View.GONE
            }
            for ((title, names) in groups)
                title.visibility = if (names.any { boxes.getValue(it).visibility == View.VISIBLE }) View.VISIBLE else View.GONE
            empty.visibility = if (groups.all { it.first.visibility == View.GONE }) View.VISIBLE else View.GONE
        }
        filter.doAfterTextChanged { update() }
        active.setOnCheckedChangeListener { _, _ -> update() }
        boxes.forEach { (name, box) ->
            box.setOnCheckedChangeListener { _, checked ->
                if (name == ProjectConfig.FINE && checked) boxes.getValue(ProjectConfig.COARSE).isChecked = true
                if (name == ProjectConfig.COARSE && !checked) boxes.getValue(ProjectConfig.FINE).isChecked = false
                update()
            }
        }
        update()
    }

    fun reveal(field: String?) {
        val page = when (field) {
            "runtime", "orientation", "edgeToEdge", "trustedJava", "experimentalSyncUi", "jvmModules" -> 1
            "permissions" -> 2
            "pages", "endpoints" -> 3
            null -> return
            else -> 0
        }
        if (tabs.selectedTabPosition != page) tabs.getTabAt(page)?.select()
    }
}
