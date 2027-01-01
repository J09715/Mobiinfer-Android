package com.mobiinfer.demo.market

import com.mobiinfer.demo.ModelPrefsStore
import com.mobiinfer.demo.RamTier
import com.mobiinfer.demo.RuntimeBackend
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Pure device-fit rule engine: device profile + market entry -> fit level,
 * effective backend/context, score and human-readable reasons.
 *
 * Rule ids (H1-H7) match section 4.2 of `MobiInfer-模型市场方案.md`.
 */
object DeviceFitEvaluator {
    const val RAM_HEADROOM = 0.8
    const val STORAGE_HEADROOM = 0.7

    /** Families that ship in the built-in catalog and are validated on device. */
    val VERIFIED_FAMILIES: Set<String> = setOf(
        "qwen4", "qwen4exp", "qwen35", "qwen35moe", "qwen3", "qwen3moe", "qwen3next",
        "qwen3vl", "qwen3vlmoe", "qwen2", "qwen2moe", "qwen2vl", "minicpm", "minicpm3",
        "minicpm4", "minicpm5_moe", "llama", "gemma3",
    )

    private val HYBRID_GDN_FAMILIES = setOf("qwen35", "qwen35moe", "qwen4", "qwen4exp", "qwen3next")
    private val LOW_PRECISION_QUANT = Regex("(?i)^(IQ[23]|Q[23]|TQ[12])")

