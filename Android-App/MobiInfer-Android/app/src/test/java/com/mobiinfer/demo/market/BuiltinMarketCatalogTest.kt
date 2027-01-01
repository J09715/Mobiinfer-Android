package com.mobiinfer.demo.market

import com.mobiinfer.demo.HexagonArch
import com.mobiinfer.demo.RuntimeBackend
import com.mobiinfer.demo.model.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The market's built-in layer is synthesized from [ModelCatalog]; these tests
 * pin the contract: every non-retired variant is listed with a resolvable
 * builtinModelId, NPU-capable packages keep their NPU hint, and image/video
 * rows carry realistic sizes including shared accessories.
 */
class BuiltinMarketCatalogTest {

    private val entries: List<MarketEntry> = BuiltinMarketCatalog.entries()
    private val byId: Map<String, MarketEntry> = entries.associateBy { it.id }

    @Test
    fun everyNonRetiredVariantIsListedWithResolvableBuiltinId() {
        assertTrue("expected a substantial built-in catalog", entries.size >= 24)
        val ids = entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (entry in entries) {
            val id = entry.builtinModelId
            assertNotNull("missing builtinModelId: ${entry.id}", id)
            assertTrue("unknown catalog id $id", id != null && ModelCatalog[id] != null)
        }
        for (variant in ModelCatalog.variants.filter { !it.retired }) {
            assertTrue("missing market entry for ${variant.id}", variant.id in ids)
        }
    }

    @Test
    fun npuModelsAcrossAllTypesArePresent() {
        for (id in listOf(
            "qwen4-35b-a3b-iq2-nl-g16",
            "qwen35-35b-a3b-q2k",
            "sage-a1.5",
            "qwen3-30b-a3b",
            "qwen3-vl-4b-instruct",
            "minicpm5-15b-a2.5b-q40",
            "minicpm-v-4_7",
            "minicpm-o-5_5-iq3-nl-g16",
            "sd-moss-image-q4",
            "sd-krea2-turbo-q4",
            "sd-minimax-h3-pi15-q4",
        )) {
            assertTrue("missing market entry for $id", byId.containsKey(id))
        }
        val types = entries.map { it.type }.toSet()
        assertTrue(MarketModelType.MOE in types)
        assertTrue(MarketModelType.MULTIMODAL in types)
        assertTrue(MarketModelType.IMAGE in types)
        assertTrue(MarketModelType.VIDEO in types)
    }

    @Test
    fun tiledAndImageVideoEntriesKeepNpuHint() {
        for (entry in entries) {
            if (entry.format == MarketFormat.TILED_MOE ||
                entry.format == MarketFormat.IMAGE || entry.format == MarketFormat.VIDEO
            ) {
                assertTrue("NPU hint missing for ${entry.id}", BuiltinMarketCatalog.isNpuCapable(entry))
            }
        }
    }

    @Test
    fun imageAndVideoEntriesCarryRealisticSizes() {
        val krea = byId.getValue("sd-krea2-turbo-q4")
        assertEquals(MarketModelType.IMAGE, krea.type)
        assertEquals(MarketFormat.IMAGE, krea.format)
        // Main weights + shared Qwen3-VL encoder + VAE.
        assertTrue("krea totalBytes too small: ${krea.totalBytes}", krea.totalBytes > 7_000_000_000L)
        val h3 = byId.getValue("sd-minimax-h3-pi15-q4")
        assertEquals(MarketModelType.VIDEO, h3.type)
        assertEquals(MarketFormat.VIDEO, h3.format)
        // Main weights + encoder + video/audio VAE + CLIP + vision + adapter.
        assertTrue("h3 totalBytes too small: ${h3.totalBytes}", h3.totalBytes > 20_000_000_000L)
    }

    @Test
    fun mixedVariantsAdvertiseEveryPackageBackend() {
        val qwen4 = byId.getValue("qwen4-35b-a3b-iq2-nl-g16")
        assertTrue(RuntimeBackend.NPU_HEXAGON in qwen4.backendHints)
        assertTrue(RuntimeBackend.GPU_VULKAN in qwen4.backendHints)
        val portable = byId.getValue("qwen3-vl-4b-instruct")
        assertEquals(
            setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            portable.backendHints,
        )
    }

    @Test
    fun minRamAndStorageFloorsScaleWithSize() {
        for (entry in entries) {
            if (entry.totalBytes > 0L) {
                val floor = entry.minFreeStorageGb
                assertNotNull("missing minFreeStorageGb for ${entry.id}", floor)
                assertTrue("storage floor too low for ${entry.id}", floor != null && floor * 1e9 >= entry.totalBytes)
            }
        }
    }

    @Test
    fun synthesizedTiledMoeEvaluatesAsPerfectNpuFit() {
        val profile = MarketDeviceProfile(
            ramBytes = 12_000_000_000L,
            freeStorageBytes = 100_000_000_000L,
            availableBackends = setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            hexagonArch = HexagonArch.V75,
            lowVmem = true,
            socModel = "SM8650",
        )
        val entry = byId.getValue("qwen35-35b-a3b")
        val result = DeviceFitEvaluator.evaluate(profile, entry)
        assertEquals(RuntimeBackend.NPU_HEXAGON, result.backend)
        assertEquals(MarketFitLevel.PERFECT, result.level)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.BUILTIN_PACKAGE })
    }
}
