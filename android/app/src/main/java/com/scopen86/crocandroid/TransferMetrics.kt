package com.scopen86.crocandroid

import java.util.Locale
import kotlin.math.roundToLong

/** A progress sample used to estimate transfer speed and ETA. */
data class ProgressSample(
    val timeMs: Long,
    val bytes: Long,
)

data class TransferRate(
    val bytesPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
)

/** Pure rate/ETA math so it can be unit-tested without Android. */
object TransferMetrics {

    /**
     * Estimates speed from recent [samples] (ordered oldest -> newest) and the
     * remaining time to finish [totalBytes]. Returns zero speed / no ETA when
     * there is not enough positive movement yet.
     */
    fun estimate(
        samples: List<ProgressSample>,
        totalBytes: Long,
        nowMs: Long,
        windowMs: Long = 5_000L,
    ): TransferRate {
        if (samples.size < 2) return TransferRate()
        val recent = samples.filter { nowMs - it.timeMs <= windowMs }
            .ifEmpty { samples.takeLast(2) }
        if (recent.size < 2) return TransferRate()
        val first = recent.first()
        val last = recent.last()
        val elapsedMs = last.timeMs - first.timeMs
        val deltaBytes = last.bytes - first.bytes
        if (elapsedMs <= 0L || deltaBytes <= 0L) return TransferRate()
        val bytesPerSecond = deltaBytes * 1000.0 / elapsedMs
        val remaining = totalBytes - last.bytes
        val eta = if (totalBytes > 0L && remaining > 0L) {
            (remaining / bytesPerSecond).roundToLong().coerceAtLeast(0L)
        } else {
            null
        }
        return TransferRate(bytesPerSecond = bytesPerSecond, etaSeconds = eta)
    }
}

fun formatSpeed(bytesPerSecond: Double): String {
    if (bytesPerSecond.isNaN() || bytesPerSecond.isInfinite() || bytesPerSecond <= 0.0) {
        return "0 B/s"
    }
    if (bytesPerSecond < 1024.0) {
        return String.format(Locale.getDefault(), "%.0f B/s", bytesPerSecond)
    }
    val units = arrayOf("KiB/s", "MiB/s", "GiB/s", "TiB/s")
    var value = bytesPerSecond / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

fun formatEta(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return ""
    if (seconds < 1L) return "<1s left"
    if (seconds < 60L) return "${seconds}s left"
    val totalMinutes = seconds / 60L
    if (totalMinutes < 60L) return "${totalMinutes}m ${seconds % 60L}s left"
    return "${totalMinutes / 60L}h ${totalMinutes % 60L}m left"
}
