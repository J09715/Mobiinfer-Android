package com.mobiinfer.demo.market

import com.mobiinfer.demo.HexagonArch
import com.mobiinfer.demo.RamTier
import com.mobiinfer.demo.RuntimeBackend

/** Coarse product category shown as a filter chip and card badge. */
enum class MarketModelType { TEXT, MULTIMODAL, MOE, IMAGE, TTS, VIDEO }

/** Packaging family. Only [GGUF] and [TILED_MOE] use llama.cpp text weights. */
enum class MarketFormat { GGUF, TILED_MOE, IMAGE, TTS, VIDEO }

enum class MarketFileRole { MAIN, PROJECTOR, DRAFT, EXPERT, EXTRA }

data class MarketFile(
    val path: String,
    val bytes: Long,
    val sha256: String? = null,
    val optional: Boolean = false,
    val role: MarketFileRole = MarketFileRole.MAIN,
    val remotePath: String = path,
)

data class MarketSource(
    val hfRepo: String? = null,
    val msRepo: String? = null,
    val branch: String = "main",
)

/**
 * One downloadable model in the market catalog. Field names mirror the JSON
 * schema documented in `MobiInfer-模型市场方案.md` so the bundled asset index
 * and the remote Git index share a single parser.
 */
data class MarketEntry(
    val id: String,
    val title: String,
    val family: String,
    val architecture: String,
    val type: MarketModelType,
    val format: MarketFormat,
    val paramsBillion: Double,
    val quant: String,
    val backendHints: Set<RuntimeBackend>,
    val files: List<MarketFile>,
    val source: MarketSource,
    val contextDefault: Int,
    val contextMax: Int,
    val multimodal: Boolean = false,
    val thinking: Boolean = false,
    val license: String = "",
    val verifiedBy: String = "community",
    val probedAt: String? = null,
    val notes: String? = null,
    val hfDownloads: Long? = null,
    val hfLikes: Long? = null,
    val hfLastModified: String? = null,
    val builtinModelId: String? = null,
    /** Set for rows synthesized from [com.mobiinfer.demo.ScannedModelRegistry] (not from the index). */
    val localModelId: String? = null,
    val tags: List<String> = emptyList(),
    val minRamGb: Double? = null,
    val minFreeStorageGb: Double? = null,
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }

    /** Bytes that must stay resident while generating. Tiled experts are excluded. */
    val residentBytes: Long
        get() = files.filter {
            it.role == MarketFileRole.MAIN || it.role == MarketFileRole.PROJECTOR || it.role == MarketFileRole.DRAFT
        }.sumOf { it.bytes }

    val isTiled: Boolean get() = format == MarketFormat.TILED_MOE
    val isTextLike: Boolean get() = format == MarketFormat.GGUF || format == MarketFormat.TILED_MOE
    val isVerifiedFamily: Boolean get() = family.lowercase() in DeviceFitEvaluator.VERIFIED_FAMILIES
    val isBuiltin: Boolean get() = !builtinModelId.isNullOrBlank()
    val isLocalModel: Boolean get() = !localModelId.isNullOrBlank()
}

/** Everything the fit rules need to know about the current device. */
data class MarketDeviceProfile(
    val ramBytes: Long,
    val freeStorageBytes: Long,
    val availableBackends: Set<RuntimeBackend>,
    val hexagonArch: HexagonArch? = null,
    val lowVmem: Boolean = false,
    val socModel: String = "",
    val sdkInt: Int = 0,
    val abi: String = "",
) {
    val ramGb: Double get() = ramBytes / 1_000_000_000.0
    val freeStorageGb: Double get() = freeStorageBytes / 1_000_000_000.0
    val ramTier: RamTier get() = RamTier.fromBytes(ramBytes)
    val isLowRam: Boolean get() = ramTier == RamTier.RAM_LE_6G || ramTier == RamTier.RAM_8G
}

enum class MarketReasonCode {
    MEMORY_FIT,
    MEMORY_INSUFFICIENT,
    STORAGE_INSUFFICIENT,
    MIN_RAM_NOT_MET,
    QUANT_TOO_LARGE,
    NPU_TILED_VERIFIED,
    NPU_TILED_UNVERIFIED,
    BUILTIN_PACKAGE,
    GPU_ACCELERATED,
    CPU_ONLY,
    LOW_VMEM_DENSE_CAP,
    LOW_VMEM_ATTN_MOE_CAP,
    LOW_VMEM_HYBRID_CAP,
    CONTEXT_CLAMPED,
    NO_BACKEND,
    ARCH_UNSUPPORTED,
    VERIFIED_FAMILY,
    MULTIMODAL,
}

data class MarketReason(val code: MarketReasonCode, val args: List<String> = emptyList())

enum class MarketFitLevel(val rank: Int) {
    PERFECT(0), RUNNABLE(1), CPU_ONLY(2), NOT_RECOMMENDED(3)
}

data class MarketFitResult(
    val level: MarketFitLevel,
    val backend: RuntimeBackend?,
    val effectiveContext: Int,
    val score: Int,
    val reasons: List<MarketReason>,
    val warnings: List<MarketReasonCode> = emptyList(),
)

data class MarketEvaluation(val entry: MarketEntry, val fit: MarketFitResult)

/** Human-readable size formatting shared by the evaluator and the market UI. */
object MarketFormatting {
    fun bytes(value: Long): String {
        if (value <= 0L) return "0 MB"
        if (value >= 1_000_000_000L) {
            return String.format(java.util.Locale.US, "%.1f GB", value / 1_000_000_000.0)
        }
        val mb = ((value + 500_000L) / 1_000_000L).coerceAtLeast(1L)
        return "$mb MB"
    }

    fun params(billion: Double): String {
        val value = if (billion == billion.toLong().toDouble()) billion.toLong().toString()
        else String.format(java.util.Locale.US, "%.1f", billion)
        return "${value}B"
    }

    fun contextTokens(tokens: Int): String = when {
        tokens >= 1_048_576 -> "1M"
        tokens >= 1_024 -> "${tokens / 1024}K"
        else -> tokens.toString()
    }
}
