package com.juliana.koskita

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

object ThemeManager {

    fun isDarkMode(context: Context): Boolean {
        val prefsName = context.getString(R.string.theme_prefs_name)
        val keyDarkMode = context.getString(R.string.theme_key_dark_mode)
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        return prefs.getBoolean(keyDarkMode, false)
    }

    fun applySavedTheme(context: Context) {
        val targetMode = if (isDarkMode(context)) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != targetMode) {
            AppCompatDelegate.setDefaultNightMode(targetMode)
        }
    }

    fun toggleTheme(context: Context): Boolean {
        val prefsName = context.getString(R.string.theme_prefs_name)
        val keyDarkMode = context.getString(R.string.theme_key_dark_mode)
        val nextDark = !isDarkMode(context)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(keyDarkMode, nextDark)
            .apply()

        AppCompatDelegate.setDefaultNightMode(
            if (nextDark) AppCompatDelegate.MODE_NIGHT_YES
            else AppCompatDelegate.MODE_NIGHT_NO
        )
        return nextDark
    }
}