    fun evaluate(profile: MarketDeviceProfile, entry: MarketEntry): MarketFitResult {
        val warnings = ArrayList<MarketReasonCode>()
        val reasons = ArrayList<MarketReason>()

        // H1: architecture support (text/MoE weights only). Built-in entries are
        // defined by this app's catalog and always load in this build, so the
        // bundled llama.cpp arch table is not consulted for them.
        if (!entry.isBuiltin && entry.isTextLike && !MarketArchitectures.isGenerative(entry.architecture)) {
            return MarketFitResult(
                level = MarketFitLevel.NOT_RECOMMENDED,
                backend = null,
                effectiveContext = 0,
                score = 0,
                reasons = listOf(MarketReason(MarketReasonCode.ARCH_UNSUPPORTED, listOf(entry.architecture))),
                warnings = listOf(MarketReasonCode.ARCH_UNSUPPORTED),
            )
        }

        // H2/H3: NPU is only offered for tiled packages or verified built-in bundles.
        val declared = declaredBackends(entry)
        val usable = declared intersect profile.availableBackends
        if (usable.isEmpty()) {
            return MarketFitResult(
                level = MarketFitLevel.NOT_RECOMMENDED,
                backend = null,
                effectiveContext = 0,
                score = 0,
                reasons = listOf(
                    MarketReason(
                        MarketReasonCode.NO_BACKEND,
                        listOf(declared.sortedBy { it.ordinal }.joinToString("/") { it.badge }),
                    )
                ),
                warnings = listOf(MarketReasonCode.NO_BACKEND),
            )
        }
        val backend = pickBackend(usable)

        // H4/H6: resident memory and quant/RAM matching.
        val resident = entry.residentBytes
        val memoryLimit = (profile.ramBytes * RAM_HEADROOM).toLong()
        val minRamNotMet = entry.minRamGb != null && profile.ramGb < entry.minRamGb
        val memoryInsufficient = resident > memoryLimit
        val quantTooLarge = entry.format == MarketFormat.GGUF &&
            profile.ramTier <= RamTier.RAM_12G &&
            entry.paramsBillion >= 20.0 &&
            !LOW_PRECISION_QUANT.containsMatchIn(entry.quant)
        if (minRamNotMet || memoryInsufficient || quantTooLarge) {
            val reason = when {
                quantTooLarge -> MarketReason(
                    MarketReasonCode.QUANT_TOO_LARGE,
                    listOf(entry.quant, String.format(java.util.Locale.US, "%.0f GB", profile.ramGb)),
                )
                memoryInsufficient -> MarketReason(
                    MarketReasonCode.MEMORY_INSUFFICIENT,
                    listOf(MarketFormatting.bytes(resident), MarketFormatting.bytes(memoryLimit)),
                )
                else -> MarketReason(
                    MarketReasonCode.MIN_RAM_NOT_MET,
                    listOf(String.format(java.util.Locale.US, "%.0f GB", entry.minRamGb ?: 0.0)),
                )
            }
            return MarketFitResult(
                level = MarketFitLevel.NOT_RECOMMENDED,
                backend = backend,
                effectiveContext = 0,
                score = 0,
                reasons = listOf(reason),
                warnings = listOf(reason.code),
            )
        }

        // H5: storage headroom (download staging + safety margin).
        val storageLimit = (profile.freeStorageBytes * STORAGE_HEADROOM).toLong()
        val totalBytes = entry.totalBytes
        val minFreeNotMet = entry.minFreeStorageGb != null && profile.freeStorageGb < entry.minFreeStorageGb
        if (totalBytes > storageLimit || minFreeNotMet) {
            return MarketFitResult(
                level = MarketFitLevel.NOT_RECOMMENDED,
                backend = backend,
                effectiveContext = 0,
                score = 0,
                reasons = listOf(
                    MarketReason(
                        MarketReasonCode.STORAGE_INSUFFICIENT,
                        listOf(MarketFormatting.bytes(totalBytes), MarketFormatting.bytes(profile.freeStorageBytes)),
                    )
                ),
                warnings = listOf(MarketReasonCode.STORAGE_INSUFFICIENT),
            )
        }

        // H7: effective context size.
        val ramCap = RamTier.longContextCapForMb(profile.ramBytes / 1_000_000L)
        var context = minOf(entry.contextDefault, entry.contextMax, ramCap)
        if (profile.lowVmem && backend == RuntimeBackend.NPU_HEXAGON && entry.isTextLike) {
            val (lowVmemCap, code) = lowVmemCapAndReason(profile, entry)
            if (lowVmemCap < context) {
                context = lowVmemCap
                warnings += code
                reasons += MarketReason(code, listOf(MarketFormatting.contextTokens(lowVmemCap)))
            }
        }
        if (context < minOf(entry.contextDefault, entry.contextMax) &&
            warnings.none { it == MarketReasonCode.LOW_VMEM_DENSE_CAP ||
                it == MarketReasonCode.LOW_VMEM_ATTN_MOE_CAP || it == MarketReasonCode.LOW_VMEM_HYBRID_CAP }
        ) {
            warnings += MarketReasonCode.CONTEXT_CLAMPED
            reasons += MarketReason(
                MarketReasonCode.CONTEXT_CLAMPED,
                listOf(MarketFormatting.contextTokens(context)),
            )
        }

        // Positive explanation lines.
        when (backend) {
            RuntimeBackend.NPU_HEXAGON -> {
                if (entry.isBuiltin) {
                    reasons += MarketReason(MarketReasonCode.BUILTIN_PACKAGE)
                } else if (entry.isTiled && entry.isVerifiedFamily) {
                    reasons += MarketReason(MarketReasonCode.NPU_TILED_VERIFIED)
                } else {
                    reasons += MarketReason(MarketReasonCode.NPU_TILED_UNVERIFIED)
                    warnings += MarketReasonCode.NPU_TILED_UNVERIFIED
                }
            }
            RuntimeBackend.GPU_VULKAN -> reasons += MarketReason(MarketReasonCode.GPU_ACCELERATED)
            RuntimeBackend.CPU -> reasons += MarketReason(MarketReasonCode.CPU_ONLY)
        }
        reasons += MarketReason(MarketReasonCode.MEMORY_FIT, listOf(MarketFormatting.bytes(resident), entry.quant))
        if (entry.isVerifiedFamily) {
            reasons += MarketReason(MarketReasonCode.VERIFIED_FAMILY, listOf(entry.family))
        }
        if (entry.multimodal) reasons += MarketReason(MarketReasonCode.MULTIMODAL)

        val level = when {
            backend == RuntimeBackend.CPU -> MarketFitLevel.CPU_ONLY
            backend == RuntimeBackend.NPU_HEXAGON && entry.format == MarketFormat.TILED_MOE &&
                (entry.isBuiltin || entry.isVerifiedFamily) ->
                MarketFitLevel.PERFECT
            else -> MarketFitLevel.RUNNABLE
        }

        var score = 40
        if (entry.isVerifiedFamily) score += 15
        if (entry.isBuiltin) score += 10
        score += when (backend) {
            RuntimeBackend.NPU_HEXAGON -> 30
            RuntimeBackend.GPU_VULKAN -> 15
            RuntimeBackend.CPU -> 0
        }
        if (entry.multimodal) score += 5
        val ratio = if (profile.ramBytes > 0L) resident.toDouble() / profile.ramBytes else 1.0
        if (ratio in 0.15..0.65) score += 10 else if (ratio > RAM_HEADROOM) score -= 20
        if (entry.paramsBillion in 3.0..40.0) score += 5
        entry.hfDownloads?.let { downloads ->
            score += log10((downloads + 1).coerceAtLeast(1L).toDouble()).toInt().coerceIn(0, 5)
        }
        score -= warnings.size * 8
        score = score.coerceIn(0, 100)

        return MarketFitResult(
            level = level,
            backend = backend,
            effectiveContext = context,
            score = score,
            reasons = reasons,
            warnings = warnings,
        )
    }

