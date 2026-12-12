package com.easternkite.grrdrivelog.overlay

import kotlin.test.Test
import kotlin.test.assertEquals

class OverlayFormatTest {
    @Test
    fun formatSpeedKphZeroPadsAndRounds() {
        assertEquals("000", formatSpeedKph(0.0))
        assertEquals("007", formatSpeedKph(7.0))
        assertEquals("042", formatSpeedKph(42.0))
        assertEquals("092", formatSpeedKph(92.4))
        assertEquals("093", formatSpeedKph(92.6))
        assertEquals("145", formatSpeedKph(145.2))
    }

    @Test
    fun formatSpeedKphClampsNegativeAndNonFinite() {
        assertEquals("000", formatSpeedKph(-12.0))
        assertEquals("000", formatSpeedKph(Double.NaN))
        assertEquals("000", formatSpeedKph(Double.POSITIVE_INFINITY))
    }

    @Test
    fun formatRpmGroupsThousandsAndHandlesNull() {
        assertEquals("–", formatRpm(null))
        assertEquals("–", formatRpm(Double.NaN))
        assertEquals("0", formatRpm(0.0))
        assertEquals("0", formatRpm(-50.0))
        assertEquals("850", formatRpm(850.0))
        assertEquals("1,000", formatRpm(1000.0))
        assertEquals("2,450", formatRpm(2450.0))
        assertEquals("6,790", formatRpm(6789.6))
        assertEquals("12,345", formatRpm(12345.0))
    }

    @Test
    fun formatSteeringDegreesIncludesSignAndDegreeSymbol() {
        assertEquals("–", formatSteeringDegrees(null))
        assertEquals("–", formatSteeringDegrees(Double.NaN))
        assertEquals("+124°", formatSteeringDegrees(124.0))
        assertEquals("+124°", formatSteeringDegrees(124.4))
        assertEquals("-8°", formatSteeringDegrees(-8.0))
        assertEquals("-9°", formatSteeringDegrees(-8.6))
        assertEquals("0°", formatSteeringDegrees(0.0))
        assertEquals("0°", formatSteeringDegrees(-0.2))
    }

    @Test
    fun formatPercentRoundsClampsAndHandlesNull() {
        assertEquals("–", formatPercent(null))
        assertEquals("–", formatPercent(Double.NaN))
        assertEquals("0", formatPercent(0.0))
        assertEquals("42", formatPercent(42.0))
        assertEquals("43", formatPercent(42.6))
        assertEquals("100", formatPercent(100.0))
        assertEquals("0", formatPercent(-5.0))
        assertEquals("100", formatPercent(120.0))
    }

    @Test
    fun formatElapsedSwitchesAtOneHour() {
        assertEquals("00:00", formatElapsed(0L))
        assertEquals("00:00", formatElapsed(-5_000L))
        assertEquals("00:05", formatElapsed(5_000L))
        assertEquals("02:33", formatElapsed(153_000L))
        assertEquals("59:59", formatElapsed(3_599_000L))
        assertEquals("1:00:00", formatElapsed(3_600_000L))
        assertEquals("1:02:03", formatElapsed(3_723_000L))
    }

    @Test
    fun formatDistanceKmSwitchesUnits() {
        assertEquals("\u2013", formatDistanceKm(Double.NaN))
        assertEquals("0 m", formatDistanceKm(0.0))
        assertEquals("820 m", formatDistanceKm(820.0))
        assertEquals("1.02 km", formatDistanceKm(1_020.0))
        assertEquals("1.24 km", formatDistanceKm(1_240.0))
        assertEquals("12.35 km", formatDistanceKm(12_345.0))
        assertEquals("13.00 km", formatDistanceKm(12_999.0))
    }

    @Test
    fun formatGearShowsNeutralNumbersAndADash() {
        assertEquals("\u2013", formatGear(null))
        assertEquals("N", formatGear(0))
        assertEquals("1", formatGear(1))
        assertEquals("10", formatGear(10))
        assertEquals("\u2013", formatGear(-1))
        assertEquals("\u2013", formatGear(11))
    }

    @Test
    fun formatGearSelectorPrefersTheLeverPosition() {
        assertEquals("P", formatGearSelector("P", null))
        assertEquals("R", formatGearSelector("R", null))
        assertEquals("N", formatGearSelector("N", null))
        assertEquals("D1", formatGearSelector("D1", null))
        assertEquals("D8", formatGearSelector("D8", null))
        assertEquals("M2", formatGearSelector("M2", null))
        // Without a label the `01A4` byte still prints the way it always did.
        assertEquals("3", formatGearSelector(null, 3))
        assertEquals("N", formatGearSelector(null, 0))
        assertEquals("\u2013", formatGearSelector(null, null))
        // A label the car cannot report is ignored rather than drawn.
        assertEquals("3", formatGearSelector("D9", 3))
        assertEquals("\u2013", formatGearSelector("X1", null))
    }
}
