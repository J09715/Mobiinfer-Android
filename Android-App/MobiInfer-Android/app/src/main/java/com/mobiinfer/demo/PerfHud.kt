package com.mobiinfer.demo

import java.util.Locale

/** Everything the performance HUD needs to render one frame. */
data class PerfHudSnapshot(
    val backendLabel: String? = null,
    val mode: PerformanceMode = PerformanceMode.DEFAULT,
    val generating: Boolean = false,
    val ttftMs: Double = 0.0,
    val prefillTokensPerSecond: Double? = null,
    val decodeTokensPerSecond: Double? = null,
    val prefillTokens: Int = 0,
    val decodeTokens: Int = 0,
    val cachedTokens: Int = 0,
    val kvUsedTokens: Int = 0,
    val kvCapacityTokens: Int = 0,
    val peakRamMb: Int? = null,
) {
    /** True once at least one finished turn has reported numbers. */
    val hasTurnMetrics: Boolean
        get() = (decodeTokensPerSecond?.let { it.isFinite() && it > 0.0 } == true) ||
            (prefillTokensPerSecond?.let { it.isFinite() && it > 0.0 } == true) ||
            (ttftMs.isFinite() && ttftMs > 0.0) ||
            decodeTokens > 0 ||
            prefillTokens > 0 ||
            cachedTokens > 0
}

/** Localized words the HUD needs; numbers and technical units stay universal. */
data class PerfHudTexts(
    val generating: String,
    val idle: String,
    val modes: Map<PerformanceMode, String>,
)

/**
 * Renders [PerfHudSnapshot] into the compact multi-line HUD body.
 *
 * Pure formatting (no Android types) so the exact strings are unit tested:
 *  ```
 *  NPU · v75 · Balanced
 *  TTFT 320 ms · decode 18.4 tok/s · prefill 120 tok/s
 *  KV 3.2K/16K · hit 1.8K · RAM 4.1 GB
 *  ```
 */
object PerfHudFormatter {
    private const val SEPARATOR = " · "

    fun format(snapshot: PerfHudSnapshot, texts: PerfHudTexts): String {
        val lines = ArrayList<String>(4)
        val header = listOfNotNull(
            snapshot.backendLabel?.takeIf { it.isNotBlank() },
            texts.modes[snapshot.mode]?.takeIf { it.isNotBlank() },
        ).joinToString(SEPARATOR)
        if (header.isNotEmpty()) lines += header

        if (snapshot.generating) {
            lines += texts.generating
            return lines.joinToString("\n")
        }
        if (!snapshot.hasTurnMetrics) {
            if (lines.isNotEmpty()) lines += texts.idle
            return lines.joinToString("\n")
        }
        formatThroughputLine(snapshot)?.let { lines += it }
        formatKvLine(snapshot)?.let { lines += it }
        return lines.joinToString("\n")
    }

    fun formatThroughputLine(snapshot: PerfHudSnapshot): String? {
        val parts = ArrayList<String>(3)
        if (snapshot.ttftMs.isFinite() && snapshot.ttftMs > 0.0) {
            parts += "TTFT ${formatLatency(snapshot.ttftMs)}"
        }
        snapshot.decodeTokensPerSecond?.takeIf { it.isFinite() && it > 0.0 }?.let {
            parts += "decode ${formatRate(it)} tok/s"
        }
        snapshot.prefillTokensPerSecond?.takeIf { it.isFinite() && it > 0.0 }?.let {
            parts += "prefill ${formatRate(it)} tok/s"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
    }

    fun formatKvLine(snapshot: PerfHudSnapshot): String? {
        val parts = ArrayList<String>(3)
        val used = snapshot.kvUsedTokens.coerceAtLeast(0)
        val capacity = snapshot.kvCapacityTokens.coerceAtLeast(0)
        when {
            capacity > 0 -> parts += "KV ${compactTokens(used)}/${compactTokens(capacity)}"
            used > 0 -> parts += "KV ${compactTokens(used)}"
        }
        snapshot.cachedTokens.takeIf { it > 0 }?.let {
            parts += "hit ${compactTokens(it)}"
        }
        snapshot.peakRamMb?.takeIf { it > 0 }?.let {
            parts += "RAM ${formatMemoryMb(it)}"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
    }

    /** `320 ms` below a second, `1.24 s` above it. */
    fun formatLatency(ms: Double): String {
        if (!ms.isFinite() || ms <= 0.0) return "0 ms"
        return if (ms >= 1000.0) {
            String.format(Locale.US, "%.2f s", ms / 1000.0)
        } else {
            "${ms.toLong().coerceAtLeast(1L)} ms"
        }
    }

    /** One decimal below 100, whole numbers above (rates fluctuate anyway). */
    fun formatRate(tokensPerSecond: Double): String {
        if (!tokensPerSecond.isFinite() || tokensPerSecond <= 0.0) return "0"
        return if (tokensPerSecond >= 100.0) {
            String.format(Locale.US, "%.0f", tokensPerSecond)
        } else {
            String.format(Locale.US, "%.1f", tokensPerSecond)
        }
    }

    /** `512`, `3.2K`, `1.5M` — binary-ish thresholds kept simple on purpose. */
    fun compactTokens(tokens: Int): String {
        val safe = tokens.coerceAtLeast(0)
        return when {
            safe >= 1_000_000 -> String.format(Locale.US, "%.1fM", safe / 1_000_000.0)
            safe >= 1000 -> String.format(Locale.US, "%.1fK", safe / 1000.0)
            else -> safe.toString()
        }
    }

    fun formatMemoryMb(mb: Int): String {
        val safe = mb.coerceAtLeast(0)
        return if (safe >= 1024) {
            String.format(Locale.US, "%.1f GB", safe / 1024.0)
        } else {
            "$safe MB"
        }
    }
}
