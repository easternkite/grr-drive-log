package com.easternkite.grrdrivelog.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SessionIdsTest {
    @Test
    fun formatsUtcStamp() {
        assertEquals("20261202T063000", utcStamp(1_796_193_000_000L))
        assertEquals("19700101T000000", utcStamp(0L))
        assertEquals("20240229T235959", utcStamp(1_709_251_199_000L))
    }

    @Test
    fun sessionIdHasSortablePrefixAndSuffix() {
        val id = newSessionId(1_796_193_000_000L, Random(7))
        assertTrue(Regex("^20261202T063000-[0-9a-f]{4}$").matches(id), "unexpected id $id")
    }

    @Test
    fun sameSecondSessionsDiffer() {
        val first = newSessionId(1_796_193_000_000L, Random(1))
        val second = newSessionId(1_796_193_000_000L, Random(2))
        assertNotEquals(first, second)
    }
}
