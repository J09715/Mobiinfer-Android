package com.mobiinfer.demo

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Context-length range: minimum 2K, maximum 1M, with intermediate rungs.
 */
class ContextLengthLadderTest {

    private val maxContext = ModelPrefsStore.MAX_STREAMING_CONTEXT_SIZE

    @Test
    fun minimumIs2kAndMaximumIs1m() {
        assertEquals(2_048, ModelPrefsStore.MIN_CONTEXT_SIZE)
        assertEquals(1_048_576, ModelPrefsStore.MAX_STREAMING_CONTEXT_SIZE)
        assertEquals(2_048, PrefillProgress.alignContextSize(1, 2_048, maxContext, 1_024))
        assertEquals(1_048_576, PrefillProgress.alignContextSize(9_999_999, 2_048, maxContext, 1_024))
    }

    @Test
    fun presetLadderStartsAt2kEndsAt1mAndStaysOnTheStepGrid() {
        val presets = PrefillProgress.CONTEXT_PRESETS
        assertEquals(2_048, presets.first())
        assertEquals(1_048_576, presets.last())
        assertEquals("presets must be strictly increasing", presets.sorted(), presets)
        assertEquals("presets must be unique", presets.size, presets.distinct().size)
        for (p in presets) {
            assertTrue("$p out of range", p in ModelPrefsStore.MIN_CONTEXT_SIZE..maxContext)
            assertEquals("$p must sit on the 1K grid", 0, p % ModelPrefsStore.CONTEXT_SIZE_STEP)
        }
    }

    @Test
    fun ladderFillsInIntermediateRungsBetweenPowersOfTwo() {
        val presets = PrefillProgress.CONTEXT_PRESETS
        val intermediates = listOf(
            12_288, 24_576, 49_152, 98_304, 196_608, 393_216, 786_432
        )
        for (p in intermediates) {
            assertTrue("missing intermediate preset $p", p in presets)
        }
        // No consecutive rung may jump more than 2x, so the ladder never leaves a coarse gap.
        for (i in 1 until presets.size) {
            val previous = presets[i - 1]
            val current = presets[i]
            assertTrue(
                "gap $previous -> $current too wide",
                current <= previous * 2
            )
        }
    }

    @Test
    fun presetLabelsAreCompact() {
        assertEquals("2K", PrefillProgress.formatContextPreset(2_048))
        assertEquals("4K", PrefillProgress.formatContextPreset(4_096))
        assertEquals("12K", PrefillProgress.formatContextPreset(12_288))
        assertEquals("128K", PrefillProgress.formatContextPreset(131_072))
        assertEquals("768K", PrefillProgress.formatContextPreset(786_432))
        assertEquals("1M", PrefillProgress.formatContextPreset(1_048_576))
    }

    @Test
    fun presetsForModelMaxStayWithinThatMax() {
        assertEquals(listOf(2_048, 4_096), PrefillProgress.contextPresetsFor(4_096))
        assertEquals(
            listOf(2_048, 4_096, 8_192, 12_288, 16_384),
            PrefillProgress.contextPresetsFor(16_384)
        )
        assertEquals(
            PrefillProgress.CONTEXT_PRESETS,
            PrefillProgress.contextPresetsFor(maxContext)
        )
        // Low-VMEM dense devices cap at 2K and still get exactly one preset.
        assertEquals(listOf(2_048), PrefillProgress.contextPresetsFor(2_048))
    }

    @Test
    fun sliderValueBoundsMatch2kAnd1m() {
        for (raw in listOf(0, 1, 1_024, 2_047, 2_049, 5_000, 131_072, 1_000_000, 1_048_576, 2_000_000)) {
            val aligned = PrefillProgress.alignContextSize(raw, 2_048, maxContext, 1_024)
            assertTrue("aligned=$aligned must be within [2K, 1M]", aligned in 2_048..maxContext)
            assertEquals("aligned=$aligned must sit on the 1K grid", 0, (aligned - 2_048) % 1_024)
        }
        assertEquals(1_048_576, PrefillProgress.alignContextSize(1_048_576, 2_048, maxContext, 1_024))
    }

    @Test
    fun storedValueRoundTripsAcrossTheWholeLadder() {
        val prefs = FakeSharedPreferences()
        for (preset in PrefillProgress.CONTEXT_PRESETS) {
            ModelPrefsStore.setContextSize(prefs, maxContext, preset)
            assertEquals(preset, ModelPrefsStore.getContextSize(prefs, maxContext))
        }
        // Legacy 1K values below the new floor are lifted to 2K.
        prefs.data[ModelPrefsStore.KEY_CONTEXT_SIZE] = 1_024
        assertEquals(2_048, ModelPrefsStore.getContextSize(prefs, maxContext))
        // Out-of-range or misaligned writes are rejected.
        assertTrue(runCatching { ModelPrefsStore.setContextSize(prefs, maxContext, 1_024) }.isFailure)
        assertTrue(runCatching { ModelPrefsStore.setContextSize(prefs, maxContext, 2_048 + 512) }.isFailure)
        assertTrue(runCatching { ModelPrefsStore.setContextSize(prefs, maxContext, maxContext + 1_024) }.isFailure)
    }

    @Test
    fun streamingTierStartsAbove128k() {
        assertFalse(PrefillProgress.usesStreamingKvOffload(131_072))
        assertTrue(PrefillProgress.usesStreamingKvOffload(196_608))
        assertTrue(PrefillProgress.usesStreamingKvOffload(1_048_576))
        assertFalse(PrefillProgress.isUltraLongContext(32_768))
        assertTrue(PrefillProgress.isUltraLongContext(49_152))
    }

    private class FakeSharedPreferences : SharedPreferences {
        val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && data.containsKey(key)) data[key] as? String else defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (key != null && data.containsKey(key)) data[key] as? MutableSet<String> else defValues
        override fun getInt(key: String?, defValue: Int): Int =
            if (key != null && data.containsKey(key)) (data[key] as? Int) ?: defValue else defValue
        override fun getLong(key: String?, defValue: Long): Long =
            if (key != null && data.containsKey(key)) (data[key] as? Long) ?: defValue else defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            if (key != null && data.containsKey(key)) (data[key] as? Float) ?: defValue else defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key != null && data.containsKey(key)) (data[key] as? Boolean) ?: defValue else defValue
        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) { if (value == null) removals += key else updates[key] = value }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) { if (values == null) removals += key else updates[key] = LinkedHashSet(values) }
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals += key
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                data.putAll(updates)
                updates.clear(); removals.clear(); clearAll = false
            }
        }
    }
}
