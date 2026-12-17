package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.zip.Deflater

class CompressionEstimatorTest {

    private fun tempFile(name: String, bytes: ByteArray): File {
        val file = File.createTempFile(name, ".bin")
        file.writeBytes(bytes)
        file.deleteOnExit()
        return file
    }

    @Test
    fun mapsCompressionNamesToZlibLevels() {
        assertNull(CompressionEstimator.deflaterLevel("off"))
        assertNull(CompressionEstimator.deflaterLevel("OFF"))
        assertEquals(Deflater.HUFFMAN_ONLY, CompressionEstimator.deflaterLevel("fast"))
        assertEquals(Deflater.BEST_COMPRESSION, CompressionEstimator.deflaterLevel("best"))
        assertEquals(Deflater.HUFFMAN_ONLY, CompressionEstimator.deflaterLevel("unknown"))
    }

    @Test
    fun offReturnsExactSize() {
        val file = tempFile("off", ByteArray(4096) { it.toByte() })
        val estimate = CompressionEstimator.estimate(listOf(file), "off")
        assertNotNull(estimate)
        assertEquals(file.length(), estimate!!.originalBytes)
        assertEquals(file.length(), estimate.estimatedBytes)
        assertEquals(0.0, estimate.savedFraction, 0.001)
    }

    @Test
    fun repetitiveDataCompressesWell() {
        val text = "the quick brown fox jumps over the lazy dog\n".repeat(20_000)
        val file = tempFile("repetitive", text.toByteArray())
        for (level in listOf("fast", "best")) {
            val estimate = CompressionEstimator.estimate(listOf(file), level)
            assertNotNull("level $level", estimate)
            // Sampling a prefix of highly repetitive text should predict a
            // small fraction of the original size.
            assertTrue(
                "level $level estimated ${estimate!!.estimatedBytes} of ${estimate.originalBytes}",
                estimate.estimatedBytes < estimate.originalBytes / 4,
            )
            assertTrue(estimate.savedFraction > 0.75)
        }
    }

    @Test
    fun randomDataStaysNearOriginalSize() {
        val bytes = ByteArray(256 * 1024)
        Random(7).nextBytes(bytes)
        val file = tempFile("random", bytes)
        for (level in listOf("fast", "best")) {
            val estimate = CompressionEstimator.estimate(listOf(file), level)
            assertNotNull(estimate)
            assertEquals(file.length(), estimate!!.originalBytes)
            assertTrue(
                "level $level estimated ${estimate.estimatedBytes}",
                estimate.estimatedBytes >= estimate.originalBytes * 8 / 10,
            )
            assertTrue(estimate.estimatedBytes <= estimate.originalBytes)
        }
    }

    @Test
    fun estimateCountsEveryFile() {
        val compressed = tempFile("cream", ByteArray(64 * 1024) { 0x41 })
        val random = ByteArray(64 * 1024).also { Random(3).nextBytes(it) }
        val incompressible = tempFile("noise", random)
        val estimate = CompressionEstimator.estimate(listOf(compressed, incompressible), "balanced")
        assertNotNull(estimate)
        val total = compressed.length() + incompressible.length()
        assertEquals(total, estimate!!.originalBytes)
        // One file is nearly free after compression, the other stays large.
        assertTrue(estimate.estimatedBytes < total * 7 / 10)
        assertTrue(estimate.estimatedBytes > incompressible.length() / 2)
    }

    @Test
    fun returnsNullWithoutUsableInput() {
        assertNull(CompressionEstimator.estimate(emptyList(), "fast"))
        val empty = tempFile("empty", ByteArray(0))
        assertNull(CompressionEstimator.estimate(listOf(empty), "fast"))
    }

    @Test
    fun samplesAcrossTheWholeFile() {
        // 3 MiB: compressible start, incompressible middle, compressible end.
        // First-block-only sampling would predict ~99% saved; even sampling
        // must keep the estimate near one third of the file.
        val file = File.createTempFile("mixed", ".bin")
        file.deleteOnExit()
        val noise = ByteArray(1 shl 20).also { Random(11).nextBytes(it) }
        file.outputStream().use { out ->
            out.write(ByteArray(1 shl 20)) // zeros
            out.write(noise)
            out.write(ByteArray(1 shl 20)) // zeros
        }
        val estimate = CompressionEstimator.estimate(listOf(file), "balanced")
        assertNotNull(estimate)
        val saved = estimate!!.savedFraction
        // A first-block-only sample of the zero-filled start would claim
        // ~99% saved; whole-file compression saves about two thirds here.
        assertTrue("unexpected saved fraction $saved", saved < 0.8)
        val whole = CompressionEstimator.compressedSize(file.readBytes(), Deflater.BEST_SPEED)
        val wholeSaved = 1.0 - whole.toDouble() / file.length()
        assertTrue(
            "estimate $saved should be near whole-file $wholeSaved",
            kotlin.math.abs(saved - wholeSaved) < 0.2,
        )
    }

    @Test
    fun samplesEvenlyAcrossLargeFiles() {
        // 16 MiB with a highly compressible 1 MiB head and incompressible
        // remainder. A few coarse regions would overestimate the savings;
        // 16 spread regions keep the estimate close to the real ratio.
        val file = File.createTempFile("large", ".bin")
        file.deleteOnExit()
        val noise = ByteArray(15 shl 20).also { Random(5).nextBytes(it) }
        file.outputStream().use { out ->
            out.write(ByteArray(1 shl 20)) // zeros
            out.write(noise)
        }
        val estimate = CompressionEstimator.estimate(listOf(file), "best")
        assertNotNull(estimate)
        val saved = estimate!!.savedFraction
        assertTrue("unexpected saved fraction $saved", saved < 0.2)
    }

    @Test
    fun compressedSizeMatchesDeflater() {
        val data = ByteArray(10_000) { (it % 17).toByte() }
        val size = CompressionEstimator.compressedSize(data, Deflater.BEST_COMPRESSION)
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArray(64 * 1024)
            var expected = 0
            while (!deflater.finished()) expected += deflater.deflate(out)
            assertEquals(expected, size)
        } finally {
            deflater.end()
        }
    }
}
