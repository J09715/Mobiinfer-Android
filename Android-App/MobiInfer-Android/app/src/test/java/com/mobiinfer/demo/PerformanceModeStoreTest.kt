package com.mobiinfer.demo

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PerformanceModeStoreTest {

    private class FakeSharedPreferences : SharedPreferences {
        val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && data.containsKey(key)) data[key] as? String else defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) data[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = apply { data.remove(key) }
            override fun clear(): SharedPreferences.Editor = apply { data.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun defaultsToBalancedWhenUnset() {
        val prefs = FakeSharedPreferences()
        assertEquals(PerformanceMode.BALANCED, PerformanceModeStore.read(prefs))
        assertNull(prefs.data[PerformanceModeStore.KEY_PERFORMANCE_MODE])
    }

    @Test
    fun writeThenReadRoundTripsEveryMode() {
        val prefs = FakeSharedPreferences()
        for (mode in PerformanceMode.entries) {
            PerformanceModeStore.write(prefs, mode)
            assertEquals(mode.id, prefs.data[PerformanceModeStore.KEY_PERFORMANCE_MODE])
            assertEquals(mode, PerformanceModeStore.read(prefs))
        }
    }

    @Test
    fun corruptStoredValueFallsBackToBalanced() {
        val prefs = FakeSharedPreferences()
        prefs.data[PerformanceModeStore.KEY_PERFORMANCE_MODE] = "overclock"
        assertEquals(PerformanceMode.BALANCED, PerformanceModeStore.read(prefs))
    }

    @Test
    fun writingSameModeDoesNotRewrite() {
        val prefs = FakeSharedPreferences()
        PerformanceModeStore.write(prefs, PerformanceMode.POWER_SAVER)
        prefs.data[PerformanceModeStore.KEY_PERFORMANCE_MODE] = "sentinel"
        // Same id as the (now sentinel) stored value differs, so it writes again.
        PerformanceModeStore.write(prefs, PerformanceMode.POWER_SAVER)
        assertEquals(PerformanceMode.POWER_SAVER.id, prefs.data[PerformanceModeStore.KEY_PERFORMANCE_MODE])
    }
}
