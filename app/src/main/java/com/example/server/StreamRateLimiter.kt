package com.example.server

import kotlin.math.min

/**
 * Per-stream token-bucket bandwidth pacer with a 2-second fast-start burst.
 * Prevents legacy 2.4 GHz Smart TV Wi-Fi stacks (e.g., Samsung Tizen 2.4) from
 * stalling or dropping TCP sockets under unrestricted LAN burst traffic.
 */
class StreamRateLimiter(
    private val limitMbpsProvider: () -> Int,
    private val isActiveProvider: () -> Boolean = { true }
) {
    private var lastLimitMbps: Int = limitMbpsProvider().coerceAtLeast(0)
    private var lastRefillNs: Long = System.nanoTime()
    private var availableTokens: Double = initialBurstBytes(lastLimitMbps).toDouble()

    fun acquire(bytesToSend: Int) {
        if (bytesToSend <= 0) return
        val limitMbps = limitMbpsProvider().coerceAtLeast(0)
        if (limitMbps <= 0) {
            lastLimitMbps = 0
            lastRefillNs = System.nanoTime()
            return
        }

        val bytesPerSecond = (limitMbps * 1_000_000.0) / 8.0
        val maxBurstBytes = initialBurstBytes(limitMbps).toDouble()

        // If the user switched from unlimited or changed cap mid-stream, reset burst cleanly
        if (limitMbps != lastLimitMbps) {
            lastLimitMbps = limitMbps
            lastRefillNs = System.nanoTime()
            availableTokens = min(availableTokens, maxBurstBytes)
            if (availableTokens <= 0.0) {
                availableTokens = maxBurstBytes
            }
        }

        val nowNs = System.nanoTime()
        val elapsedSec = ((nowNs - lastRefillNs).coerceAtLeast(0L)) / 1_000_000_000.0
        lastRefillNs = nowNs
        availableTokens = min(maxBurstBytes, availableTokens + elapsedSec * bytesPerSecond)

        availableTokens -= bytesToSend.toDouble()
        if (availableTokens < 0.0) {
            val deficitBytes = -availableTokens
            var remainingWaitMs = ((deficitBytes / bytesPerSecond) * 1000.0).toLong()
            while (remainingWaitMs > 0L && isActiveProvider()) {
                val slice = min(remainingWaitMs, 50L)
                try {
                    Thread.sleep(slice)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
                remainingWaitMs -= slice
                // Re-check if user removed the cap while sleeping
                if (limitMbpsProvider() <= 0) return
            }
            lastRefillNs = System.nanoTime()
            availableTokens = 0.0
        }
    }

    private fun initialBurstBytes(limitMbps: Int): Long {
        if (limitMbps <= 0) return 0L
        val twoSecondsBytes = (limitMbps.toLong() * 1_000_000L / 8L) * 2L
        return min(twoSecondsBytes, MAX_FAST_START_BURST_BYTES)
    }

    companion object {
        const val WRITE_CHUNK_BYTES = 65_536 // 64 KB smooth pacing chunks
        private const val MAX_FAST_START_BURST_BYTES = 4L * 1024L * 1024L // Cap startup burst at 4 MB
    }
}
