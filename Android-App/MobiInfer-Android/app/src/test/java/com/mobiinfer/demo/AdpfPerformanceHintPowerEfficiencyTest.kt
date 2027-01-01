package com.mobiinfer.demo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdpfPerformanceHintPowerEfficiencyTest {

    private class RecordingSession : AdpfPerformanceHint.HintSessionHandle {
        val preferPowerEfficiencyCalls = mutableListOf<Boolean>()
        override fun reportActualWorkDuration(actualDurationNanos: Long) {}
        override fun setPreferPowerEfficiency(enabled: Boolean) {
            preferPowerEfficiencyCalls.add(enabled)
        }
        override fun close() {}
    }

    private class RecordingBackend(
        private val sessions: MutableList<RecordingSession>,
    ) : AdpfPerformanceHint.HintBackend {
        override val preferredUpdateRateNanos: Long = 16_000_000L
        override fun createSession(
            tids: IntArray,
            targetWorkDurationNanos: Long,
        ): AdpfPerformanceHint.HintSessionHandle {
            val session = RecordingSession()
            sessions += session
            return session
        }
    }

    private fun newHint(sessions: MutableList<RecordingSession>): AdpfPerformanceHint =
        AdpfPerformanceHint(
            sdkIntProvider = { 35 },
            backendFactory = { RecordingBackend(sessions) },
            tidProvider = { intArrayOf(7) },
            logWarn = { _, _ -> },
        )

    @Test
    fun powerEfficiencyIsOffByDefault() {
        val sessions = mutableListOf<RecordingSession>()
        val hint = newHint(sessions)
        assertTrue(hint.beginInference())
        assertEquals(listOf(false), sessions.single().preferPowerEfficiencyCalls)
        hint.endInference()
    }

    @Test
    fun preferenceSetBeforeStartAppliesToNewSession() {
        val sessions = mutableListOf<RecordingSession>()
        val hint = newHint(sessions)
        hint.setPreferPowerEfficiency(true)
        assertTrue(hint.beginInference())
        assertEquals(listOf(true), sessions.single().preferPowerEfficiencyCalls)
        hint.endInference()
    }

    @Test
    fun togglingDuringActiveSessionReachesTheLiveHandle() {
        val sessions = mutableListOf<RecordingSession>()
        val hint = newHint(sessions)
        assertTrue(hint.beginInference())
        val session = sessions.single()

        hint.setPreferPowerEfficiency(true)
        hint.setPreferPowerEfficiency(false)

        assertEquals(listOf(false, true, false), session.preferPowerEfficiencyCalls)
        hint.endInference()
    }

    @Test
    fun togglingWithoutActiveSessionIsSafeAndRemembered() {
        val sessions = mutableListOf<RecordingSession>()
        val hint = newHint(sessions)
        hint.setPreferPowerEfficiency(true)
        hint.endInference()
        assertFalse(hint.isSessionActive)

        assertTrue(hint.beginInference())
        assertEquals(listOf(true), sessions.single().preferPowerEfficiencyCalls)
        hint.endInference()
        hint.close()
    }
}