    /** Evaluates and sorts entries: fit level first, then score, then title. */
    fun rank(profile: MarketDeviceProfile, entries: List<MarketEntry>): List<MarketEvaluation> =
        entries.map { MarketEvaluation(it, evaluate(profile, it)) }
            .sortedWith(
                compareBy<MarketEvaluation> { it.fit.level.rank }
                    .thenByDescending { it.fit.score }
                    .thenBy { it.entry.title.lowercase() }
            )

    /**
     * Backends an entry may actually use on a device. Capability-based (H3):
     *
     * - Built-in entries keep their declared hints (the catalog decides).
     * - Plain MoE GGUF never runs the MoE experts on Hexagon: strip NPU.
     * - Everything else (dense GGUF, tiled MoE, image/video) keeps what the
     *   entry declares; the engine falls back to GPU/CPU when NPU probing or
     *   per-model adaptation fails.
     */
    fun declaredBackends(entry: MarketEntry): Set<RuntimeBackend> = when {
        entry.isBuiltin -> entry.backendHints
        entry.format == MarketFormat.GGUF && entry.type == MarketModelType.MOE ->
            entry.backendHints - RuntimeBackend.NPU_HEXAGON
        else -> entry.backendHints
    }

    private fun pickBackend(usable: Set<RuntimeBackend>): RuntimeBackend = when {
        RuntimeBackend.NPU_HEXAGON in usable -> RuntimeBackend.NPU_HEXAGON
        RuntimeBackend.GPU_VULKAN in usable -> RuntimeBackend.GPU_VULKAN
        else -> RuntimeBackend.CPU
    }

    private fun isHybridGdn(entry: MarketEntry): Boolean {
        val arch = entry.architecture.lowercase()
        val family = entry.family.lowercase()
        return arch in HYBRID_GDN_FAMILIES || family in HYBRID_GDN_FAMILIES
    }

    /** Tiled MoE packages are expert-offloaded regardless of display type. */
    private fun isExpertOffloaded(entry: MarketEntry): Boolean =
        entry.format == MarketFormat.TILED_MOE || entry.type == MarketModelType.MOE

    /**
     * Single source of truth for the low-VMEM context cap and its reason code,
     * mirroring `ModelPrefsStore.effectiveMaxContextSizeFor`: hybrid-GDN MoE →
     * 32K, attention MoE → 16K (8K on low-RAM), everything dense → 2K.
     */
    private fun lowVmemCapAndReason(profile: MarketDeviceProfile, entry: MarketEntry): Pair<Int, MarketReasonCode> {
        val moe = isExpertOffloaded(entry)
        return when {
            moe && isHybridGdn(entry) ->
                ModelPrefsStore.MAX_LOW_VMEM_HYBRID_CONTEXT_SIZE to MarketReasonCode.LOW_VMEM_HYBRID_CAP
            moe -> (if (profile.isLowRam) {
                ModelPrefsStore.MAX_LOW_VMEM_ATTN_LOW_RAM_CONTEXT_SIZE
            } else {
                ModelPrefsStore.MAX_LOW_VMEM_ATTN_CONTEXT_SIZE
            }) to MarketReasonCode.LOW_VMEM_ATTN_MOE_CAP
            else -> ModelPrefsStore.MAX_LOW_VMEM_DENSE_CONTEXT_SIZE to MarketReasonCode.LOW_VMEM_DENSE_CAP
        }
    }

    /** Rounds a value for display in tests and logs. */
    internal fun rounded(value: Double): Int = value.roundToInt()
}
