package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IgnitionStopPolicyTest {
    @Test
    fun parkedIdlingAboveThresholdNeverTriggersStop() {
        val policy = IgnitionStopPolicy()
        var now = 1_000_000L

        repeat(20) {
            assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 750.0, nowMillis = now))
            now += 10_000L
        }
        assertTrue(policy.hasRunEngine)
    }

    @Test
    fun stopsOnceQuietDurationReachesThresholdWithZeroOrNullRpm() {
        val policy = IgnitionStopPolicy(runningRpmThreshold = 200.0, quietMillis = 45_000L)

        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 1_800.0, nowMillis = 0L))
        assertTrue(policy.hasRunEngine)

        // Zero RPM starts the quiet timer; still NONE before 45 s.
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 10_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = null, nowMillis = 54_999L))

        // At exactly 45 s quiet, STOP fires.
        assertEquals(IgnitionStopDecision.STOP, policy.observe(rpm = null, nowMillis = 55_000L))
    }

    @Test
    fun engineRestartDuringQuietWindowCancelsPendingStop() {
        val policy = IgnitionStopPolicy(runningRpmThreshold = 200.0, quietMillis = 45_000L)

        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 1_200.0, nowMillis = 0L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 10_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 40_000L))

        // Engine comes back up at 30 s into the quiet window.
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 850.0, nowMillis = 40_500L))

        // Quiet again: must wait a fresh 45 s from 41_000L.
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = null, nowMillis = 41_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = null, nowMillis = 85_999L))
        assertEquals(IgnitionStopDecision.STOP, policy.observe(rpm = null, nowMillis = 86_000L))
    }

    @Test
    fun accOnlyBeforeEngineEverStartsNeverTriggersStop() {
        val policy = IgnitionStopPolicy(runningRpmThreshold = 200.0, quietMillis = 45_000L)

        assertFalse(policy.hasRunEngine)
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 0L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 60_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = null, nowMillis = 120_000L))
        assertFalse(policy.hasRunEngine)
    }

    @Test
    fun stopDecisionIsEmittedOnlyOnceUntilReset() {
        val policy = IgnitionStopPolicy(runningRpmThreshold = 200.0, quietMillis = 45_000L)

        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 2_000.0, nowMillis = 0L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 1_000L))
        assertEquals(IgnitionStopDecision.STOP, policy.observe(rpm = 0.0, nowMillis = 46_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 100_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = null, nowMillis = 200_000L))

        policy.reset()
        assertFalse(policy.hasRunEngine)
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 1_000.0, nowMillis = 201_000L))
        assertEquals(IgnitionStopDecision.NONE, policy.observe(rpm = 0.0, nowMillis = 202_000L))
        assertEquals(IgnitionStopDecision.STOP, policy.observe(rpm = 0.0, nowMillis = 247_000L))
    }
}
