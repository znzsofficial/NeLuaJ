package com.nekolaska.ide

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import github.znzsofficial.neluaj.R

/** Only page content changes; the Material navigation bar stays in place. */
internal class HomeNavigation(
    private val owner: AppCompatActivity, projects: View, saved: Bundle?, private val scrollProjects: () -> Unit
) {
    private val content = FrameLayout(owner)
    private val wide = owner.windowTier() != WindowTier.COMPACT
    private val bar: NavigationBarView = if (wide) NavigationRailView(owner)
        else BottomNavigationView(owner).apply { isItemHorizontalTranslationEnabled = false }
    private val reference = ReferencePage(owner, saved?.getString("referenceQuery").orEmpty())
    private val pages = mutableMapOf(R.id.home_projects to projects)
    private var settings: SettingsPage? = null
    private var settingsQuery = saved?.getString("settingsQuery")
    private var settingsScroll = saved?.getInt("settingsScroll") ?: 0
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (bar.selectedItemId == R.id.home_settings && settings?.closeSearch() == true) return
            if (bar.selectedItemId == R.id.home_reference && reference.clearSearch()) return
            bar.selectedItemId = R.id.home_projects
        }
    }

    val view = owner.stack(wide).apply {
        if (wide) {
            place(bar, owner.dp(80), FILL)
            place(content, 0, FILL, 1f)
        } else {
            place(content, FILL, 0, 1f)
            place(bar)
        }
    }

    fun feedbackAnchor(fab: View): View? = when {
        fab.isShown -> fab
        !wide -> bar
        else -> null
    }

    init {
        owner.onBackPressedDispatcher.addCallback(owner, back)
        bar.inflateMenu(R.menu.home)
        bar.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        bar.setBackgroundColor(owner.ideColor(R.color.paper))
        val primary = owner.ideColor(R.color.primary)
        val colors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(primary, owner.ideColor(R.color.subtle))
        )
        bar.itemIconTintList = colors
        bar.itemTextColor = colors
        bar.itemActiveIndicatorColor = ColorStateList.valueOf((primary and 0xffffff) or 0x29000000)
        bar.setOnItemSelectedListener { item -> show(item.itemId); true }
        bar.setOnItemReselectedListener {
            when (it.itemId) {
                R.id.home_projects -> scrollProjects()
                R.id.home_reference -> reference.scrollToTop()
                R.id.home_settings -> settings?.scrollToTop()
            }
        }
        val initial = saved?.getInt("homeTab") ?: R.id.home_projects
        if (bar.menu.findItem(initial) != null && initial != R.id.home_projects) bar.selectedItemId = initial
        else show(R.id.home_projects)
    }

    private fun show(id: Int) {
        owner.currentFocus?.let {
            owner.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
        val page = pages.getOrPut(id) {
            when (id) {
                R.id.home_reference -> reference.create()
                R.id.home_settings -> SettingsPage(owner).also { settings = it }.create(settingsQuery, settingsScroll)
                else -> error("Unknown home tab")
            }
        }
        if (page.parent == null) content.addView(page, FILL, FILL)
        for (child in pages.values) child.visibility = if (child === page) View.VISIBLE else View.GONE
        back.isEnabled = id != R.id.home_projects
    }

    // Reopening the editor can change preferences behind the home screen.
    fun editorMayHaveChangedSettings() {
        if (bar.selectedItemId != R.id.home_projects || settings == null) return
        settingsQuery = settings?.query()
        settingsScroll = settings?.scrollY() ?: 0
        pages.remove(R.id.home_settings)?.let(content::removeView)
        settings = null
    }

    fun save(state: Bundle) {
        state.putInt("homeTab", bar.selectedItemId)
        state.putString("referenceQuery", reference.query)
        state.putInt("settingsScroll", settings?.scrollY() ?: settingsScroll)
        state.putString("settingsQuery", if (settings == null) settingsQuery else settings?.query())
    }

    fun setAvailable(available: Boolean) {
        bar.menu.setGroupEnabled(0, available || back.isEnabled)
    }
}
