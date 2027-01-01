package com.mobiinfer.demo.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketCatalogPolicyTest {

    @Test
    fun mergeKeepsBundledOrderAndOverridesById() {
        val bundled = listOf(entry("a", "Bundled A"), entry("b", "Bundled B"))
        val remote = listOf(entry("b", "Remote B"), entry("c", "Remote C"))
        val probed = listOf(entry("c", "Probed C"))
        val merged = MarketCatalogMerger.merge(bundled, remote, probed)
        assertEquals(listOf("a", "b", "c"), merged.map { it.id })
        assertEquals("Bundled A", merged[0].title)
        assertEquals("Remote B", merged[1].title)
        assertEquals("Probed C", merged[2].title)
    }

    @Test
    fun mergeDropsRemoteRowsClaimingBuiltinIds() {
        val stale = entry("krea2-turbo-q4", "Stale Krea").copy(builtinModelId = "krea2-turbo-q4")
        val synthesized = listOf(entry("sd-krea2-turbo-q4", "Synth Krea"))
        val merged = MarketCatalogMerger.merge(synthesized, listOf(stale))
        assertEquals(listOf("sd-krea2-turbo-q4"), merged.map { it.id })
    }

    @Test
    fun indexTtlAndProbeIntervalDriveRefreshDecisions() {
        val now = 1_000_000_000_000L
        assertTrue(MarketCachePolicy.shouldRefreshIndex(0L, now))
        assertFalse(MarketCachePolicy.shouldRefreshIndex(now - 1_000L, now))
        assertTrue(MarketCachePolicy.shouldRefreshIndex(now - MarketCachePolicy.INDEX_TTL_MS - 1L, now))
        assertTrue(MarketCachePolicy.shouldRefreshIndex(now, now, force = true))

        assertTrue(MarketCachePolicy.shouldProbe(0L, now))
        assertFalse(MarketCachePolicy.shouldProbe(now - 1_000L, now))
        assertTrue(MarketCachePolicy.shouldProbe(now - MarketCachePolicy.PROBE_INTERVAL_MS - 1L, now))
        assertTrue(MarketCachePolicy.shouldProbe(now, now, force = true))
    }

    @Test
    fun staleProbeFollowsTtl() {
        val now = 1_000_000_000_000L
        assertTrue(MarketCachePolicy.isStaleProbe(0L, now))
        assertFalse(MarketCachePolicy.isStaleProbe(now - 1_000L, now))
        assertTrue(MarketCachePolicy.isStaleProbe(now - MarketCachePolicy.PROBE_TTL_MS, now))
    }

    @Test
    fun networkPolicyRespectsWifiOnlyUnlessForced() {
        assertFalse(MarketCachePolicy.allowNetwork(unmetered = false, wifiOnly = true, force = false))
        assertTrue(MarketCachePolicy.allowNetwork(unmetered = true, wifiOnly = true, force = false))
        assertTrue(MarketCachePolicy.allowNetwork(unmetered = false, wifiOnly = true, force = true))
        assertTrue(MarketCachePolicy.allowNetwork(unmetered = false, wifiOnly = false, force = false))
    }

    @Test
    fun formattingProducesStableLabels() {
        assertEquals("0 MB", MarketFormatting.bytes(0L))
        assertEquals("512 MB", MarketFormatting.bytes(512_000_000L))
        assertEquals("4.6 GB", MarketFormatting.bytes(4_600_000_000L))
        assertEquals("35B", MarketFormatting.params(35.0))
        assertEquals("0.5B", MarketFormatting.params(0.5))
        assertEquals("2K", MarketFormatting.contextTokens(2048))
        assertEquals("1M", MarketFormatting.contextTokens(1_048_576))
        assertEquals("8K", MarketFormatting.contextTokens(8192))
    }

    private fun entry(id: String, title: String) = MarketEntry(
        id = id,
        title = title,
        family = "qwen35",
        architecture = "qwen35",
        type = MarketModelType.TEXT,
        format = MarketFormat.GGUF,
        paramsBillion = 4.0,
        quant = "Q4_K_M",
        backendHints = setOf(com.mobiinfer.demo.RuntimeBackend.GPU_VULKAN),
        files = listOf(MarketFile("$id.gguf", 2_600_000_000L)),
        source = MarketSource(hfRepo = "example/$id"),
        contextDefault = 8192,
        contextMax = 32_768,
        license = "apache-2.0",
    )
}
