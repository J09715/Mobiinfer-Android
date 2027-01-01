package com.mobiinfer.demo

/**
 * Decides when a streamed token burst should be laid out into the active bubble.
 *
 * The adapter used to hard-code a 66 ms cadence. Long replies on a hot or low-RAM
 * phone pay for a full Markwon parse on every tick, so the interval now follows
 * [PerformanceMode] while the coalescing contract stays the same: the first token
 * renders immediately, bursts inside the window collapse into one delayed flush.
 *
 * Pure time logic (clock injected) so it can be unit tested without a Handler.
 */
internal class StreamRenderPacer(
    private val nowMs: () -> Long,
    initialIntervalMs: Long = DEFAULT_INTERVAL_MS,
) {
    /** Effective gap between layouts, clamped to a sane band. */
    var intervalMs: Long = initialIntervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        set(value) {
            field = value.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        }

    private var lastRenderAtMs = 0L
    private var hasRendered = false

    /**
     * @return `0` when the caller should flush now; otherwise the remaining
     * delay in milliseconds before the next flush is allowed.
     */
    fun nextDelayMs(): Long {
        if (!hasRendered) return 0L
        val elapsed = (nowMs() - lastRenderAtMs).coerceAtLeast(0L)
        return if (elapsed >= intervalMs) 0L else intervalMs - elapsed
    }

    /** Marks a layout as just performed at the current clock reading. */
    fun onRendered() {
        hasRendered = true
        lastRenderAtMs = nowMs()
    }

    /** Forgets history so the next token renders immediately (new message). */
    fun reset() {
        hasRendered = false
        lastRenderAtMs = 0L
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 66L
        const val MIN_INTERVAL_MS = 16L
        const val MAX_INTERVAL_MS = 1000L
    }
}
