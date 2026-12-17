package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferMetricsTest {

    @Test
    fun estimateReturnsZeroWithoutEnoughSamples() {
        val rate = TransferMetrics.estimate(
            samples = listOf(ProgressSample(0L, 0L)),
            totalBytes = 1000L,
            nowMs = 100L,
        )
        assertEquals(0.0, rate.bytesPerSecond, 0.001)
        assertNull(rate.etaSeconds)
    }

    @Test
    fun estimateComputesSpeedAndEta() {
        val rate = TransferMetrics.estimate(
            samples = listOf(
                ProgressSample(1_000L, 0L),
                ProgressSample(2_000L, 500_000L),
            ),
            totalBytes = 1_500_000L,
            nowMs = 2_000L,
        )
        // 500 kB in 1 s => 500 kB/s, 1 MB remaining => 2 s left.
        assertEquals(500_000.0, rate.bytesPerSecond, 0.001)
        assertEquals(2L, rate.etaSeconds)
    }

    @Test
    fun estimateIgnoresStaleSamples() {
        val rate = TransferMetrics.estimate(
            samples = listOf(
                ProgressSample(0L, 0L),
                ProgressSample(1_000L, 100_000L),
                ProgressSample(9_000L, 900_000L),
                ProgressSample(10_000L, 1_000_000L),
            ),
            totalBytes = 2_000_000L,
            nowMs = 10_000L,
        )
        assertEquals(100_000.0, rate.bytesPerSecond, 0.001)
        assertEquals(10L, rate.etaSeconds)
    }

    @Test
    fun estimateHasNoEtaWhenComplete() {
        val rate = TransferMetrics.estimate(
            samples = listOf(
                ProgressSample(0L, 0L),
                ProgressSample(1_000L, 1_000L),
            ),
            totalBytes = 1_000L,
            nowMs = 1_000L,
        )
        assertTrue(rate.bytesPerSecond > 0.0)
        assertNull(rate.etaSeconds)
    }

    @Test
    fun formatSpeedUsesReadableUnits() {
        assertEquals("0 B/s", formatSpeed(0.0))
        assertTrue(formatSpeed(512.0).endsWith("B/s"))
        assertTrue(formatSpeed(1024.0).contains("KiB/s"))
        assertTrue(formatSpeed(2.5 * 1024 * 1024).contains("MiB/s"))
    }

    @Test
    fun formatEtaHandlesRanges() {
        assertEquals("", formatEta(null))
        assertEquals("<1s left", formatEta(0L))
        assertEquals("42s left", formatEta(42L))
        assertEquals("1m 5s left", formatEta(65L))
        assertEquals("1h 0m left", formatEta(3600L))
    }
}
