package com.ticwatch.recorder

import com.ticwatch.recorder.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {

    @Test
    fun `elapsed formats minutes and seconds`() {
        assertEquals("00:00", Formatters.elapsed(0))
        assertEquals("00:05", Formatters.elapsed(5_000))
        assertEquals("01:05", Formatters.elapsed(65_000))
        assertEquals("59:59", Formatters.elapsed(3_599_000))
    }

    @Test
    fun `elapsed switches to hours for long recordings`() {
        assertEquals("1:00:00", Formatters.elapsed(3_600_000))
        assertEquals("1:01:01", Formatters.elapsed(3_661_000))
        // 5+ hour target must render cleanly.
        assertEquals("5:00:00", Formatters.elapsed(5 * 3_600_000L))
        assertEquals("12:34:56", Formatters.elapsed(((12 * 3600) + (34 * 60) + 56) * 1000L))
    }

    @Test
    fun `elapsed coerces negative input to zero`() {
        assertEquals("00:00", Formatters.elapsed(-1000))
    }

    @Test
    fun `elapsedWithHours is always fixed width`() {
        assertEquals("0:01:05", Formatters.elapsedWithHours(65_000))
        assertEquals("5:00:00", Formatters.elapsedWithHours(5 * 3_600_000L))
    }

    @Test
    fun `size formats bytes kilos megas and gigas`() {
        assertEquals("500 B", Formatters.size(500))
        assertEquals("2.0 KB", Formatters.size(2048))
        assertEquals("1.5 MB", Formatters.size(1_572_864))
        assertEquals("1.00 GB", Formatters.size(1_073_741_824))
    }

    @Test
    fun `size of a 5 hour 48 kbps mono recording is plausible`() {
        // 5 h * 3600 s/h * 48000 bits/s / 8 bits/B = 108,000,000 bytes
        val bytes = 5L * 3600 * 48_000 / 8
        assertEquals(108_000_000L, bytes)
        assertEquals("103.0 MB", Formatters.size(bytes))
    }
}
