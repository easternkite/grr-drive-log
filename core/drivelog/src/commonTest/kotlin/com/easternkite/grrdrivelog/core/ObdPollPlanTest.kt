package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ObdPollPlanTest {
    // --- plan shape -----------------------------------------------------------------------------

    @Test
    fun theFastTickCarriesEachDriverSignalOnce() {
        val signals = ObdPollPlan.fast.map { it.signal }

        assertEquals(5, ObdPollPlan.fast.size)
        assertEquals(
            listOf(
                ObdPollSignal.STEERING,
                ObdPollSignal.BRAKE,
                ObdPollSignal.RPM,
                ObdPollSignal.SPEED,
                ObdPollSignal.ACCEL_PEDAL,
            ),
            signals,
        )
        assertEquals(ObdPollPlan.fast.size, ObdPollPlan.fast.map { it.signal }.toSet().size)
    }

    @Test
    fun theSlowTickKeepsHousekeepingSignalsOffTheFastTick() {
        val slowSignals = ObdPollPlan.slow.map { it.signal }.toSet()

        assertEquals(
            setOf(
                ObdPollSignal.COOLANT_TEMP,
                ObdPollSignal.FUEL_LEVEL,
                ObdPollSignal.GEAR,
                ObdPollSignal.ENGINE_LOAD,
                ObdPollSignal.THROTTLE,
                ObdPollSignal.GEAR_SELECTOR,
            ),
            slowSignals,
        )
        // Every housekeeping PID is a broadcast query except the transmission block, which is the one
        // physical-header query of the slow tick and sits last so the 7DF group stays whole.
        assertEquals(
            ObdPollSignal.GEAR_SELECTOR,
            ObdPollPlan.slow.last().signal,
        )
        assertTrue(
            ObdPollPlan.slow.dropLast(1).all { request -> request.header == ObdPollPlan.BROADCAST_HEADER },
        )
        assertTrue(ObdPollPlan.fast.map { it.signal }.toSet().intersect(slowSignals).isEmpty())
    }

    @Test
    fun theSelectorQueryAddressesTheTransmissionControllerWithoutACountHint() {
        val selector = ObdPollPlan.slow.single { it.signal == ObdPollSignal.GEAR_SELECTOR }

        assertEquals("7E1", selector.header)
        assertEquals("7E9", selector.responder)
        // A UDS 22 request takes no trailing count digit: it would change the identifier.
        assertEquals("2201A0", selector.wireCommand)
        assertNull(selector.pid)
    }

    @Test
    fun standardRequestsCarryTheOneResponseCountHintAndUdsRequestsDoNot() {
        val rpm = ObdPollPlan.fast.single { it.signal == ObdPollSignal.RPM }
        val speed = ObdPollPlan.fast.single { it.signal == ObdPollSignal.SPEED }
        val pedal = ObdPollPlan.fast.single { it.signal == ObdPollSignal.ACCEL_PEDAL }
        val steering = ObdPollPlan.fast.single { it.signal == ObdPollSignal.STEERING }
        val brake = ObdPollPlan.fast.single { it.signal == ObdPollSignal.BRAKE }

        assertEquals("010C1", rpm.wireCommand)
        assertEquals("010D1", speed.wireCommand)
        assertEquals("014A1", pedal.wireCommand)
        // A UDS 22 request takes no hint: a trailing digit would change the identifier.
        assertEquals("220101", steering.wireCommand)
        assertEquals("22C101", brake.wireCommand)
        assertEquals("01051", ObdPollPlan.slow.single { it.signal == ObdPollSignal.COOLANT_TEMP }.wireCommand)
    }

    // --- header grouping ------------------------------------------------------------------------

    @Test
    fun aRoundOfFiveQueriesCostsThreeHeaderSwitches() {
        val steps = ObdPollPlan.steps(ObdPollPlan.fast, currentHeader = "7DF", currentResponder = null)

        // Three controllers hold the five driver signals: MDPS (7D4), ABS (7D1), engine (7E0).
        // The three queries of the engine group cost one switch between them.
        assertEquals(3, steps.sumOf { step -> step.setup.count { it.startsWith("ATSH") } })
        assertEquals(6, steps.sumOf { step -> step.setup.size })
        assertEquals(
            listOf("ATSH 7D4", "ATCRA 7DC", "ATSH 7D1", "ATCRA 7D9", "ATSH 7E0", "ATCRA 7E8"),
            steps.flatMap { it.setup },
        )
    }

    @Test
    fun aRoundThatStartsOnTheEngineHeaderStillNeedsEveryGroupSwitch() {
        val steps = ObdPollPlan.steps(ObdPollPlan.fast, currentHeader = "7E0", currentResponder = "7E8")

        assertEquals(3, steps.sumOf { step -> step.setup.count { it.startsWith("ATSH") } })
        assertEquals(listOf("ATSH 7D4", "ATCRA 7DC"), steps[0].setup)
        assertEquals(listOf("ATSH 7D1", "ATCRA 7D9"), steps[1].setup)
        assertEquals(listOf("ATSH 7E0", "ATCRA 7E8"), steps[2].setup)
        assertEquals(emptyList(), steps[3].setup)
        assertEquals(emptyList(), steps[4].setup)
    }

    @Test
    fun aResponderChangeInsideOneHeaderSendsOnlyTheFilter() {
        val requests = listOf(
            ObdPollRequest("7E0", "7E8", "010C", ObdPollSignal.RPM, ObdPid.ENGINE_RPM, 1),
            ObdPollRequest("7E0", "7E9", "0105", ObdPollSignal.COOLANT_TEMP, ObdPid.COOLANT_TEMP, 1),
        )
        val steps = ObdPollPlan.steps(requests, currentHeader = "7E0", currentResponder = "7E8")

        assertEquals(emptyList(), steps[0].setup)
        assertEquals(listOf("ATCRA 7E9"), steps[1].setup)
        assertTrue(steps.none { step -> step.setup.any { it.startsWith("ATSH") } })
    }

    @Test
    fun aSlowRoundCostsOneHeaderSwitchForAllHousekeepingQueries() {
        val steps = ObdPollPlan.steps(ObdPollPlan.slow, currentHeader = "7D1", currentResponder = "7D9")

        assertEquals(listOf("ATSH 7DF", "ATAR"), steps.first().setup)
        // Two groups now: the 7DF broadcast and the transmission block at the end of the round.
        assertEquals(2, steps.sumOf { step -> step.setup.count { it.startsWith("ATSH") } })
        assertEquals(
            listOf("ATSH 7E1", "ATCRA 7E9"),
            steps.last().setup,
        )
        assertEquals(
            steps.size - 2,
            steps.drop(1).dropLast(1).count { it.setup.isEmpty() },
        )
    }

    // --- decoding -------------------------------------------------------------------------------

    @Test
    fun decodesEachFastSignalFromARealAnswerShape() {
        val steering = assertNotNull(
            decode(ObdPollSignal.STEERING, "7DC 10 14 62 01 01 8C 92 02\r7DC 21 00 19 00 00 00 00 00\r7DC 22 00 10 10 0E 01 00 00"),
        )
        assertEquals(0.2, assertNotNull(steering.steeringAngleDeg), absoluteTolerance = 1e-6)

        val brake = assertNotNull(
            decode(
                ObdPollSignal.BRAKE,
                "7D9 10 2A 62 C1 01 FB D7 F7\r7D9 21 80 0C C4 00 00 01 E5\r7D9 22 FF 00 00 00 00 FF 7E\r" +
                    "7D9 23 FF 00 34 F4 00 00 00\r7D9 24 00 FF 80 5F 07 EF 07\r7D9 25 F2 2D 2B FF FF FF FF\r" +
                    "7D9 26 FF 00 00 00 00 00 00",
            ),
        )
        assertEquals(true, brake.brakePressed)
        assertEquals(100.0, assertNotNull(brake.brakePercent), absoluteTolerance = 1e-6)

        val rpm = assertNotNull(decode(ObdPollSignal.RPM, "41 0C 1A F8\r\r"))
        assertEquals(1726.0, rpm.rpm)

        val speed = assertNotNull(decode(ObdPollSignal.SPEED, "41 0D 32\r\r"))
        assertEquals(50.0, speed.speedKph)

        val pedal = assertNotNull(decode(ObdPollSignal.ACCEL_PEDAL, "7E8 03 41 4A 2E\r\r"))
        assertEquals((0x2E - 0x25) * 100.0 / (0xFF - 0x25), assertNotNull(pedal.accelPedalPercent), absoluteTolerance = 1e-6)
    }

    @Test
    fun decodesTheSlowSignals() {
        val coolant = assertNotNull(decode(ObdPollSignal.COOLANT_TEMP, "41 05 7B\r\r"))
        assertEquals(83.0, coolant.coolantTempC)

        val fuel = assertNotNull(decode(ObdPollSignal.FUEL_LEVEL, "41 2F 80\r\r"))
        assertEquals(0x80 * 100.0 / 255.0, assertNotNull(fuel.fuelLevelPct), absoluteTolerance = 1e-6)

        val gear = assertNotNull(decode(ObdPollSignal.GEAR, "41 A4 03\r\r"))
        assertEquals(3, gear.gear)

        val load = assertNotNull(decode(ObdPollSignal.ENGINE_LOAD, "41 04 80\r\r"))
        assertEquals(0x80 * 100.0 / 255.0, assertNotNull(load.engineLoadPct), absoluteTolerance = 1e-6)

        val throttle = assertNotNull(decode(ObdPollSignal.THROTTLE, "41 11 40\r\r"))
        assertEquals(0x40 * 100.0 / 255.0, assertNotNull(throttle.throttlePct), absoluteTolerance = 1e-6)
    }

    @Test
    fun aNoDataAnswerCarriesNoSignal() {
        assertNull(decode(ObdPollSignal.COOLANT_TEMP, "NO DATA\r\r"))
        assertNull(decode(ObdPollSignal.FUEL_LEVEL, "NO DATA\r\r"))
        assertNull(decode(ObdPollSignal.GEAR, "7F 01 12\r\r"))
        assertNull(decode(ObdPollSignal.STEERING, "NO DATA\r\r"))
    }

    @Test
    fun anImpossibleGearByteIsDropped() {
        // 0x0F = 15: no gearbox has a fifteenth gear, so the byte is a torn or non-conforming answer.
        assertNull(decode(ObdPollSignal.GEAR, "41 A4 0F\r\r"))
        assertNull(decode(ObdPollSignal.GEAR, "41 A4 FF\r\r"))

        val neutral = assertNotNull(decode(ObdPollSignal.GEAR, "41 A4 00\r\r"))
        assertEquals(0, neutral.gear)

        val tenth = assertNotNull(decode(ObdPollSignal.GEAR, "41 A4 0A\r\r"))
        assertEquals(MAX_GEAR, tenth.gear)
    }

    @Test
    fun mergeKeepsTheSignalsARoundDidNotRead() {
        val carried = ObdTelemetry(rpm = 900.0, speedKph = 20.0, coolantTempC = 80.0, steeringAngleDeg = 1.5)
        val fresh = ObdTelemetry(rpm = 1500.0, brakePressed = true, brakePercent = 12.0)

        val merged = carried.merge(fresh)

        assertEquals(1500.0, merged.rpm)
        assertEquals(20.0, merged.speedKph)
        assertEquals(80.0, merged.coolantTempC)
        assertEquals(1.5, merged.steeringAngleDeg)
        assertEquals(true, merged.brakePressed)
        assertEquals(12.0, merged.brakePercent)
    }

    // --- cadence --------------------------------------------------------------------------------

    @Test
    fun theFirstRoundIsFastAndTheSlowRoundFollowsThreeSecondsLater() {
        val scheduler = ObdPollScheduler()

        assertEquals(ObdPollTick.FAST, scheduler.tick(0L))
        assertEquals(ObdPollTick.FAST, scheduler.tick(2_999L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(3_000L))
        assertEquals(ObdPollTick.FAST, scheduler.tick(3_080L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(6_000L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(9_000L))
    }

    @Test
    fun aSlowRoundThatRanLateDoesNotShiftTheNextOneByTheOvertime() {
        val scheduler = ObdPollScheduler()

        assertEquals(ObdPollTick.FAST, scheduler.tick(0L))
        // The 3 s round started late at 3.4 s and finished at 3.9 s.
        assertEquals(ObdPollTick.SLOW, scheduler.tick(3_400L))
        assertEquals(ObdPollTick.FAST, scheduler.tick(3_900L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(6_400L))
    }

    @Test
    fun aHundredMillisecondTickYieldsTenRoundsPerSecondAndASlowOneEveryThree() {
        val scheduler = ObdPollScheduler()

        var now = 0L
        val ticks = mutableListOf<ObdPollTick>()
        while (now < 10_000L) {
            ticks += scheduler.tick(now)
            now += 100L
        }

        assertEquals(100, ticks.size)
        assertEquals(3, ticks.count { it == ObdPollTick.SLOW })
        assertEquals(97, ticks.count { it == ObdPollTick.FAST })
    }

    @Test
    fun resetRestartsTheCadenceOnReconnect() {
        val scheduler = ObdPollScheduler()

        assertEquals(ObdPollTick.FAST, scheduler.tick(0L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(3_000L))

        scheduler.reset()

        assertEquals(ObdPollTick.FAST, scheduler.tick(10L))
        assertEquals(ObdPollTick.FAST, scheduler.tick(3_009L))
        assertEquals(ObdPollTick.SLOW, scheduler.tick(3_010L))
    }

    // --- request-count hint -------------------------------------------------------------------

    @Test
    fun theCountHintOnlyTouchesModeOneRequests() {
        assertEquals("010C1", Elm327Protocol.withResponseCount("010C"))
        assertEquals("010C2", Elm327Protocol.withResponseCount("010C", responses = 2))
        assertEquals("010C", Elm327Protocol.withResponseCount("010C", responses = 0))
        assertEquals("010C", Elm327Protocol.withResponseCount("010C", responses = 10))
        assertEquals("220101", Elm327Protocol.withResponseCount("220101"))
        assertEquals("014A1", Elm327Protocol.withResponseCount("014A1"))
        assertEquals("ATSH 7D4", Elm327Protocol.withResponseCount("ATSH 7D4"))
    }

    @Test
    fun initializationAsksTheAdapterForAggressiveTimingAndAShortWait() {
        assertTrue(Elm327Protocol.initCommands.contains("ATAT2"))
        assertTrue(Elm327Protocol.initCommands.contains("ATST 19"))
        // The 500 kbit/s CAN bus must still be the one it settles on.
        assertEquals("ATSP6", Elm327Protocol.initCommands.last())
    }

    @Test
    fun decodesTheTransmissionSelectorFromARealAnswerShape() {
        // A `D3` block in the adapter's headerless framing: the 47-byte payload with its `01 A0` echo,
        // the selector byte at 24, the range byte at 26 and the mode byte at 27.
        val payload = MutableList(47) { 0x00 }
        payload[0] = 0x01
        payload[1] = 0xA0
        payload[24] = 0x03
        payload[26] = 0xF1
        payload[27] = 0xC0
        val answer = "62" + payload.joinToString(separator = "") { byte ->
            byte.toString(16).uppercase().padStart(2, '0')
        }
        val telemetry = assertNotNull(decode(ObdPollSignal.GEAR_SELECTOR, answer))

        assertEquals(GearSelector(GearRange.DRIVE, 3), telemetry.gearSelector)
        assertEquals("D3", telemetry.gearSelector?.label)
        assertFalse(telemetry.isEmpty)
    }

    private fun decode(signal: ObdPollSignal, response: String): ObdTelemetry? {
        val request = (ObdPollPlan.fast + ObdPollPlan.slow).first { it.signal == signal }
        return ObdPollPlan.decode(request, response)
    }
}
