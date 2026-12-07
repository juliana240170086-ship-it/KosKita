package com.juliana.koskita

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.fragment.app.Fragment
import com.juliana.koskita.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    lateinit var binding: ActivityMainBinding

    companion object {
        const val PREFS_NAME = "koskita_theme_prefs"
        const val KEY_DARK_MODE = "is_dark_mode"
        const val EXTRA_SELECTED_CAMPUS = "extra_selected_campus"
        const val EXTRA_SELECTED_CATEGORY = "extra_selected_category"
        const val EXTRA_SEARCH_QUERY = "extra_search_query"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applySavedTheme()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        syncSystemBarsWithTheme()

        if (savedInstanceState == null) {
            val openTabExtra = getString(R.string.extra_open_tab)
            val targetTab = intent.getIntExtra(openTabExtra, -1)
            if (targetTab != -1) {
                binding.bottomNavigation.selectedItemId = targetTab
            } else {
                loadFragment(HomeFragment())
            }
        }

        binding.bottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> loadFragment(HomeFragment())
                R.id.nav_search -> loadFragment(SearchFragment())
                R.id.nav_favorite -> loadFragment(FavoriteFragment())
                R.id.nav_bill -> loadFragment(KosActivityFragment())
                R.id.nav_profile -> loadFragment(ProfileFragment())
                else -> false
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openTabExtra = getString(R.string.extra_open_tab)
        val targetTab = intent.getIntExtra(openTabExtra, -1)
        if (targetTab != -1) {
            binding.bottomNavigation.selectedItemId = targetTab
        }
    }

    fun openTab(menuItemId: Int) {
        binding.bottomNavigation.selectedItemId = menuItemId
    }

    fun openSearchWithFilter(
        campus: String = getString(R.string.see_all),
        category: String = "",
        query: String = ""
    ) {
        val args = Bundle().apply {
            putString(EXTRA_SELECTED_CAMPUS, campus)
            putString(EXTRA_SELECTED_CATEGORY, category)
            putString(EXTRA_SEARCH_QUERY, query)
        }
        val searchFragment = SearchFragment().apply {
            arguments = args
        }
        binding.bottomNavigation.selectedItemId = R.id.nav_search
        loadFragment(searchFragment)
    }

    fun toggleAppTheme() {
        val nextDark = ThemeManager.toggleTheme(this)
        AppCompatDelegate.setDefaultNightMode(
            if (nextDark) AppCompatDelegate.MODE_NIGHT_YES
            else AppCompatDelegate.MODE_NIGHT_NO
        )
        recreate()
    }

    fun isDarkModeEnabled(): Boolean {
        return ThemeManager.isDarkMode(this)
    }

    private fun applySavedTheme() {
        val isDark = ThemeManager.isDarkMode(this)
        val targetMode = if (isDark) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        AppCompatDelegate.setDefaultNightMode(targetMode)
    }

    private fun syncSystemBarsWithTheme() {
        val isDark = isDarkModeEnabled()
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !isDark
        insetsController.isAppearanceLightNavigationBars = !isDark
    }

    fun openKosLocationInMap(
        namaKos: String,
        alamatKos: String,
        latitude: Double? = null,
        longitude: Double? = null
    ) {
        val label = Uri.encode("$namaKos, $alamatKos")
        val geoUri = if (latitude != null && longitude != null && latitude != 0.0 && longitude != 0.0) {
            Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude($label)")
        } else {
            Uri.parse("geo:0,0?q=$label")
        }

        val mapIntent = Intent(Intent.ACTION_VIEW, geoUri)
        try {
            startActivity(mapIntent)
        } catch (e: ActivityNotFoundException) {
            try {
                val baseWebUrl = getString(R.string.main_maps_web_query_url)
                val webUri = Uri.parse("$baseWebUrl$label")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (ex: Exception) {
                Toast.makeText(this, getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun loadFragment(fragment: Fragment): Boolean {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        return true
    }
}