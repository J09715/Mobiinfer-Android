package com.mobiinfer.demo

/**
 * User-selectable performance profile. One switch fans out to every client-side
 * knob that trades UI smoothness for latency or battery, so the user never has
 * to tune five separate settings to make the phone stop heating up.
 */
enum class PerformanceMode(val id: String) {
    PERFORMANCE("performance"),
    BALANCED("balanced"),
    POWER_SAVER("power_saver");

    companion object {
        val DEFAULT = BALANCED

        /** Unknown / legacy / corrupted values fall back to [DEFAULT]. */
        fun fromId(raw: String?): PerformanceMode =
            entries.firstOrNull { it.id == raw } ?: DEFAULT
    }
}

/**
 * Concrete values derived from [PerformanceMode] plus device context.
 * Kept as plain data (no Android types) so the policy is unit-testable.
 */
data class PerformanceTuning(
    val streamRenderIntervalMs: Long,
    val adpfTargetDurationNanos: Long,
    val preferPowerEfficiency: Boolean,
) {
    companion object {
        const val MIN_STREAM_RENDER_INTERVAL_MS = 40L
        const val MAX_STREAM_RENDER_INTERVAL_MS = 200L
        const val PERFORMANCE_TARGET_NANOS = 12_000_000L
        const val BALANCED_TARGET_NANOS = 16_000_000L
        const val POWER_SAVER_TARGET_NANOS = 33_000_000L
        const val PERFORMANCE_RENDER_INTERVAL_MS = 50L
        const val BALANCED_RENDER_INTERVAL_MS = 66L
        const val LOW_RAM_RENDER_INTERVAL_MS = 100L
        const val POWER_SAVER_RENDER_INTERVAL_MS = 120L
        const val THERMAL_RENDER_INTERVAL_MS = 150L

        /**
         * @param lowRam device has 8 GB or less — layout is more expensive relative
         *   to the SoC, so coalesce harder even in the fast profiles.
         * @param thermalThrottled the thermal gate reported throttling — never keep
         *   pushing a hot SoC; ask ADPF for efficiency regardless of profile.
         */
        fun resolve(
            mode: PerformanceMode,
            lowRam: Boolean = false,
            thermalThrottled: Boolean = false,
        ): PerformanceTuning {
            val base = when (mode) {
                PerformanceMode.PERFORMANCE -> PerformanceTuning(
                    streamRenderIntervalMs = if (lowRam) {
                        BALANCED_RENDER_INTERVAL_MS
                    } else {
                        PERFORMANCE_RENDER_INTERVAL_MS
                    },
                    adpfTargetDurationNanos = PERFORMANCE_TARGET_NANOS,
                    preferPowerEfficiency = false,
                )

                PerformanceMode.BALANCED -> PerformanceTuning(
                    streamRenderIntervalMs = if (lowRam) {
                        LOW_RAM_RENDER_INTERVAL_MS
                    } else {
                        BALANCED_RENDER_INTERVAL_MS
                    },
                    adpfTargetDurationNanos = BALANCED_TARGET_NANOS,
                    preferPowerEfficiency = false,
                )

                PerformanceMode.POWER_SAVER -> PerformanceTuning(
                    streamRenderIntervalMs = POWER_SAVER_RENDER_INTERVAL_MS,
                    adpfTargetDurationNanos = POWER_SAVER_TARGET_NANOS,
                    preferPowerEfficiency = true,
                )
            }
            if (!thermalThrottled) return base
            return base.copy(
                streamRenderIntervalMs = maxOf(base.streamRenderIntervalMs, THERMAL_RENDER_INTERVAL_MS),
                preferPowerEfficiency = true,
            )
        }
    }
}
