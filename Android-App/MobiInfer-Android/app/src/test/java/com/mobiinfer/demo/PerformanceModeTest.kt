package com.mobiinfer.demo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceModeTest {

    @Test
    fun fromIdFallsBackToBalancedOnNullUnknownOrCorrupt() {
        assertEquals(PerformanceMode.BALANCED, PerformanceMode.fromId(null))
        assertEquals(PerformanceMode.BALANCED, PerformanceMode.fromId(""))
        assertEquals(PerformanceMode.BALANCED, PerformanceMode.fromId("turbo"))
        assertEquals(PerformanceMode.BALANCED, PerformanceMode.fromId("BALANCED"))
    }

    @Test
    fun fromIdRoundTripsEveryMode() {
        for (mode in PerformanceMode.entries) {
            assertEquals(mode, PerformanceMode.fromId(mode.id))
        }
    }

    @Test
    fun performanceProfileFavoursLatency() {
        val tuning = PerformanceTuning.resolve(PerformanceMode.PERFORMANCE)
        assertEquals(PerformanceTuning.PERFORMANCE_RENDER_INTERVAL_MS, tuning.streamRenderIntervalMs)
        assertEquals(PerformanceTuning.PERFORMANCE_TARGET_NANOS, tuning.adpfTargetDurationNanos)
        assertFalse(tuning.preferPowerEfficiency)
    }

    @Test
    fun balancedProfileMatchesLegacyStreamingCadence() {
        val tuning = PerformanceTuning.resolve(PerformanceMode.BALANCED)
        assertEquals(StreamRenderPacer.DEFAULT_INTERVAL_MS, tuning.streamRenderIntervalMs)
        assertEquals(PerformanceTuning.BALANCED_TARGET_NANOS, tuning.adpfTargetDurationNanos)
        assertFalse(tuning.preferPowerEfficiency)
    }

    @Test
    fun powerSaverProfileCoalescesHardAndAsksForEfficiency() {
        val tuning = PerformanceTuning.resolve(PerformanceMode.POWER_SAVER)
        assertEquals(PerformanceTuning.POWER_SAVER_RENDER_INTERVAL_MS, tuning.streamRenderIntervalMs)
        assertEquals(PerformanceTuning.POWER_SAVER_TARGET_NANOS, tuning.adpfTargetDurationNanos)
        assertTrue(tuning.preferPowerEfficiency)
    }

    @Test
    fun lowRamCoalescesHarderInPerformanceAndBalanced() {
        val perfLow = PerformanceTuning.resolve(PerformanceMode.PERFORMANCE, lowRam = true)
        assertEquals(PerformanceTuning.BALANCED_RENDER_INTERVAL_MS, perfLow.streamRenderIntervalMs)
        // Low RAM only slows the cadence; the target duration stays the profile's.
        assertEquals(PerformanceTuning.PERFORMANCE_TARGET_NANOS, perfLow.adpfTargetDurationNanos)

        val balancedLow = PerformanceTuning.resolve(PerformanceMode.BALANCED, lowRam = true)
        assertEquals(PerformanceTuning.LOW_RAM_RENDER_INTERVAL_MS, balancedLow.streamRenderIntervalMs)

        val saverLow = PerformanceTuning.resolve(PerformanceMode.POWER_SAVER, lowRam = true)
        assertEquals(PerformanceTuning.POWER_SAVER_RENDER_INTERVAL_MS, saverLow.streamRenderIntervalMs)
    }

    @Test
    fun thermalThrottlingOverridesEveryProfile() {
        for (mode in PerformanceMode.entries) {
            val tuning = PerformanceTuning.resolve(mode, thermalThrottled = true)
            assertTrue("$mode must ask for efficiency when hot", tuning.preferPowerEfficiency)
            assertTrue(
                "$mode cadence must slow down when hot",
                tuning.streamRenderIntervalMs >= PerformanceTuning.THERMAL_RENDER_INTERVAL_MS,
            )
            assertTrue(tuning.streamRenderIntervalMs <= PerformanceTuning.MAX_STREAM_RENDER_INTERVAL_MS)
        }
    }

    @Test
    fun everyProfileStaysInsideThePacerClampBand() {
        for (mode in PerformanceMode.entries) {
            for (lowRam in listOf(false, true)) {
                for (thermal in listOf(false, true)) {
                    val tuning = PerformanceTuning.resolve(mode, lowRam, thermal)
                    assertTrue(tuning.streamRenderIntervalMs >= StreamRenderPacer.MIN_INTERVAL_MS)
                    assertTrue(tuning.streamRenderIntervalMs <= StreamRenderPacer.MAX_INTERVAL_MS)
                    assertTrue(tuning.adpfTargetDurationNanos > 0L)
                }
            }
        }
    }
}
