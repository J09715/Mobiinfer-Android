package com.mobiinfer.demo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfHudFormatterTest {

    private val texts = PerfHudTexts(
        generating = "Generating…",
        idle = "No turn measured yet",
        modes = mapOf(
            PerformanceMode.PERFORMANCE to "Performance",
            PerformanceMode.BALANCED to "Balanced",
            PerformanceMode.POWER_SAVER to "Power saver",
        ),
    )

    @Test
    fun rendersHeaderThroughputAndKvLines() {
        val snapshot = PerfHudSnapshot(
            backendLabel = "NPU · v75",
            mode = PerformanceMode.BALANCED,
            ttftMs = 320.0,
            prefillTokensPerSecond = 120.4,
            decodeTokensPerSecond = 18.42,
            prefillTokens = 2048,
            decodeTokens = 512,
            cachedTokens = 1800,
            kvUsedTokens = 3200,
            kvCapacityTokens = 16384,
            peakRamMb = 4200,
        )
        val text = PerfHudFormatter.format(snapshot, texts)
        assertEquals(
            listOf(
                "NPU · v75 · Balanced",
                "TTFT 320 ms · decode 18.4 tok/s · prefill 120 tok/s",
                "KV 3.2K/16.4K · hit 1.8K · RAM 4.1 GB",
            ).joinToString("\n"),
            text,
        )
    }

    @Test
    fun generatingStateOnlyShowsHeaderAndStatus() {
        val snapshot = PerfHudSnapshot(
            backendLabel = "Vulkan",
            mode = PerformanceMode.POWER_SAVER,
            generating = true,
            ttftMs = 500.0,
            decodeTokensPerSecond = 9.0,
        )
        assertEquals("Vulkan · Power saver\nGenerating…", PerfHudFormatter.format(snapshot, texts))
    }

    @Test
    fun idleStateWithBackendShowsPlaceholder() {
        val snapshot = PerfHudSnapshot(backendLabel = "CPU", mode = PerformanceMode.PERFORMANCE)
        assertEquals("CPU · Performance\nNo turn measured yet", PerfHudFormatter.format(snapshot, texts))
    }

    @Test
    fun idleStateWithoutBackendStillShowsModeAndPlaceholder() {
        assertEquals("Balanced\nNo turn measured yet", PerfHudFormatter.format(PerfHudSnapshot(), texts))
    }

    @Test
    fun headerOmitsMissingParts() {
        val snapshot = PerfHudSnapshot(
            backendLabel = null,
            mode = PerformanceMode.BALANCED,
            decodeTokensPerSecond = 5.0,
        )
        assertEquals(
            "Balanced\ndecode 5.0 tok/s",
            PerfHudFormatter.format(snapshot, texts),
        )
    }

    @Test
    fun nonFiniteAndNonPositiveMetricsAreDropped() {
        val snapshot = PerfHudSnapshot(
            ttftMs = Double.NaN,
            prefillTokensPerSecond = 0.0,
            decodeTokensPerSecond = -3.0,
        )
        assertFalse(snapshot.hasTurnMetrics)
        assertNull(PerfHudFormatter.formatThroughputLine(snapshot))
        assertNull(PerfHudFormatter.formatKvLine(snapshot))
    }

    @Test
    fun latencyFormattingSwitchesUnitsAtOneSecond() {
        assertEquals("0 ms", PerfHudFormatter.formatLatency(0.0))
        assertEquals("1 ms", PerfHudFormatter.formatLatency(0.4))
        assertEquals("320 ms", PerfHudFormatter.formatLatency(320.0))
        assertEquals("999 ms", PerfHudFormatter.formatLatency(999.9))
        assertEquals("1.24 s", PerfHudFormatter.formatLatency(1240.0))
    }

    @Test
    fun rateFormattingKeepsOneDecimalBelowHundred() {
        assertEquals("0", PerfHudFormatter.formatRate(0.0))
        assertEquals("18.4", PerfHudFormatter.formatRate(18.42))
        assertEquals("120", PerfHudFormatter.formatRate(120.4))
    }

    @Test
    fun compactTokensUsesKAndM() {
        assertEquals("0", PerfHudFormatter.compactTokens(-5))
        assertEquals("512", PerfHudFormatter.compactTokens(512))
        assertEquals("1.0K", PerfHudFormatter.compactTokens(1000))
        assertEquals("16.4K", PerfHudFormatter.compactTokens(16384))
        assertEquals("1.0M", PerfHudFormatter.compactTokens(1_048_576))
    }

    @Test
    fun memoryFormattingSwitchesAtOneGiB() {
        assertEquals("512 MB", PerfHudFormatter.formatMemoryMb(512))
        assertEquals("4.1 GB", PerfHudFormatter.formatMemoryMb(4200))
        assertTrue(PerfHudFormatter.formatKvLine(PerfHudSnapshot(peakRamMb = 0)) == null)
    }
}
