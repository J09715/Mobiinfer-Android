package com.mobiinfer.demo

import android.content.Context
import android.content.SharedPreferences

/** Persists the single [PerformanceMode] selection in the shared app preferences. */
object PerformanceModeStore {
    const val KEY_PERFORMANCE_MODE = "performance_mode"

    fun read(preferences: SharedPreferences): PerformanceMode =
        PerformanceMode.fromId(preferences.getString(KEY_PERFORMANCE_MODE, null))

    fun write(preferences: SharedPreferences, mode: PerformanceMode) {
        if (preferences.getString(KEY_PERFORMANCE_MODE, null) == mode.id) return
        preferences.edit().putString(KEY_PERFORMANCE_MODE, mode.id).apply()
    }

    fun read(context: Context): PerformanceMode = read(ModelPrefsStore.prefs(context))

    fun write(context: Context, mode: PerformanceMode) = write(ModelPrefsStore.prefs(context), mode)
}
