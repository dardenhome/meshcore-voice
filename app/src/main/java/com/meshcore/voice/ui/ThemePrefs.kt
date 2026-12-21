package com.meshcore.voice.ui

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** The light/dark choice. Not a secret, so it lives in plain preferences, not the encrypted store. */
object ThemePrefs {
    private const val FILE = "ui"
    private const val KEY = "night_mode"

    fun load(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

    fun save(context: Context, mode: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY, mode).apply()
    }

    fun apply(context: Context) = AppCompatDelegate.setDefaultNightMode(load(context))
}
