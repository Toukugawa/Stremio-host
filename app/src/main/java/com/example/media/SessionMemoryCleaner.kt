package com.example.media

import android.app.ActivityManager
import android.content.Context
import com.example.data.model.MemoryCleanupReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks real JVM heap & Android system RAM and reclaims session buffers,
 * idle OkHttp socket pools, in-memory metadata maps, and stale .tmp files
 * when a viewing session ends or the app exits.
 */
class SessionMemoryCleaner(
    private val context: Context,
    private val diskRangeCache: DiskRangeCache,
    private val torrentEngine: TorrentStreamEngine,
    private val workloadCoordinator: WorkloadCoordinator
) {
    private val isCleaning = AtomicBoolean(false)

    private val _report = MutableStateFlow(MemoryCleanupReport())
    val report: StateFlow<MemoryCleanupReport> = _report.asStateFlow()

    fun refreshSnapshot(): MemoryCleanupReport {
        val current = captureSnapshot(previous = _report.value)
        _report.value = current
        return current
    }

    fun runCleanup(
        trigger: String,
        hasActiveTranscode: Boolean = false
    ): MemoryCleanupReport {
        if (!isCleaning.compareAndSet(false, true)) {
            return _report.value
        }
        return try {
            val beforeHeapMb = currentHeapUsedMb()

            // 1. Evict idle upstream HTTP sockets from OkHttp connection pool
            diskRangeCache.evictIdleConnections()

            // 2. Clear resolved remote URL header/metadata cache held in RAM
            val clearedMetadata = diskRangeCache.clearInMemoryMetadata()

            // 3. Sweep orphaned .tmp partial chunk or aborted transcode files (preserves valid cache & MP4s)
            val removedTemps = diskRangeCache.sweepOrphanTempFiles(skipActiveTranscode = hasActiveTranscode)

            // 4. Purge watched/idle P2P torrent swarms without killing freshly-started TV streams
            val shouldForcePurgeP2p = !torrentEngine.hasActiveReaders && (
                trigger == "Server Stopped" ||
                    trigger == "Service Destroyed" ||
                    trigger == "Manual Check" ||
                    trigger == "App Exit" ||
                    trigger == "App Swiped Closed"
                )
            val purgedSwarms = torrentEngine.purgeSwarms(forceAll = shouldForcePurgeP2p)

            // 5. Release pooled reusable streaming buffers and encourage JVM reclaim
            val clearedPooledBuffers = workloadCoordinator.clearBufferPool()
            runCatching { System.gc() }

            val afterHeapMb = currentHeapUsedMb()
            val freedMb = (beforeHeapMb - afterHeapMb).coerceAtLeast(0)
            val sys = readSystemMemory()

            val updated = MemoryCleanupReport(
                heapUsedMb = afterHeapMb,
                heapMaxMb = currentHeapMaxMb(),
                systemAvailMb = sys.availMb,
                systemTotalMb = sys.totalMb,
                isLowMemory = sys.lowMemory,
                lastCleanupTimestampMs = System.currentTimeMillis(),
                lastCleanupTrigger = trigger,
                freedHeapMb = freedMb,
                clearedMetadataEntries = clearedMetadata + clearedPooledBuffers,
                removedTempFiles = removedTemps + purgedSwarms
            )
            _report.value = updated
            updated
        } finally {
            isCleaning.set(false)
        }
    }

    private fun captureSnapshot(previous: MemoryCleanupReport?): MemoryCleanupReport {
        val sys = readSystemMemory()
        return MemoryCleanupReport(
            heapUsedMb = currentHeapUsedMb(),
            heapMaxMb = currentHeapMaxMb(),
            systemAvailMb = sys.availMb,
            systemTotalMb = sys.totalMb,
            isLowMemory = sys.lowMemory,
            lastCleanupTimestampMs = previous?.lastCleanupTimestampMs ?: 0L,
            lastCleanupTrigger = previous?.lastCleanupTrigger ?: "",
            freedHeapMb = previous?.freedHeapMb ?: 0,
            clearedMetadataEntries = previous?.clearedMetadataEntries ?: 0,
            removedTempFiles = previous?.removedTempFiles ?: 0
        )
    }

    private fun currentHeapUsedMb(): Int {
        val rt = Runtime.getRuntime()
        val usedBytes = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        return (usedBytes / (1024L * 1024L)).toInt()
    }

    private fun currentHeapMaxMb(): Int {
        val maxBytes = Runtime.getRuntime().maxMemory().coerceAtLeast(1L)
        return (maxBytes / (1024L * 1024L)).toInt()
    }

    private data class SystemMem(val availMb: Int, val totalMb: Int, val lowMemory: Boolean)

    private fun readSystemMemory(): SystemMem {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        return SystemMem(
            availMb = (info.availMem / (1024L * 1024L)).toInt(),
            totalMb = (info.totalMem / (1024L * 1024L)).toInt(),
            lowMemory = info.lowMemory
        )
    }
}
