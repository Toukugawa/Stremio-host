package com.example.media

import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adaptive Workload Coordinator that isolates live TV streaming threads from
 * lower-priority background prefetch/maintenance work and reuses byte arrays
 * to eliminate GC micro-stutters during multi-gigabyte LAN & P2P streams.
 */
class WorkloadCoordinator {

    private val tvThreadCounter = AtomicInteger(1)
    private val bgThreadCounter = AtomicInteger(1)

    private val tvStreamExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                runnable.run()
            },
            "SB-TvStream-${tvThreadCounter.getAndIncrement()}"
        ).apply { isDaemon = true }
    }

    private val backgroundExecutor = Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    ) { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                runnable.run()
            },
            "SB-BgWork-${bgThreadCounter.getAndIncrement()}"
        ).apply { isDaemon = true }
    }

    val tvStreamDispatcher: CoroutineDispatcher = tvStreamExecutor.asCoroutineDispatcher()
    val backgroundDispatcher: CoroutineDispatcher = backgroundExecutor.asCoroutineDispatcher()

    private val bufferPools = ConcurrentHashMap<Int, ConcurrentLinkedQueue<ByteArray>>()

    /**
     * Borrows a reusable byte array bucketed to standard stream chunk sizes
     * (32 KB, 64 KB, 128 KB, or 256 KB) to avoid repetitive large heap allocations.
     */
    fun borrowBuffer(requestedBytes: Int): ByteArray {
        val bucket = bucketSize(requestedBytes)
        val queue = bufferPools[bucket]
        return queue?.poll() ?: ByteArray(bucket)
    }

    fun releaseBuffer(buffer: ByteArray) {
        val bucket = buffer.size
        if (bucket !in SUPPORTED_BUCKETS) return
        val queue = bufferPools.computeIfAbsent(bucket) { ConcurrentLinkedQueue() }
        if (queue.size < MAX_POOLED_PER_BUCKET) {
            queue.offer(buffer)
        }
    }

    fun clearBufferPool(): Int {
        var cleared = 0
        bufferPools.values.forEach { q ->
            while (q.poll() != null) {
                cleared++
            }
        }
        return cleared
    }

    private fun bucketSize(requestedBytes: Int): Int {
        return when {
            requestedBytes <= 32_768 -> 32_768
            requestedBytes <= 65_536 -> 65_536
            requestedBytes <= 131_072 -> 131_072
            else -> 262_144
        }
    }

    companion object {
        private val SUPPORTED_BUCKETS = setOf(32_768, 65_536, 131_072, 262_144)
        private const val MAX_POOLED_PER_BUCKET = 6
    }
}
