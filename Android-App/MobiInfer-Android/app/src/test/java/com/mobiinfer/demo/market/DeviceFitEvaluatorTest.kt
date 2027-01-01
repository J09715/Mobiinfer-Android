package com.mobiinfer.demo.market

import com.mobiinfer.demo.HexagonArch
import com.mobiinfer.demo.ModelPrefsStore
import com.mobiinfer.demo.RuntimeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFitEvaluatorTest {

    private fun profile(
        ramGb: Double = 12.0,
        freeGb: Double = 100.0,
        backends: Set<RuntimeBackend> = setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
        lowVmem: Boolean = true,
    ) = MarketDeviceProfile(
        ramBytes = (ramGb * 1_000_000_000.0).toLong(),
        freeStorageBytes = (freeGb * 1_000_000_000.0).toLong(),
        availableBackends = backends,
        hexagonArch = HexagonArch.V75,
        lowVmem = lowVmem,
        socModel = "SM8650",
    )

    private fun entry(
        id: String = "test",
        family: String = "qwen35moe",
        architecture: String = family,
        type: MarketModelType = MarketModelType.MOE,
        format: MarketFormat = MarketFormat.TILED_MOE,
        params: Double = 35.0,
        quant: String = "Q3_K_M",
        hints: Set<RuntimeBackend> = setOf(RuntimeBackend.NPU_HEXAGON),
        files: List<MarketFile> = listOf(
            MarketFile("main.gguf", 4_600_000_000L, role = MarketFileRole.MAIN),
            MarketFile("experts/layer_00.bin", 13_600_000_000L, role = MarketFileRole.EXPERT),
        ),
        contextDefault: Int = 32_768,
        contextMax: Int = 131_072,
        builtinModelId: String? = null,
        minRamGb: Double? = null,
        minFreeStorageGb: Double? = null,
    ) = MarketEntry(
        id = id,
        title = id,
        family = family,
        architecture = architecture,
        type = type,
        format = format,
        paramsBillion = params,
        quant = quant,
        backendHints = hints,
        files = files,
        source = MarketSource(hfRepo = "example/$id"),
        contextDefault = contextDefault,
        contextMax = contextMax,
        license = "apache-2.0",
        builtinModelId = builtinModelId,
        minRamGb = minRamGb,
        minFreeStorageGb = minFreeStorageGb,
    )

    @Test
    fun builtinHybridMoEIsPerfectFitOnNpu() {
        val result = DeviceFitEvaluator.evaluate(
            profile(),
            entry(builtinModelId = "qwen35-35b-a3b-q3km"),
        )
        assertEquals(MarketFitLevel.PERFECT, result.level)
        assertEquals(RuntimeBackend.NPU_HEXAGON, result.backend)
        assertEquals(32_768, result.effectiveContext)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.BUILTIN_PACKAGE })
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun lowVmemClampsHybridMoEContextTo32K() {
        val result = DeviceFitEvaluator.evaluate(
            profile(),
            entry(contextDefault = 131_072, contextMax = 131_072, builtinModelId = "qwen4-35b"),
        )
        assertEquals(ModelPrefsStore.MAX_LOW_VMEM_HYBRID_CONTEXT_SIZE, result.effectiveContext)
        assertTrue(result.warnings.contains(MarketReasonCode.LOW_VMEM_HYBRID_CAP))
        assertTrue(result.reasons.any {
            it.code == MarketReasonCode.LOW_VMEM_HYBRID_CAP && it.args == listOf("32K")
        })
    }

    @Test
    fun lowVmemClampsAttentionMoETo16KAnd8KOnLowRam() {
        val base = entry(
            family = "qwen3moe",
            type = MarketModelType.MOE,
            contextDefault = 32_768,
            contextMax = 32_768,
            builtinModelId = "qwen3-30b-a3b",
        )
        val twelve = DeviceFitEvaluator.evaluate(profile(ramGb = 12.0), base)
        assertEquals(ModelPrefsStore.MAX_LOW_VMEM_ATTN_CONTEXT_SIZE, twelve.effectiveContext)
        val eight = DeviceFitEvaluator.evaluate(profile(ramGb = 8.0), base)
        assertEquals(ModelPrefsStore.MAX_LOW_VMEM_ATTN_LOW_RAM_CONTEXT_SIZE, eight.effectiveContext)
    }

    @Test
    fun lowVmemClampsDenseNpuModelTo2K() {
        val result = DeviceFitEvaluator.evaluate(
            profile(),
            entry(
                family = "qwen3vl",
                type = MarketModelType.MULTIMODAL,
                format = MarketFormat.GGUF,
                params = 4.0,
                quant = "Q4_K_M",
                hints = setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
                files = listOf(MarketFile("Qwen3VL-4B-Q4_K_M.gguf", 2_500_000_000L)),
                contextDefault = 8192,
                contextMax = 32_768,
                builtinModelId = "qwen3-vl-4b-instruct",
            ),
        )
        assertEquals(ModelPrefsStore.MAX_LOW_VMEM_DENSE_CONTEXT_SIZE, result.effectiveContext)
        assertTrue(result.warnings.contains(MarketReasonCode.LOW_VMEM_DENSE_CAP))
    }

    @Test
    fun denseGgufKeepsNpuCandidateAndPrefersNpu() {
        val gguf = entry(
            family = "qwen35",
            type = MarketModelType.TEXT,
            format = MarketFormat.GGUF,
            params = 4.0,
            quant = "Q4_K_M",
            hints = setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("Qwen3.5-4B-Q4_K_M.gguf", 2_600_000_000L)),
            contextDefault = 8192,
            contextMax = 32_768,
        )
        assertTrue(RuntimeBackend.NPU_HEXAGON in DeviceFitEvaluator.declaredBackends(gguf))
        val result = DeviceFitEvaluator.evaluate(profile(), gguf)
        assertEquals(RuntimeBackend.NPU_HEXAGON, result.backend)
        assertEquals(MarketFitLevel.RUNNABLE, result.level)
        // Non-builtin dense GGUF is an unverified NPU candidate and low-VMEM
        // devices cap dense context.
        assertTrue(result.warnings.contains(MarketReasonCode.NPU_TILED_UNVERIFIED))
        assertTrue(result.warnings.contains(MarketReasonCode.LOW_VMEM_DENSE_CAP))
    }

    @Test
    fun plainMoeGgufNeverUsesNpuAndRunsOnGpu() {
        val gguf = entry(
            family = "qwen2moe",
            type = MarketModelType.MOE,
            format = MarketFormat.GGUF,
            params = 7.0,
            quant = "Q4_K_M",
            hints = setOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("Qwen2-MoE-7B-Q4_K_M.gguf", 4_700_000_000L)),
            contextDefault = 8_192,
            contextMax = 32_768,
        )
        assertFalse(RuntimeBackend.NPU_HEXAGON in DeviceFitEvaluator.declaredBackends(gguf))
        val result = DeviceFitEvaluator.evaluate(profile(), gguf)
        assertEquals(RuntimeBackend.GPU_VULKAN, result.backend)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.GPU_ACCELERATED })
    }

    @Test
    fun cpuOnlyDeviceFallsBackToCpuFitLevel() {
        val gguf = entry(
            family = "qwen35",
            type = MarketModelType.TEXT,
            format = MarketFormat.GGUF,
            params = 4.0,
            quant = "Q4_K_M",
            hints = setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("Qwen3.5-4B-Q4_K_M.gguf", 2_600_000_000L)),
            contextDefault = 8192,
            contextMax = 32_768,
        )
        val result = DeviceFitEvaluator.evaluate(
            profile(backends = setOf(RuntimeBackend.CPU)),
            gguf,
        )
        assertEquals(MarketFitLevel.CPU_ONLY, result.level)
        assertEquals(RuntimeBackend.CPU, result.backend)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.CPU_ONLY })
    }

    @Test
    fun thirdPartyTiledBundleKeepsNpuAndGetsPerfectForVerifiedFamily() {
        val tiled = entry(
            family = "qwen35moe",
            format = MarketFormat.TILED_MOE,
            builtinModelId = null,
        )
        assertEquals(
            setOf(RuntimeBackend.NPU_HEXAGON),
            DeviceFitEvaluator.declaredBackends(tiled),
        )
        val result = DeviceFitEvaluator.evaluate(profile(), tiled)
        assertEquals(MarketFitLevel.PERFECT, result.level)
        assertEquals(RuntimeBackend.NPU_HEXAGON, result.backend)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.NPU_TILED_VERIFIED })
    }

    @Test
    fun missingBackendIsNotRecommended() {
        val npuOnly = entry(builtinModelId = "qwen35-35b-a3b-q3km")
        val result = DeviceFitEvaluator.evaluate(
            profile(backends = setOf(RuntimeBackend.CPU)),
            npuOnly,
        )
        assertEquals(MarketFitLevel.NOT_RECOMMENDED, result.level)
        assertNull(result.backend)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.NO_BACKEND })
    }

    @Test
    fun oversizedModelIsRejectedForMemoryOrQuant() {
        val big = entry(
            family = "llama",
            type = MarketModelType.TEXT,
            format = MarketFormat.GGUF,
            params = 70.0,
            quant = "Q2_K",
            hints = setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("Llama-70B-Q2_K.gguf", 42_000_000_000L)),
            contextDefault = 8192,
            contextMax = 32_768,
            minRamGb = 48.0,
        )
        val result = DeviceFitEvaluator.evaluate(profile(), big)
        assertEquals(MarketFitLevel.NOT_RECOMMENDED, result.level)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.MEMORY_INSUFFICIENT })

        val q4 = big.copy(quant = "Q4_K_M")
        val quantResult = DeviceFitEvaluator.evaluate(profile(), q4)
        assertTrue(quantResult.reasons.any { it.code == MarketReasonCode.QUANT_TOO_LARGE })
    }

    @Test
    fun insufficientStorageIsNotRecommended() {
        val result = DeviceFitEvaluator.evaluate(
            profile(freeGb = 5.0),
            entry(builtinModelId = "qwen35-35b-a3b-q3km"),
        )
        assertEquals(MarketFitLevel.NOT_RECOMMENDED, result.level)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.STORAGE_INSUFFICIENT })
    }

    @Test
    fun rankSortsPerfectThenRunnableThenRejected() {
        val perfect = entry(id = "perfect", builtinModelId = "qwen35-35b-a3b-q3km")
        val runnable = entry(
            id = "runnable",
            family = "qwen35",
            type = MarketModelType.TEXT,
            format = MarketFormat.GGUF,
            params = 4.0,
            quant = "Q4_K_M",
            hints = setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("qwen.gguf", 2_600_000_000L)),
        )
        val rejected = entry(
            id = "rejected",
            family = "llama",
            type = MarketModelType.TEXT,
            format = MarketFormat.GGUF,
            params = 70.0,
            quant = "Q2_K",
            hints = setOf(RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU),
            files = listOf(MarketFile("llama.gguf", 42_000_000_000L)),
        )
        val ranked = DeviceFitEvaluator.rank(profile(), listOf(rejected, runnable, perfect))
        assertEquals(listOf("perfect", "runnable", "rejected"), ranked.map { it.entry.id })
    }

    @Test
    fun unavailableArchitectureIsRejected() {
        val bad = entry(family = "unknown", architecture = "unknown", type = MarketModelType.TEXT, format = MarketFormat.GGUF)
        val result = DeviceFitEvaluator.evaluate(profile(), bad)
        assertEquals(MarketFitLevel.NOT_RECOMMENDED, result.level)
        assertTrue(result.reasons.any { it.code == MarketReasonCode.ARCH_UNSUPPORTED })
    }
}
