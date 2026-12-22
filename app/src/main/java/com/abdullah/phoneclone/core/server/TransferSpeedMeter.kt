package com.abdullah.phoneclone.core.server

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

class TransferSpeedMeter(
    private val totalBytes: Long
) {
    private val transferredBytes = AtomicLong(0L)
    private val startTimeMs = SystemClock.elapsedRealtime()

    @Volatile
    private var lastSampleTimeMs = startTimeMs

    @Volatile
    private var lastSampleBytes = 0L

    @Volatile
    private var smoothedSpeedBps = 0L

    fun addBytes(delta: Long) {
        if (delta > 0L) {
            transferredBytes.addAndGet(delta)
        }
    }

    fun currentTransferred(): Long = transferredBytes.get()

    fun elapsedMillis(): Long = (SystemClock.elapsedRealtime() - startTimeMs).coerceAtLeast(1L)

    @Synchronized
    fun snapshot(): Pair<Long, Long> {
        val now = SystemClock.elapsedRealtime()
        val currentTotal = transferredBytes.get()
        val deltaTimeMs = now - lastSampleTimeMs

        if (deltaTimeMs >= 400L) {
            val deltaBytes = (currentTotal - lastSampleBytes).coerceAtLeast(0L)
            val instantSpeed = (deltaBytes * 1000L) / deltaTimeMs
            smoothedSpeedBps = if (smoothedSpeedBps == 0L) {
                instantSpeed
            } else {
                // تنعيم أسي (EMA) لعرض سرعة مستقرة وسريعة الاستجابة
                ((smoothedSpeedBps * 65L) + (instantSpeed * 35L)) / 100L
            }
            lastSampleTimeMs = now
            lastSampleBytes = currentTotal
        }

        val remainingBytes = (totalBytes - currentTotal).coerceAtLeast(0L)
        val etaSec = if (smoothedSpeedBps > 0L) remainingBytes / smoothedSpeedBps else 0L
        return smoothedSpeedBps to etaSec
    }
}