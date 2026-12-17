package com.scopen86.crocandroid

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Deflater

/** Result of a sampled compression-size estimate. */
data class CompressionEstimate(
    val originalBytes: Long,
    val estimatedBytes: Long,
) {
    /** Fraction of the original size saved, 0.0..1.0. */
    val savedFraction: Double
        get() = if (originalBytes <= 0) 0.0
        else (1.0 - estimatedBytes.toDouble() / originalBytes).coerceIn(0.0, 1.0)
}

/**
 * Estimates how many bytes a send will put on the wire for a given
 * compression level by compressing a sample of each file and extrapolating.
 *
 * croc compresses while streaming (per-file flate), so the exact compressed
 * size only exists after the transfer. The Go levels are mapped to their
 * zlib equivalents here: "fast" is HuffmanOnly, "best" is level 9 and "off"
 * is no compression (exact size).
 */
object CompressionEstimator {
    /** Sample at most this much per file. */
    const val SAMPLE_BYTES = 1 shl 20

    /** Evenly spaced sample regions per file; more regions smooth out
     *  region-dependent content (e.g. partly padded disk images). */
    const val SAMPLE_REGIONS = 16

    /** Minimum bytes read per region before shrinking the region count. */
    const val MIN_REGION_BYTES = 16 shl 10

    /** Stop sampling after this many total bytes; reuse the average ratio. */
    const val TOTAL_SAMPLE_BUDGET = 8 shl 20

    /** zlib level for a UI compression name, or null for "off". */
    fun deflaterLevel(compression: String): Int? = when (compression.lowercase()) {
        "off" -> null
        "best" -> Deflater.BEST_COMPRESSION
        else -> Deflater.HUFFMAN_ONLY // "fast" (croc's historical default)
    }

    fun estimate(
        files: List<File>,
        compression: String,
        sampleBytes: Int = SAMPLE_BYTES,
        regions: Int = SAMPLE_REGIONS,
    ): CompressionEstimate? {
        if (files.isEmpty()) return null
        val total = files.sumOf { it.length() }
        if (total <= 0) return null
        val level = deflaterLevel(compression)
            ?: return CompressionEstimate(total, total)

        var sampled = 0L
        var estimate = 0.0
        var ratioSum = 0.0
        var ratioCount = 0
        for (file in files) {
            val size = file.length()
            if (size <= 0) continue
            if (sampled >= TOTAL_SAMPLE_BUDGET && ratioCount > 0) {
                estimate += size * (ratioSum / ratioCount)
                continue
            }
            val sample = readSample(file, sampleBytes, regions)
            if (sample.isEmpty()) {
                estimate += size
                continue
            }
            val compressed = compressedSize(sample, level)
            sampled += sample.size
            ratioSum += compressed.toDouble() / sample.size
            ratioCount++
            estimate += size * (compressed.toDouble() / sample.size)
        }
        return CompressionEstimate(
            originalBytes = total,
            estimatedBytes = estimate.toLong().coerceIn(0L, total),
        )
    }

    /**
     * Reads up to [sampleBytes] spread evenly across [regions] positions
     * across the file, so a mostly-zero boot area or an already-compressed
     * tail cannot skew the whole-file ratio.
     */
    private fun readSample(file: File, sampleBytes: Int, regions: Int): ByteArray {
        val size = file.length()
        if (size <= 0) return ByteArray(0)
        val regionCount = regions.coerceAtLeast(1)
        val regionBytes = (sampleBytes / regionCount).coerceAtLeast(MIN_REGION_BYTES)
        if (size <= regionBytes.toLong() * regionCount) {
            val length = minOf(size, sampleBytes.toLong()).toInt()
            return file.inputStream().use { input ->
                val buffer = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
        }
        return RandomAccessFile(file, "r").use { raf ->
            val out = ByteArrayOutputStream()
            for (index in 0 until regionCount) {
                val offset = if (regionCount == 1) 0L
                else (size - regionBytes) * index / (regionCount - 1)
                raf.seek(offset)
                val chunk = ByteArray(regionBytes)
                var read = 0
                while (read < regionBytes) {
                    val n = raf.read(chunk, read, regionBytes - read)
                    if (n < 0) break
                    read += n
                }
                out.write(chunk, 0, read)
            }
            out.toByteArray()
        }
    }

    /** Compressed size of [data] at [level], including the zlib stream. */
    fun compressedSize(data: ByteArray, level: Int): Int {
        val deflater = Deflater(level, false)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArray(64 * 1024)
            var total = 0L
            while (!deflater.finished()) {
                val n = deflater.deflate(out)
                total += n
            }
            return total.toInt()
        } finally {
            deflater.end()
        }
    }
}
