package com.mobiinfer.demo

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamRenderPacerTest {

    private var now = 1_000L
    private val pacer = StreamRenderPacer(nowMs = { now })

    @Test
    fun firstTokenRendersImmediately() {
        assertEquals(0L, pacer.nextDelayMs())
    }

    @Test
    fun burstInsideWindowIsDelayedByRemainingInterval() {
        assertEquals(0L, pacer.nextDelayMs())
        pacer.onRendered() // rendered at t=1000, interval 66

        now = 1_010L
        assertEquals(56L, pacer.nextDelayMs())

        now = 1_065L
        assertEquals(1L, pacer.nextDelayMs())

        now = 1_066L
        assertEquals(0L, pacer.nextDelayMs())
    }

    @Test
    fun clockGoingBackwardsNeverYieldsNegativeDelay() {
        pacer.onRendered()
        now = 900L
        assertEquals(StreamRenderPacer.DEFAULT_INTERVAL_MS, pacer.nextDelayMs())
    }

    @Test
    fun resetMakesNextTokenImmediateAgain() {
        pacer.onRendered()
        now = 1_005L
        assertEquals(61L, pacer.nextDelayMs())

        pacer.reset()
        assertEquals(0L, pacer.nextDelayMs())
    }

    @Test
    fun intervalIsClampedToSafeBand() {
        pacer.intervalMs = 1L
        assertEquals(StreamRenderPacer.MIN_INTERVAL_MS, pacer.intervalMs)

        pacer.intervalMs = 10_000L
        assertEquals(StreamRenderPacer.MAX_INTERVAL_MS, pacer.intervalMs)

        pacer.intervalMs = 120L
        assertEquals(120L, pacer.intervalMs)
    }

    @Test
    fun intervalChangeTakesEffectOnNextDelay() {
        pacer.onRendered()
        now = 1_050L
        assertEquals(16L, pacer.nextDelayMs())

        pacer.intervalMs = 120L
        assertEquals(70L, pacer.nextDelayMs())
    }
}
