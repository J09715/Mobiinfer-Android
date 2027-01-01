package com.mobiinfer.demo.market

import android.content.Context
import com.mobiinfer.demo.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Maps market enums and reason codes to localized strings. */
object MarketTextFormatter {
    fun reason(context: Context, reason: MarketReason): String {
        val resId = when (reason.code) {
            MarketReasonCode.MEMORY_FIT -> R.string.reason_memory_fit
            MarketReasonCode.MEMORY_INSUFFICIENT -> R.string.reason_memory_insufficient
            MarketReasonCode.STORAGE_INSUFFICIENT -> R.string.reason_storage_insufficient
            MarketReasonCode.MIN_RAM_NOT_MET -> R.string.reason_min_ram_not_met
            MarketReasonCode.QUANT_TOO_LARGE -> R.string.reason_quant_too_large
            MarketReasonCode.NPU_TILED_VERIFIED -> R.string.reason_npu_tiled_verified
            MarketReasonCode.NPU_TILED_UNVERIFIED -> R.string.reason_npu_tiled_unverified
            MarketReasonCode.BUILTIN_PACKAGE -> R.string.reason_builtin_package
            MarketReasonCode.GPU_ACCELERATED -> R.string.reason_gpu_accelerated
            MarketReasonCode.CPU_ONLY -> R.string.reason_cpu_only
            MarketReasonCode.LOW_VMEM_DENSE_CAP -> R.string.reason_low_vmem_dense_cap
            MarketReasonCode.LOW_VMEM_ATTN_MOE_CAP -> R.string.reason_low_vmem_attn_moe_cap
            MarketReasonCode.LOW_VMEM_HYBRID_CAP -> R.string.reason_low_vmem_hybrid_cap
            MarketReasonCode.CONTEXT_CLAMPED -> R.string.reason_context_clamped
            MarketReasonCode.NO_BACKEND -> R.string.reason_no_backend
            MarketReasonCode.ARCH_UNSUPPORTED -> R.string.reason_arch_unsupported
            MarketReasonCode.VERIFIED_FAMILY -> R.string.reason_verified_family
            MarketReasonCode.MULTIMODAL -> R.string.reason_multimodal
        }
        return if (reason.args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *reason.args.toTypedArray())
        }
    }

    fun reasonLine(context: Context, fit: MarketFitResult): String =
        fit.reasons.joinToString(" · ") { reason(context, it) }

    fun fitLabel(context: Context, level: MarketFitLevel): String = context.getString(
        when (level) {
            MarketFitLevel.PERFECT -> R.string.fit_perfect
            MarketFitLevel.RUNNABLE -> R.string.fit_runnable
            MarketFitLevel.CPU_ONLY -> R.string.fit_cpu_only
            MarketFitLevel.NOT_RECOMMENDED -> R.string.fit_not_recommended
        }
    )

    fun typeLabel(context: Context, type: MarketModelType): String = context.getString(
        when (type) {
            MarketModelType.TEXT -> R.string.market_type_text
            MarketModelType.MULTIMODAL -> R.string.market_type_multimodal
            MarketModelType.MOE -> R.string.market_type_moe
            MarketModelType.IMAGE -> R.string.market_type_image
            MarketModelType.TTS -> R.string.market_type_tts
            MarketModelType.VIDEO -> R.string.market_type_video
        }
    )

    fun formatTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
