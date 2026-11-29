package com.nx.android.app

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class TopBarTimeTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val us = Locale.US

    @Test
    fun `24-hour format keeps leading zeros and uses 00 through 23`() {
        assertEquals("00:00", TopBarTime.format(0L, hour24 = true, locale = us, zone = utc))
        assertEquals("00:05", TopBarTime.format(300_000L, hour24 = true, locale = us, zone = utc))
        assertEquals("12:00", TopBarTime.format(43_200_000L, hour24 = true, locale = us, zone = utc))
        assertEquals("13:05", TopBarTime.format(47_100_000L, hour24 = true, locale = us, zone = utc))
    }

    @Test
    fun `12-hour format uses 12 at midnight and noon and adds the day period`() {
        assertEquals("12:00 AM", TopBarTime.format(0L, hour24 = false, locale = us, zone = utc))
        assertEquals("12:05 AM", TopBarTime.format(300_000L, hour24 = false, locale = us, zone = utc))
        assertEquals("12:00 PM", TopBarTime.format(43_200_000L, hour24 = false, locale = us, zone = utc))
        assertEquals("1:05 PM", TopBarTime.format(47_100_000L, hour24 = false, locale = us, zone = utc))
    }
}
