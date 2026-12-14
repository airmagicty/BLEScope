package com.athanas.blescope.ui

import android.os.Bundle
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.ScrollView
import android.widget.TextView
import android.text.Html
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.view.View
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import com.athanas.blescope.R
import com.athanas.blescope.databinding.ActivityMainBinding
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.DeviceBook
import com.athanas.blescope.settings.ThemeManager

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val initialTheme = Prefs.theme

    override fun onResume() {
        super.onResume()
        if (initialTheme != Prefs.theme) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        applyBottomNavTheme()

        binding.bottomNav.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        if (savedInstanceState == null) {
            binding.bottomNav.selectedItemId = R.id.nav_scan
        }
        maybeShowDisclaimer()
    }

    private fun applyBottomNavTheme() {
        if (Prefs.theme != 3) return
        // Без текстуры: у неё огромный intrinsic-размер и она растягивает BottomNavigationView.
        binding.bottomNav.setBackgroundResource(R.drawable.cyber_nav_bg)
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val colors = intArrayOf(
            Color.parseColor("#00E5FF"),
            Color.parseColor("#7FA6B5")
        )
        val tint = ColorStateList(states, colors)
        binding.bottomNav.itemIconTintList = tint
        binding.bottomNav.itemTextColor = tint
        binding.bottomNav.setItemActiveIndicatorColor(
            ColorStateList.valueOf(Color.parseColor("#223A46"))
        )
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        binding.toolbar.setTitle(titleFor(binding.bottomNav.selectedItemId))
    }

    private fun maybeShowDisclaimer() {
        if (Prefs.disclaimerAccepted) return
        val padding = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            setText(R.string.disclaimer)
            setPadding(padding, padding, padding, padding)
            textSize = 14f
            setLineSpacing(0f, 1.15f)
        }
        val scroll = ScrollView(this).apply { addView(text) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_before_you_start))
            .setView(scroll)
            .setCancelable(false)
            .setPositiveButton(getString(R.string.ui_i_agree)) { _, _ -> Prefs.disclaimerAccepted = true }
            .setNegativeButton(getString(R.string.ui_exit)) { _, _ -> finish() }
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_favorites) {
            showBook()
            return true
        }
        if (item.itemId == R.id.action_settings) {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
            return true
        }
        if (item.itemId == R.id.action_help) {
            showHelp()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showBook() {
        val anchor: View = binding.toolbar.findViewById(R.id.action_favorites) ?: binding.toolbar
        val popup = PopupMenu(this, anchor)
        val entries = DeviceBook.list()
        if (entries.isEmpty()) {
            popup.menu.add(getString(R.string.ui_favourites_hint)).isEnabled = false
        } else {
            entries.take(12).forEach { entry ->
                val title = (if (entry.favorite) "★ " else "• ") + entry.name
                popup.menu.add(title).setOnMenuItemClickListener {
                    startActivity(
                        android.content.Intent(this, DeviceActivity::class.java)
                            .putExtra(DeviceActivity.EXTRA_ADDRESS, entry.address)
                            .putExtra(DeviceActivity.EXTRA_NAME, entry.name)
                            .putExtra(DeviceActivity.EXTRA_RAW, entry.rawHex)
                            .putExtra(DeviceActivity.EXTRA_AUTO_CONNECT, true)
                    )
                    true
                }
            }
            popup.menu.add(getString(R.string.ui_manage_favourites)).setOnMenuItemClickListener {
                manageFavorites()
                true
            }
        }
        popup.show()
    }

    private fun manageFavorites() {
        val favorites = DeviceBook.list().filter { it.favorite }
        if (favorites.isEmpty()) {
            android.widget.Toast.makeText(this, getString(R.string.ui_no_favourites), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_remove_from_favourites))
            .setItems(favorites.map { it.name }.toTypedArray()) { _, which ->
                val entry = favorites[which]
                DeviceBook.toggleFavorite(entry.address, entry.name)
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.ui_favourite_removed, entry.name),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun showHelp() {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            text = Html.fromHtml(getString(R.string.help_html), Html.FROM_HTML_MODE_COMPACT)
            setPadding(padding, padding, padding, padding)
            textSize = 14f
            setLineSpacing(0f, 1.15f)
        }
        val scroll = ScrollView(this).apply { addView(text) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_help_title))
            .setView(scroll)
            .setNeutralButton(getString(R.string.ui_how_it_works)) { _, _ ->
                startActivity(android.content.Intent(this, InfoActivity::class.java))
            }
            .setPositiveButton(getString(R.string.ui_got_it), null)
            .show()
    }

    private fun show(id: Int) {
        val tag = "tab-$id"
        val manager = supportFragmentManager
        val transaction = manager.beginTransaction()
        manager.fragments.forEach { transaction.hide(it) }
        val existing = manager.findFragmentByTag(tag)
        if (existing != null) {
            transaction.show(existing)
        } else {
            val fragment: Fragment = when (id) {
                R.id.nav_attack -> AttackFragment()
                R.id.nav_emulate -> EmulateFragment()
                R.id.nav_log -> LogFragment()
                else -> SearchFragment()
            }
            transaction.add(R.id.fragmentContainer, fragment, tag)
        }
        transaction.commit()
        binding.toolbar.setTitle(titleFor(id))
    }

    private fun titleFor(id: Int): Int = when (id) {
        R.id.nav_attack -> R.string.tab_attack
        R.id.nav_emulate -> R.string.tab_emulate
        R.id.nav_log -> R.string.tab_log
        else -> R.string.tab_scan
    }
}
