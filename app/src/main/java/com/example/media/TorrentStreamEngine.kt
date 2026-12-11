package com.example.media

import android.content.Context
import android.util.Log
import com.example.data.model.CodecFilterConfig
import com.example.data.model.PieceBinState
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentFileEntry
import com.example.data.model.TorrentPeerSnapshot
import com.example.data.model.TorrentPieceTelemetry
import com.example.data.model.TorrentSwarmStatus
import com.example.data.model.TorrentSwarmUiState
import com.example.diagnostics.DiagnosticLogCategory
import com.example.diagnostics.DiagnosticLogLevel
import com.example.diagnostics.DiagnosticLogRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.PieceFinishedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Hardened native BitTorrent sequential streaming engine powered by libtorrent4j.
 *
 * Crash-safety architecture:
 * 1. Every native SessionManager / TorrentHandle call is strictly serialized on a single
 *    dedicated thread (`SB-TorrentEngine`) to eliminate JNI/SWIG thread races and native SIGSEGV.
 * 2. `AlertListener.alert()` never invokes synchronous handle queries back into libtorrent;
 *    it only extracts primitive values and posts follow-up work onto the serial engine thread.
 * 3. `TorrentInfo` SWIG wrappers are NEVER retained across threads or GC cycles — file offsets
 *    and piece boundaries are copied immediately into immutable Kotlin `TorrentMetadataSnapshot`.
 * 4. Dynamic SoC/thermal updates only adjust safe runtime limits (connections & upload rate)
 *    and never mutate `aio_threads` mid-stream.
 */
class TorrentStreamEngine(
    private val context: Context,
    private val diagnostics: DiagnosticLogRecorder? = null
) {
    private val engineThreadRef = java.util.concurrent.atomic.AtomicReference<Thread?>(null)
    private val torrentExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                engineThreadRef.set(Thread.currentThread())
                runnable.run()
            },
            "SB-TorrentEngine"
        ).apply { isDaemon = true }
    }
    private val torrentDispatcher = torrentExecutor.asCoroutineDispatcher()
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught P2P engine coroutine failure", throwable)
        diagnostics?.record(
            level = DiagnosticLogLevel.ERROR,
            category = DiagnosticLogCategory.P2P,
            message = "Recovered from P2P engine background error",
            throwable = throwable,
            flushImmediately = true
        )
    }
    private val engineScope = CoroutineScope(SupervisorJob() + torrentDispatcher + exceptionHandler)

    // Store torrent files inside app-private filesDir to avoid FUSE/cache eviction & scudo mmap issues
    private val cacheRootDir: File = File(context.filesDir, "p2p_stream_cache")
    private val legacyCacheDir: File = File(context.cacheDir, "p2p_stream_cache")

    @Volatile
    private var sessionManager: SessionManager? = null

    @Volatile
    private var currentConfig: CodecFilterConfig = CodecFilterConfig()

    @Volatile
    private var currentTelemetry: SocPerformanceTelemetry = SocPerformanceTelemetry()

    private var telemetryJob: Job? = null

    private val managedSwarms = ConcurrentHashMap<String, ManagedSwarm>()

    private val _swarms = MutableStateFlow<List<TorrentSwarmUiState>>(emptyList())
    val swarms: StateFlow<List<TorrentSwarmUiState>> = _swarms.asStateFlow()

    private val _engineStatus = MutableStateFlow(TorrentEngineStatus())
    val engineStatus: StateFlow<TorrentEngineStatus> = _engineStatus.asStateFlow()

    val activeSwarmCount: Int
        get() = managedSwarms.size

    val hasActiveReaders: Boolean
        get() = managedSwarms.values.any { it.activeReaders.get() > 0 }

    data class ParsedMagnet(
        val infoHash: String,
        val displayName: String?,
        val trackers: List<String>,
        val rawMagnet: String
    )

    data class PreparedTorrentFile(
        val infoHash: String,
        val displayName: String,
        val fileIndex: Int,
        val fileName: String,
        val localFile: File,
        val fileSize: Long,
        val fileOffsetInTorrent: Long,
        val pieceLength: Int,
        val firstPiece: Int,
        val lastPiece: Int,
        val totalPieces: Int,
        val mimeType: String
    )

    data class TorrentStatsSnapshot(
        val infoHash: String,
        val name: String,
        val downloadSpeed: Long,
        val uploadSpeed: Long,
        val downloadedBytes: Long,
        val uploadedBytes: Long,
        val peers: Int,
        val seeders: Int,
        val progress: Double,
        val streamName: String,
        val streamLen: Long,
        val streamProgress: Double,
        val files: List<TorrentFileEntry>,
        val guessedFileIdx: Int
    )

    private data class TorrentFileLayout(
        val index: Int,
        val relativePath: String,
        val name: String,
        val sizeBytes: Long,
        val offsetInTorrent: Long,
        val firstPiece: Int,
        val lastPiece: Int,
        val isVideo: Boolean
    )

    private data class TorrentMetadataSnapshot(
        val name: String,
        val pieceLength: Int,
        val numPieces: Int,
        val layouts: List<TorrentFileLayout>,
        val entries: List<TorrentFileEntry>,
        val guessedFileIndex: Int
    )

    private class ManagedSwarm(
        val infoHash: String,
        @Volatile var displayName: String,
        val saveDir: File,
        @Volatile var selectedFileIndex: Int = -1,
        @Volatile var handle: TorrentHandle? = null,
        @Volatile var metadata: TorrentMetadataSnapshot? = null,
        @Volatile var errorMessage: String? = null,
        val metadataReady: CompletableDeferred<TorrentMetadataSnapshot?> = CompletableDeferred(),
        val activeReaders: AtomicInteger = AtomicInteger(0),
        val lastAccessedMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        val pieceWaiters: ConcurrentHashMap<Int, CompletableDeferred<Unit>> = ConcurrentHashMap(),
        @Volatile var lastPrioritizedPiece: Int = -1,
        @Volatile var firstFilePiece: Int = 0,
        @Volatile var lastFilePiece: Int = 0,
        @Volatile var readAheadEndPiece: Int = 0,
        @Volatile var latestStats: TorrentStatsSnapshot? = null
    )

    private fun <T> runOnEngineThreadBlocking(timeoutSec: Long = 10L, fallback: T, block: () -> T): T {
        if (Thread.currentThread() === engineThreadRef.get()) {
            return try {
                block()
            } catch (t: Throwable) {
                logNativeError("Direct engine call failed", t)
                fallback
            }
        }
        return try {
            torrentExecutor.submit(Callable {
                try {
                    block()
                } catch (t: Throwable) {
                    logNativeError("Serialized engine call failed", t)
                    fallback
                }
            }).get(timeoutSec, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            logNativeError("Engine call timed out or failed", t)
            fallback
        }
    }

    private fun logP2p(
        message: String,
        level: DiagnosticLogLevel = DiagnosticLogLevel.INFO,
        detail: String? = null,
        throwable: Throwable? = null,
        flush: Boolean = false
    ) {
        diagnostics?.record(
            level = level,
            category = DiagnosticLogCategory.P2P,
            message = message,
            detail = detail,
            throwable = throwable,
            flushImmediately = flush
        )
    }

    private fun logNativeError(message: String, t: Throwable) {
        Log.e(TAG, message, t)
        logP2p(message, level = DiagnosticLogLevel.ERROR, throwable = t, flush = true)
    }

    fun start(config: CodecFilterConfig = currentConfig) {
        currentConfig = config
        if (!config.p2pEnabled) return
        runOnEngineThreadBlocking(fallback = Unit) {
            startOnEngineThread(config)
        }
    }

    private fun startOnEngineThread(config: CodecFilterConfig) {
        if (!config.p2pEnabled) return
        if (sessionManager?.isRunning == true) {
            applyDynamicSettingsOnEngineThread(config)
            return
        }
        try {
            if (legacyCacheDir.exists()) {
                deleteDirectoryContents(legacyCacheDir)
            }
            if (!cacheRootDir.exists()) {
                cacheRootDir.mkdirs()
            }
            logP2p("Starting native libtorrent4j session (dir=${cacheRootDir.name})", flush = true)
            val manager = SessionManager()
            manager.addListener(createAlertListener())
            val sp = buildInitialSettingsPack(config)
            manager.start(SessionParams(sp))
            sessionManager = manager
            _engineStatus.value = _engineStatus.value.copy(
                isRunning = true,
                nativeLibraryAvailable = true,
                lastError = null
            )
            logP2p("Native libtorrent4j session online", flush = true)
            startTelemetryLoop()
        } catch (t: Throwable) {
            logNativeError("Failed to start libtorrent4j session", t)
            sessionManager = null
            _engineStatus.value = _engineStatus.value.copy(
                isRunning = false,
                nativeLibraryAvailable = t !is UnsatisfiedLinkError && t !is NoClassDefFoundError,
                lastError = t.message ?: "Native BitTorrent engine unavailable"
            )
        }
    }

    fun applyConfig(config: CodecFilterConfig) {
        currentConfig = config
        if (!config.p2pEnabled) {
            stopAndPurgeAll()
            return
        }
        engineScope.launch {
            if (sessionManager?.isRunning == true) {
                applyDynamicSettingsOnEngineThread(config)
            }
        }
    }

    fun applyRuntimeTelemetry(telemetry: SocPerformanceTelemetry) {
        val prev = currentTelemetry
        currentTelemetry = telemetry
        // Only apply safe runtime limits dynamically; never mutate aio_threads mid-stream
        val changed = prev.effectiveP2pMaxConnections != telemetry.effectiveP2pMaxConnections ||
            prev.tvPriorityActive != telemetry.tvPriorityActive ||
            prev.resolvedTcpBufferKb != telemetry.resolvedTcpBufferKb
        if (!changed) return
        engineScope.launch {
            if (sessionManager?.isRunning == true) {
                applyDynamicSettingsOnEngineThread(currentConfig)
            }
        }
    }

    fun stopAndPurgeAll() {
        telemetryJob?.cancel()
        telemetryJob = null
        runOnEngineThreadBlocking(fallback = Unit) {
            val mgr = sessionManager
            managedSwarms.values.forEach { swarm ->
                swarm.metadataReady.complete(null)
                swarm.pieceWaiters.values.forEach { it.complete(Unit) }
                swarm.pieceWaiters.clear()
                val h = swarm.handle
                swarm.handle = null
                if (mgr != null && h != null && runCatching { h.isValid }.getOrDefault(false)) {
                    runCatching { mgr.remove(h, SessionHandle.DELETE_FILES) }
                }
            }
            managedSwarms.clear()
            if (mgr != null) {
                runCatching { mgr.stop() }
            }
            sessionManager = null
            deleteDirectoryContents(cacheRootDir)
            deleteDirectoryContents(legacyCacheDir)
            _swarms.value = emptyList()
            _engineStatus.value = _engineStatus.value.copy(
                isRunning = false,
                dhtNodes = 0,
                activeSwarmCount = 0,
                totalDownloadRateBps = 0L,
                totalUploadRateBps = 0L,
                totalDownloadedBytes = 0L,
                totalUploadedBytes = 0L,
                totalConnectedPeers = 0,
                totalConnectedSeeders = 0,
                totalPiecesCompleted = 0,
                totalPiecesCount = 0,
                cacheBytes = 0L
            )
            logP2p("Stopped P2P engine and purged temporary cache", flush = true)
        }
    }

    /**
     * Ensures the given infoHash/magnet is actively joined in the P2P swarm.
     */
    fun ensureTorrentStarted(
        infoHashRaw: String,
        displayName: String? = null,
        extraTrackers: List<String> = emptyList(),
        magnetUri: String? = null
    ): Boolean {
        val hash = infoHashRaw.trim().lowercase(Locale.US)
        if (!isValidHexInfoHash(hash)) return false
        if (!currentConfig.p2pEnabled) return false

        return runOnEngineThreadBlocking(timeoutSec = 12L, fallback = false) {
            ensureTorrentStartedOnEngineThread(hash, displayName, extraTrackers, magnetUri)
        }
    }

    private fun ensureTorrentStartedOnEngineThread(
        hash: String,
        displayName: String?,
        extraTrackers: List<String>,
        magnetUri: String?
    ): Boolean {
        if (sessionManager?.isRunning != true) {
            startOnEngineThread(currentConfig)
        }
        val mgr = sessionManager ?: return false
        if (!mgr.isRunning) return false

        val existing = managedSwarms[hash]
        if (existing != null) {
            existing.lastAccessedMs.set(System.currentTimeMillis())
            if (!displayName.isNullOrBlank() && existing.displayName.startsWith("Torrent ")) {
                existing.displayName = displayName
            }
            val handle = existing.handle
            if (handle != null && runCatching { handle.isValid }.getOrDefault(false) && extraTrackers.isNotEmpty()) {
                extraTrackers.distinct().take(12).forEach { tracker ->
                    runCatching { handle.addTracker(AnnounceEntry(tracker)) }
                }
            }
            return true
        }

        val saveDir = File(cacheRootDir, hash).apply { mkdirs() }
        val initialTitle = displayName?.takeIf { it.isNotBlank() } ?: "Torrent ${hash.take(8).uppercase(Locale.US)}"
        val swarm = ManagedSwarm(
            infoHash = hash,
            displayName = initialTitle,
            saveDir = saveDir
        )
        val raced = managedSwarms.putIfAbsent(hash, swarm)
        if (raced != null) {
            raced.lastAccessedMs.set(System.currentTimeMillis())
            return true
        }

        val mergedTrackers = (extraTrackers + DEFAULT_TRACKERS)
            .map { it.trim() }
            .filter { it.startsWith("udp://") || it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
            .take(18)

        val resolvedMagnet = buildMagnetUri(hash, displayName, mergedTrackers, magnetUri)

        return try {
            // Validate magnet syntax natively before handing to SessionManager.download()
            val ec = error_code()
            libtorrent.parse_magnet_uri(resolvedMagnet, ec)
            if (ec.value() != 0) {
                val errMsg = "Invalid magnet URI (${ec.message()})"
                logP2p("Magnet validation failed for ${hash.take(8)}: $errMsg", level = DiagnosticLogLevel.ERROR, flush = true)
                swarm.errorMessage = errMsg
                swarm.metadataReady.complete(null)
                publishUiSnapshotOnEngineThread()
                return false
            }

            logP2p("Joining P2P swarm ${hash.take(8)} (${mergedTrackers.size} trackers)", flush = true)
            val existingHandle = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
            if (existingHandle != null && runCatching { existingHandle.isValid }.getOrDefault(false)) {
                attachHandleOnEngineThread(swarm, existingHandle)
            } else {
                val flags = TorrentFlags.AUTO_MANAGED
                    .or_(TorrentFlags.UPDATE_SUBSCRIBE)
                    .or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                mgr.download(resolvedMagnet, saveDir, flags)
                val found = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
                if (found != null && runCatching { found.isValid }.getOrDefault(false)) {
                    attachHandleOnEngineThread(swarm, found)
                }
            }
            publishUiSnapshotOnEngineThread()
            true
        } catch (t: Throwable) {
            logNativeError("Failed to add torrent ${hash.take(8)}", t)
            swarm.errorMessage = t.message ?: "Unable to join P2P swarm"
            swarm.metadataReady.complete(null)
            publishUiSnapshotOnEngineThread()
            false
        }
    }

    /**
     * Starts a torrent from a pasted magnet URI or raw 40-char hex infoHash.
     */
    fun addFromMagnetOrHash(input: String, customTitle: String? = null): ParsedMagnet? {
        val parsed = parseMagnetOrHash(input) ?: return null
        val title = customTitle?.takeIf { it.isNotBlank() } ?: parsed.displayName
        val ok = ensureTorrentStarted(
            infoHashRaw = parsed.infoHash,
            displayName = title,
            extraTrackers = parsed.trackers,
            magnetUri = parsed.rawMagnet
        )
        return if (ok) parsed else null
    }

    fun selectFileForSwarm(infoHash: String, fileIndex: Int) {
        engineScope.launch {
            val swarm = managedSwarms[infoHash.lowercase(Locale.US)] ?: return@launch
            val meta = swarm.metadata ?: return@launch
            val layout = meta.layouts.getOrNull(fileIndex) ?: return@launch
            swarm.selectedFileIndex = fileIndex
            swarm.lastAccessedMs.set(System.currentTimeMillis())
            swarm.firstFilePiece = layout.firstPiece
            swarm.lastFilePiece = layout.lastPiece
            swarm.lastPrioritizedPiece = layout.firstPiece
            val handle = swarm.handle
            if (handle != null && runCatching { handle.isValid }.getOrDefault(false)) {
                applySingleFilePriorityOnEngineThread(handle, meta.layouts.size, fileIndex)
                boostHeadAndTailPiecesOnEngineThread(handle, layout.firstPiece, layout.lastPiece, meta.pieceLength)
            }
            logP2p("Switched swarm ${infoHash.take(8)} to file #$fileIndex (${layout.name})", flush = true)
            publishUiSnapshotOnEngineThread()
        }
    }

    fun removeSwarm(infoHash: String) {
        val hash = infoHash.lowercase(Locale.US)
        runOnEngineThreadBlocking(fallback = Unit) {
            removeSwarmOnEngineThread(hash)
        }
    }

    private fun removeSwarmOnEngineThread(hash: String) {
        val swarm = managedSwarms.remove(hash) ?: return
        swarm.metadataReady.complete(null)
        swarm.pieceWaiters.values.forEach { it.complete(Unit) }
        swarm.pieceWaiters.clear()
        val mgr = sessionManager
        val h = swarm.handle
        swarm.handle = null
        if (mgr != null && h != null && runCatching { h.isValid }.getOrDefault(false)) {
            runCatching { mgr.remove(h, SessionHandle.DELETE_FILES) }
        }
        deleteDirectoryContents(swarm.saveDir)
        runCatching { swarm.saveDir.delete() }
        logP2p("Removed swarm ${hash.take(8)} and cleaned temp files", flush = true)
        publishUiSnapshotOnEngineThread()
    }

    /**
     * Purges idle swarms (or all swarms when forceAll=true) and sweeps temp files.
     */
    fun purgeSwarms(forceAll: Boolean = false): Int {
        return runOnEngineThreadBlocking(fallback = 0) {
            purgeSwarmsOnEngineThread(forceAll)
        }
    }

    private fun purgeSwarmsOnEngineThread(forceAll: Boolean): Int {
        val now = System.currentTimeMillis()
        val idleLimitMs = currentConfig.p2pIdlePurgeMinutes.coerceAtLeast(1) * 60_000L
        val toRemove = managedSwarms.values.filter { swarm ->
            if (forceAll) {
                true
            } else {
                swarm.activeReaders.get() == 0 && (now - swarm.lastAccessedMs.get()) >= idleLimitMs
            }
        }.map { it.infoHash }

        toRemove.forEach { removeSwarmOnEngineThread(it) }
        if (forceAll && managedSwarms.isEmpty()) {
            deleteDirectoryContents(cacheRootDir)
            deleteDirectoryContents(legacyCacheDir)
        }
        publishUiSnapshotOnEngineThread()
        return toRemove.size
    }

    fun getP2pCacheSizeBytes(): Long = directorySizeBytes(cacheRootDir)

    /**
     * Waits for torrent metadata (file table & piece layout) up to timeoutMs.
     */
    suspend fun awaitMetadata(infoHashRaw: String, timeoutMs: Long = 35_000L): List<TorrentFileEntry>? {
        val hash = infoHashRaw.lowercase(Locale.US)
        val swarm = managedSwarms[hash] ?: return null
        swarm.lastAccessedMs.set(System.currentTimeMillis())

        val existing = swarm.metadata
        if (existing != null) return existing.entries

        val resolved = withTimeoutOrNull(timeoutMs) {
            val poller = engineScope.launch {
                while (isActive && !swarm.metadataReady.isCompleted) {
                    val mgr = sessionManager
                    if (mgr != null && mgr.isRunning) {
                        val h = swarm.handle ?: runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
                        if (h != null && runCatching { h.isValid }.getOrDefault(false)) {
                            attachHandleOnEngineThread(swarm, h)
                            if (swarm.metadata != null) break
                        }
                    }
                    delay(450L)
                }
            }
            try {
                swarm.metadataReady.await()
            } finally {
                poller.cancel()
            }
        }
        return resolved?.entries
    }

    /**
     * Prepares a specific file inside a torrent for sequential HTTP 206 streaming.
     */
    suspend fun prepareFileForStreaming(
        infoHashRaw: String,
        requestedFileIdx: Int,
        extraTrackers: List<String> = emptyList(),
        strictMp4Mime: Boolean = false,
        metadataTimeoutMs: Long = 40_000L
    ): PreparedTorrentFile? {
        val hash = infoHashRaw.lowercase(Locale.US)
        logP2p("Preparing P2P stream ${hash.take(8)} file=#$requestedFileIdx", flush = true)
        val started = withContext(torrentDispatcher) {
            ensureTorrentStartedOnEngineThread(hash, null, extraTrackers, null)
        }
        if (!started) return null
        awaitMetadata(hash, timeoutMs = metadataTimeoutMs) ?: run {
            logP2p("Metadata timeout for ${hash.take(8)} after ${metadataTimeoutMs}ms", level = DiagnosticLogLevel.WARN, flush = true)
            return null
        }

        return withContext(torrentDispatcher) {
            val swarm = managedSwarms[hash] ?: return@withContext null
            val meta = swarm.metadata ?: return@withContext null
            val handle = swarm.handle ?: return@withContext null
            if (!runCatching { handle.isValid }.getOrDefault(false)) return@withContext null
            if (meta.layouts.isEmpty()) return@withContext null

            val resolvedIdx = if (requestedFileIdx in meta.layouts.indices) {
                requestedFileIdx
            } else {
                meta.guessedFileIndex.coerceIn(0, meta.layouts.lastIndex)
            }
            val layout = meta.layouts[resolvedIdx]

            if (swarm.selectedFileIndex != resolvedIdx) {
                swarm.selectedFileIndex = resolvedIdx
                swarm.lastPrioritizedPiece = -1
                applySingleFilePriorityOnEngineThread(handle, meta.layouts.size, resolvedIdx)
            }
            swarm.firstFilePiece = layout.firstPiece
            swarm.lastFilePiece = layout.lastPiece
            swarm.lastAccessedMs.set(System.currentTimeMillis())

            // Boost opening (~4 MB) & closing (~2 MB) pieces for MP4 moov / MKV Cues
            boostHeadAndTailPiecesOnEngineThread(handle, layout.firstPiece, layout.lastPiece, meta.pieceLength)

            val localFile = File(swarm.saveDir, layout.relativePath)
            val mime = inferVideoMime(layout.relativePath, strictMp4Mime)
            publishUiSnapshotOnEngineThread()

            logP2p(
                "Prepared file #$resolvedIdx (${layout.name}, ${layout.sizeBytes / (1024 * 1024)} MB, pieces ${layout.firstPiece}..${layout.lastPiece})",
                flush = true
            )

            PreparedTorrentFile(
                infoHash = hash,
                displayName = swarm.displayName,
                fileIndex = resolvedIdx,
                fileName = layout.name,
                localFile = localFile,
                fileSize = layout.sizeBytes,
                fileOffsetInTorrent = layout.offsetInTorrent,
                pieceLength = meta.pieceLength,
                firstPiece = layout.firstPiece,
                lastPiece = layout.lastPiece,
                totalPieces = meta.numPieces,
                mimeType = mime
            )
        }
    }

    fun beginStreamRead(infoHash: String) {
        val hash = infoHash.lowercase(Locale.US)
        val swarm = managedSwarms[hash] ?: return
        val readers = swarm.activeReaders.incrementAndGet()
        swarm.lastAccessedMs.set(System.currentTimeMillis())
        logP2p("TV stream read started on ${hash.take(8)} (activeReaders=$readers)", flush = true)
        engineScope.launch { publishUiSnapshotOnEngineThread() }
    }

    fun endStreamRead(infoHash: String) {
        val hash = infoHash.lowercase(Locale.US)
        val swarm = managedSwarms[hash] ?: return
        val next = swarm.activeReaders.decrementAndGet().coerceAtLeast(0)
        swarm.activeReaders.set(next)
        swarm.lastAccessedMs.set(System.currentTimeMillis())
        logP2p("TV stream read ended on ${hash.take(8)} (activeReaders=$next)")
        engineScope.launch { publishUiSnapshotOnEngineThread() }
    }

    /**
     * Prioritizes a sliding sequential piece window starting at [pieceIndex] and suspends
     * until [pieceIndex] is verified locally by libtorrent (or timeout/cancel occurs).
     */
    suspend fun awaitPieceReady(
        prepared: PreparedTorrentFile,
        pieceIndex: Int,
        timeoutMs: Long = 45_000L
    ): Boolean {
        val swarm = managedSwarms[prepared.infoHash] ?: return false
        val clampedPiece = pieceIndex.coerceIn(prepared.firstPiece, prepared.lastPiece)
        swarm.lastAccessedMs.set(System.currentTimeMillis())

        // Prioritize sliding window & check immediate availability on the serial engine thread
        val alreadyReady = withContext(torrentDispatcher) {
            val handle = swarm.handle ?: return@withContext null
            if (!runCatching { handle.isValid }.getOrDefault(false)) return@withContext null
            if (swarm.lastPrioritizedPiece != clampedPiece) {
                swarm.lastPrioritizedPiece = clampedPiece
                prioritizeSlidingWindowOnEngineThread(
                    handle = handle,
                    cursorPiece = clampedPiece,
                    firstPiece = prepared.firstPiece,
                    lastPiece = prepared.lastPiece,
                    pieceLength = prepared.pieceLength
                )
            }
            runCatching { handle.havePiece(clampedPiece) }.getOrDefault(false)
        } ?: return false

        if (alreadyReady) return true

        val deadlineAt = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineAt) {
            if (!managedSwarms.containsKey(prepared.infoHash)) return false
            val waiter = swarm.pieceWaiters.computeIfAbsent(clampedPiece) { CompletableDeferred() }
            withTimeoutOrNull(750L) {
                waiter.await()
            }
            if (waiter.isCompleted) {
                swarm.pieceWaiters.remove(clampedPiece, waiter)
            }
            val nowReady = withContext(torrentDispatcher) {
                val h = swarm.handle ?: return@withContext null
                if (!runCatching { h.isValid }.getOrDefault(false)) return@withContext null
                runCatching { h.havePiece(clampedPiece) }.getOrDefault(false)
            } ?: return false
            if (nowReady) return true
        }

        return withContext(torrentDispatcher) {
            val h = swarm.handle ?: return@withContext false
            if (!runCatching { h.isValid }.getOrDefault(false)) return@withContext false
            runCatching { h.havePiece(clampedPiece) }.getOrDefault(false)
        }
    }

    fun getStatsSnapshot(infoHashRaw: String, fileIdx: Int? = null): TorrentStatsSnapshot? {
        val hash = infoHashRaw.lowercase(Locale.US)
        val swarm = managedSwarms[hash] ?: return null
        val cached = swarm.latestStats
        if (cached != null && fileIdx == null) return cached
        return runOnEngineThreadBlocking(timeoutSec = 3L, fallback = cached) {
            buildStatsSnapshotOnEngineThread(swarm, fileIdx)
        }
    }

    private fun buildStatsSnapshotOnEngineThread(swarm: ManagedSwarm, fileIdx: Int?): TorrentStatsSnapshot {
        val handle = swarm.handle
        val st = if (handle != null && runCatching { handle.isValid }.getOrDefault(false)) {
            runCatching { handle.status() }.getOrNull()
        } else null
        val meta = swarm.metadata
        val entries = meta?.entries ?: emptyList()
        val guessedIdx = meta?.guessedFileIndex ?: 0
        val targetIdx = when {
            fileIdx != null && fileIdx in entries.indices -> fileIdx
            swarm.selectedFileIndex in entries.indices -> swarm.selectedFileIndex
            else -> guessedIdx
        }
        val selectedFile = entries.getOrNull(targetIdx)
        val progress = st?.progress()?.toDouble() ?: 0.0

        val snap = TorrentStatsSnapshot(
            infoHash = swarm.infoHash,
            name = swarm.displayName,
            downloadSpeed = st?.downloadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L,
            uploadSpeed = st?.uploadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L,
            downloadedBytes = st?.totalPayloadDownload() ?: 0L,
            uploadedBytes = st?.totalPayloadUpload() ?: 0L,
            peers = st?.numPeers() ?: 0,
            seeders = st?.numSeeds() ?: 0,
            progress = progress,
            streamName = selectedFile?.name ?: swarm.displayName,
            streamLen = selectedFile?.sizeBytes ?: 0L,
            streamProgress = progress,
            files = entries,
            guessedFileIdx = guessedIdx
        )
        if (fileIdx == null) {
            swarm.latestStats = snap
        }
        return snap
    }

    /**
     * CRITICAL CRASH FIX:
     * Never call synchronous handle.status(), handle.peerInfo(), handle.addTracker(),
     * or publishUiSnapshot() directly from libtorrent's native alert callback thread!
     * Extract only lightweight primitives and dispatch onto `engineScope`.
     */
    private fun createAlertListener(): AlertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.PIECE_FINISHED.swig(),
            AlertType.TORRENT_ERROR.swig()
        )

        override fun alert(alert: Alert<*>) {
            try {
                when (alert) {
                    is PieceFinishedAlert -> {
                        val h = runCatching { alert.handle() }.getOrNull() ?: return
                        if (!runCatching { h.isValid }.getOrDefault(false)) return
                        val hash = runCatching { h.infoHash().toHex().lowercase(Locale.US) }.getOrNull() ?: return
                        val pieceIdx = runCatching { alert.pieceIndex() }.getOrNull() ?: return
                        // Pure Kotlin CompletableDeferred completion is lock-free & safe
                        managedSwarms[hash]?.pieceWaiters?.remove(pieceIdx)?.complete(Unit)
                    }

                    is AddTorrentAlert -> {
                        val h = runCatching { alert.handle() }.getOrNull() ?: return
                        if (!runCatching { h.isValid }.getOrDefault(false)) return
                        val hash = runCatching { h.infoHash().toHex().lowercase(Locale.US) }.getOrNull() ?: return
                        engineScope.launch {
                            val swarm = managedSwarms[hash] ?: return@launch
                            val mgr = sessionManager ?: return@launch
                            val freshHandle = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull() ?: h
                            if (runCatching { freshHandle.isValid }.getOrDefault(false)) {
                                attachHandleOnEngineThread(swarm, freshHandle)
                            }
                        }
                    }

                    is MetadataReceivedAlert -> {
                        val h = runCatching { alert.handle() }.getOrNull() ?: return
                        if (!runCatching { h.isValid }.getOrDefault(false)) return
                        val hash = runCatching { h.infoHash().toHex().lowercase(Locale.US) }.getOrNull() ?: return
                        engineScope.launch {
                            val swarm = managedSwarms[hash] ?: return@launch
                            val mgr = sessionManager ?: return@launch
                            val freshHandle = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull() ?: h
                            if (runCatching { freshHandle.isValid }.getOrDefault(false)) {
                                extractAndStoreMetadataOnEngineThread(swarm, freshHandle)
                            }
                        }
                    }

                    is TorrentErrorAlert -> {
                        val h = runCatching { alert.handle() }.getOrNull() ?: return
                        val hash = runCatching { h.infoHash().toHex().lowercase(Locale.US) }.getOrNull() ?: return
                        val errMsg = runCatching { alert.message() }.getOrNull() ?: "BitTorrent error"
                        engineScope.launch {
                            val swarm = managedSwarms[hash] ?: return@launch
                            swarm.errorMessage = errMsg
                            logP2p("Torrent alert error on ${hash.take(8)}: $errMsg", level = DiagnosticLogLevel.ERROR, flush = true)
                            publishUiSnapshotOnEngineThread()
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Suppressed exception inside AlertListener", t)
            }
        }
    }

    private fun attachHandleOnEngineThread(swarm: ManagedSwarm, handle: TorrentHandle) {
        swarm.handle = handle
        DEFAULT_TRACKERS.take(8).forEach { tr ->
            runCatching { handle.addTracker(AnnounceEntry(tr)) }
        }
        extractAndStoreMetadataOnEngineThread(swarm, handle)
    }

    /**
     * Copies SWIG TorrentInfo immediately into pure Kotlin immutable [TorrentMetadataSnapshot]
     * so native pointers are never retained across threads or GC cycles.
     */
    private fun extractAndStoreMetadataOnEngineThread(swarm: ManagedSwarm, handle: TorrentHandle) {
        if (swarm.metadata != null) {
            swarm.metadataReady.complete(swarm.metadata)
            return
        }
        val ti: TorrentInfo = runCatching { handle.torrentFile() }.getOrNull() ?: return
        if (!runCatching { ti.isValid }.getOrDefault(false)) return

        try {
            val torrentName = runCatching { ti.name() }.getOrNull().orEmpty()
            val pieceLength = runCatching { ti.pieceLength() }.getOrDefault(262_144).coerceAtLeast(16_384)
            val totalPieces = runCatching { ti.numPieces() }.getOrDefault(1).coerceAtLeast(1)
            val fs = ti.files()
            val numFiles = fs.numFiles().coerceAtLeast(0)

            val layouts = ArrayList<TorrentFileLayout>(numFiles)
            val entries = ArrayList<TorrentFileEntry>(numFiles)
            for (i in 0 until numFiles) {
                val relPath = fs.filePath(i)
                val size = fs.fileSize(i).coerceAtLeast(0L)
                val offset = fs.fileOffset(i).coerceAtLeast(0L)
                val firstP = (offset / pieceLength).toInt().coerceIn(0, totalPieces - 1)
                val lastP = (((offset + size - 1L).coerceAtLeast(offset)) / pieceLength)
                    .toInt()
                    .coerceIn(firstP, totalPieces - 1)
                val fileName = File(relPath).name
                val videoFlag = isVideoFileName(relPath)
                layouts.add(
                    TorrentFileLayout(
                        index = i,
                        relativePath = relPath,
                        name = fileName,
                        sizeBytes = size,
                        offsetInTorrent = offset,
                        firstPiece = firstP,
                        lastPiece = lastP,
                        isVideo = videoFlag
                    )
                )
                entries.add(
                    TorrentFileEntry(
                        index = i,
                        name = fileName,
                        sizeBytes = size,
                        isVideo = videoFlag
                    )
                )
            }

            val bestVideo = layouts.filter { it.isVideo }.maxByOrNull { it.sizeBytes }
                ?: layouts.maxByOrNull { it.sizeBytes }
            val guessedIdx = bestVideo?.index ?: 0

            val snapshot = TorrentMetadataSnapshot(
                name = torrentName,
                pieceLength = pieceLength,
                numPieces = totalPieces,
                layouts = layouts,
                entries = entries,
                guessedFileIndex = guessedIdx
            )

            swarm.metadata = snapshot
            if (torrentName.isNotBlank()) {
                swarm.displayName = torrentName
            }
            if (swarm.selectedFileIndex !in layouts.indices) {
                swarm.selectedFileIndex = guessedIdx
            }

            val chosen = layouts.getOrNull(swarm.selectedFileIndex)
            if (chosen != null) {
                applySingleFilePriorityOnEngineThread(handle, layouts.size, chosen.index)
                swarm.firstFilePiece = chosen.firstPiece
                swarm.lastFilePiece = chosen.lastPiece
                swarm.lastPrioritizedPiece = chosen.firstPiece
                swarm.readAheadEndPiece = minOf(chosen.lastPiece, chosen.firstPiece + 12)
                boostHeadAndTailPiecesOnEngineThread(handle, chosen.firstPiece, chosen.lastPiece, pieceLength)
            }

            logP2p(
                "Metadata resolved for ${swarm.infoHash.take(8)}: '${swarm.displayName}' ($numFiles files, $totalPieces pieces of ${pieceLength / 1024} KB)",
                flush = true
            )
            swarm.metadataReady.complete(snapshot)
            publishUiSnapshotOnEngineThread()
        } catch (t: Throwable) {
            logNativeError("Failed extracting metadata for ${swarm.infoHash.take(8)}", t)
        }
    }

    private fun applySingleFilePriorityOnEngineThread(handle: TorrentHandle, fileCount: Int, selectedIndex: Int) {
        if (fileCount <= 0) return
        runCatching {
            val priorities = Array(fileCount) { idx ->
                if (idx == selectedIndex) Priority.DEFAULT else Priority.IGNORE
            }
            handle.prioritizeFiles(priorities)
        }.onFailure { logNativeError("prioritizeFiles failed", it) }
    }

    private fun boostHeadAndTailPiecesOnEngineThread(
        handle: TorrentHandle,
        firstPiece: Int,
        lastPiece: Int,
        pieceLength: Int
    ) {
        val headCount = ((4L * 1024L * 1024L) / pieceLength).toInt().coerceIn(2, 10)
        val tailCount = ((2L * 1024L * 1024L) / pieceLength).toInt().coerceIn(1, 5)
        runCatching {
            val headEnd = minOf(lastPiece, firstPiece + headCount - 1)
            for (p in firstPiece..headEnd) {
                if (!handle.havePiece(p)) {
                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                    handle.setPieceDeadline(p, 100 + (p - firstPiece) * 120)
                }
            }
            val tailStart = maxOf(firstPiece, lastPiece - tailCount + 1)
            for (p in tailStart..lastPiece) {
                if (!handle.havePiece(p)) {
                    handle.piecePriority(p, Priority.SIX)
                    handle.setPieceDeadline(p, 500 + (p - tailStart) * 150)
                }
            }
        }.onFailure { logNativeError("boostHeadAndTailPieces failed", it) }
    }

    private fun prioritizeSlidingWindowOnEngineThread(
        handle: TorrentHandle,
        cursorPiece: Int,
        firstPiece: Int,
        lastPiece: Int,
        pieceLength: Int
    ) {
        val effectiveReadAheadMb = currentTelemetry.resolvedReadAheadMb.coerceIn(4, 32)
        val readAheadBytes = effectiveReadAheadMb.toLong() * 1024L * 1024L
        val windowPieces = (readAheadBytes / pieceLength).toInt().coerceIn(6, 28)
        val windowEnd = minOf(lastPiece, cursorPiece + windowPieces)
        runCatching {
            for (p in cursorPiece..windowEnd) {
                if (!handle.havePiece(p)) {
                    val offset = p - cursorPiece
                    val prio = when {
                        offset <= 2 -> Priority.TOP_PRIORITY
                        offset <= 8 -> Priority.SIX
                        else -> Priority.FIVE
                    }
                    handle.piecePriority(p, prio)
                    handle.setPieceDeadline(p, 80 + offset * 150)
                }
            }
            if (cursorPiece == firstPiece && lastPiece > windowEnd) {
                val tailStart = maxOf(windowEnd + 1, lastPiece - 2)
                for (p in tailStart..lastPiece) {
                    if (!handle.havePiece(p)) {
                        handle.piecePriority(p, Priority.SIX)
                        handle.setPieceDeadline(p, 700 + (p - tailStart) * 150)
                    }
                }
            }
        }.onFailure { logNativeError("prioritizeSlidingWindow failed", it) }
    }

    private fun buildInitialSettingsPack(config: CodecFilterConfig): SettingsPack {
        val telemetry = currentTelemetry
        val uploadBps = resolveEffectiveUploadBps(config, telemetry)
        val effectivePeers = telemetry.effectiveP2pMaxConnections.coerceIn(15, 200)
        val aioThreads = telemetry.effectiveP2pAioThreads.coerceIn(2, 6)
        val sendWatermarkBytes = (telemetry.resolvedTcpBufferKb * 2 * 1024).coerceIn(131_072, 2_097_152)
        val sendLowWatermarkBytes = (telemetry.resolvedTcpBufferKb * 512).coerceIn(32_768, 524_288)
        val maxOutReqQueue = (telemetry.resolvedReadAheadMb * 32).coerceIn(250, 1000)

        return SettingsPack().apply {
            setBoolean(settings_pack.bool_types.enable_dht.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
            setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
            setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_incoming_tcp.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_outgoing_tcp.swigValue(), true)
            setInteger(settings_pack.int_types.aio_threads.swigValue(), aioThreads)
            setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), sendWatermarkBytes)
            setInteger(settings_pack.int_types.send_buffer_low_watermark.swigValue(), sendLowWatermarkBytes)
            setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), maxOutReqQueue)
            connectionsLimit(effectivePeers)
            uploadRateLimit(uploadBps)
            activeDownloads(4)
            activeSeeds(4)
            activeLimit(8)
            setString(
                settings_pack.string_types.dht_bootstrap_nodes.swigValue(),
                DHT_BOOTSTRAP_NODES
            )
        }
    }

    /**
     * Safe runtime update: adjusts only dynamic throughput/connection limits without mutating
     * `aio_threads` or `dht_bootstrap_nodes` while a TV stream is actively reading from disk.
     */
    private fun applyDynamicSettingsOnEngineThread(config: CodecFilterConfig) {
        val mgr = sessionManager ?: return
        if (!mgr.isRunning) return
        val telemetry = currentTelemetry
        val uploadBps = resolveEffectiveUploadBps(config, telemetry)
        val effectivePeers = telemetry.effectiveP2pMaxConnections.coerceIn(15, 200)
        val sendWatermarkBytes = (telemetry.resolvedTcpBufferKb * 2 * 1024).coerceIn(131_072, 2_097_152)
        val sendLowWatermarkBytes = (telemetry.resolvedTcpBufferKb * 512).coerceIn(32_768, 524_288)
        runCatching {
            val sp = SettingsPack().apply {
                connectionsLimit(effectivePeers)
                uploadRateLimit(uploadBps)
                setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), sendWatermarkBytes)
                setInteger(settings_pack.int_types.send_buffer_low_watermark.swigValue(), sendLowWatermarkBytes)
            }
            mgr.applySettings(sp)
        }.onFailure { logNativeError("applyDynamicSettings failed", it) }
    }

    private fun resolveEffectiveUploadBps(
        config: CodecFilterConfig,
        telemetry: SocPerformanceTelemetry
    ): Int {
        val baseUploadKbps = config.p2pUploadLimitKbps
        val effectiveUploadKbps = when {
            baseUploadKbps <= 0 -> if (config.adaptiveWorkloadScheduler && telemetry.tvPriorityActive) 512 else 0
            config.adaptiveWorkloadScheduler && telemetry.tvPriorityActive -> (baseUploadKbps / 2).coerceAtLeast(128)
            else -> baseUploadKbps
        }
        return if (effectiveUploadKbps <= 0) 0 else effectiveUploadKbps * 1024
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = engineScope.launch {
            var tick = 0
            while (isActive) {
                delay(1_200L)
                tick++
                publishUiSnapshotOnEngineThread(includeDetailedPeers = (tick % 2 == 0) || managedSwarms.size <= 2)
                if (tick % 10 == 0 && currentConfig.autoMemoryCleanup) {
                    purgeSwarmsOnEngineThread(forceAll = false)
                }
            }
        }
    }

    private fun publishUiSnapshotOnEngineThread(includeDetailedPeers: Boolean = true) {
        try {
            val mgr = sessionManager
            val list = managedSwarms.values
                .sortedByDescending { it.lastAccessedMs.get() }
                .map { swarm ->
                    val h = swarm.handle
                    val handleValid = h != null && runCatching { h.isValid }.getOrDefault(false)
                    val st = if (handleValid) {
                        runCatching { h.status(TorrentHandle.QUERY_PIECES) }.getOrNull()
                            ?: runCatching { h.status() }.getOrNull()
                    } else null
                    val meta = swarm.metadata
                    val progressPct = ((st?.progress() ?: 0f) * 100f).toInt().coerceIn(0, 100)
                    val downRate = st?.downloadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L
                    val upRate = st?.uploadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L
                    val totalDown = st?.totalPayloadDownload()?.coerceAtLeast(0L) ?: 0L
                    val totalUp = st?.totalPayloadUpload()?.coerceAtLeast(0L) ?: 0L
                    val status = when {
                        !swarm.errorMessage.isNullOrBlank() -> TorrentSwarmStatus.ERROR
                        meta == null -> TorrentSwarmStatus.RESOLVING_METADATA
                        swarm.activeReaders.get() > 0 -> TorrentSwarmStatus.STREAMING
                        progressPct >= 99 -> TorrentSwarmStatus.SEEDING
                        else -> TorrentSwarmStatus.BUFFERING
                    }

                    val pieceTelemetry = buildPieceTelemetryOnEngineThread(swarm, h, handleValid, st, meta, totalDown, totalUp)
                    val peersSnapshot = if (includeDetailedPeers && handleValid) {
                        extractTopPeersOnEngineThread(h)
                    } else {
                        _swarms.value.firstOrNull { it.infoHash == swarm.infoHash }?.peers.orEmpty()
                    }

                    // Keep stats cache fresh for fast Stremio /stats.json responses without extra JNI round-trips
                    val selectedFile = meta?.entries?.getOrNull(swarm.selectedFileIndex.coerceAtLeast(0))
                    swarm.latestStats = TorrentStatsSnapshot(
                        infoHash = swarm.infoHash,
                        name = swarm.displayName,
                        downloadSpeed = downRate,
                        uploadSpeed = upRate,
                        downloadedBytes = totalDown,
                        uploadedBytes = totalUp,
                        peers = st?.numPeers() ?: peersSnapshot.size,
                        seeders = st?.numSeeds() ?: peersSnapshot.count { it.isSeeder },
                        progress = (st?.progress() ?: 0f).toDouble(),
                        streamName = selectedFile?.name ?: swarm.displayName,
                        streamLen = selectedFile?.sizeBytes ?: 0L,
                        streamProgress = (st?.progress() ?: 0f).toDouble(),
                        files = meta?.entries ?: emptyList(),
                        guessedFileIdx = meta?.guessedFileIndex ?: 0
                    )

                    TorrentSwarmUiState(
                        infoHash = swarm.infoHash,
                        displayName = swarm.displayName,
                        status = status,
                        selectedFileIndex = swarm.selectedFileIndex.coerceAtLeast(0),
                        files = meta?.entries ?: emptyList(),
                        downloadRateBps = downRate,
                        uploadRateBps = upRate,
                        connectedPeers = st?.numPeers() ?: peersSnapshot.size,
                        connectedSeeders = st?.numSeeds() ?: peersSnapshot.count { it.isSeeder },
                        progressPercent = progressPct,
                        totalDownloadedBytes = totalDown,
                        totalUploadedBytes = totalUp,
                        activeStreamReaders = swarm.activeReaders.get(),
                        lastAccessedMs = swarm.lastAccessedMs.get(),
                        errorMessage = swarm.errorMessage,
                        pieceTelemetry = pieceTelemetry,
                        peers = peersSnapshot
                    )
                }
            _swarms.value = list
            _engineStatus.value = TorrentEngineStatus(
                isRunning = mgr?.isRunning == true,
                dhtNodes = runCatching { mgr?.dhtNodes()?.toInt() ?: 0 }.getOrDefault(0),
                activeSwarmCount = list.size,
                totalDownloadRateBps = list.sumOf { it.downloadRateBps },
                totalUploadRateBps = list.sumOf { it.uploadRateBps },
                totalDownloadedBytes = list.sumOf { it.totalDownloadedBytes },
                totalUploadedBytes = list.sumOf { it.totalUploadedBytes },
                totalConnectedPeers = list.sumOf { it.connectedPeers },
                totalConnectedSeeders = list.sumOf { it.connectedSeeders },
                totalPiecesCompleted = list.sumOf { it.pieceTelemetry.piecesCompleted },
                totalPiecesCount = list.sumOf { it.pieceTelemetry.totalPieces },
                cacheBytes = getP2pCacheSizeBytes(),
                nativeLibraryAvailable = _engineStatus.value.nativeLibraryAvailable,
                lastError = _engineStatus.value.lastError
            )
        } catch (t: Throwable) {
            logNativeError("Error during P2P telemetry snapshot", t)
        }
    }

    private fun extractTopPeersOnEngineThread(handle: TorrentHandle?): List<TorrentPeerSnapshot> {
        if (handle == null) return emptyList()
        return try {
            val rawPeers = handle.peerInfo() ?: return emptyList()
            rawPeers.mapNotNull { peer ->
                val endpoint = runCatching { peer.ip() }.getOrNull().orEmpty().trim()
                if (endpoint.isBlank()) return@mapNotNull null
                val rawClient = runCatching { peer.client() }.getOrNull().orEmpty().trim()
                val cleanClient = rawClient.ifBlank { "BitTorrent Peer" }.take(28)
                val downBps = runCatching { peer.downSpeed().toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                val upBps = runCatching { peer.upSpeed().toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                val totalDown = runCatching { peer.totalDownload().coerceAtLeast(0L) }.getOrDefault(0L)
                val totalUp = runCatching { peer.totalUpload().coerceAtLeast(0L) }.getOrDefault(0L)
                val progress = runCatching { (peer.progress() * 100f).toInt().coerceIn(0, 100) }.getOrDefault(0)
                TorrentPeerSnapshot(
                    endpoint = endpoint,
                    clientName = cleanClient,
                    downloadRateBps = downBps,
                    uploadRateBps = upBps,
                    totalDownloadedBytes = totalDown,
                    totalUploadedBytes = totalUp,
                    progressPercent = progress,
                    isSeeder = progress >= 99
                )
            }
                .sortedWith(
                    compareByDescending<TorrentPeerSnapshot> { it.downloadRateBps + it.uploadRateBps }
                        .thenByDescending { it.progressPercent }
                )
                .take(16)
        } catch (t: Throwable) {
            logNativeError("peerInfo query suppressed", t)
            emptyList()
        }
    }

    private fun buildPieceTelemetryOnEngineThread(
        swarm: ManagedSwarm,
        handle: TorrentHandle?,
        handleValid: Boolean,
        status: org.libtorrent4j.TorrentStatus?,
        meta: TorrentMetadataSnapshot?,
        totalDown: Long,
        totalUp: Long
    ): TorrentPieceTelemetry {
        val totalTorrentPieces = meta?.numPieces?.coerceAtLeast(0) ?: 0
        val pieceLen = meta?.pieceLength?.coerceAtLeast(0) ?: 0
        val ratio = if (totalDown > 0L) (totalUp.toFloat() / totalDown.toFloat()) else 0f
        if (totalTorrentPieces <= 0 || handle == null || !handleValid) {
            return TorrentPieceTelemetry(
                piecesCompleted = status?.numPieces() ?: 0,
                totalPieces = totalTorrentPieces,
                pieceLengthBytes = pieceLen,
                shareRatio = ratio
            )
        }
        val firstP = swarm.firstFilePiece.coerceIn(0, totalTorrentPieces - 1)
        val lastP = swarm.lastFilePiece.coerceIn(firstP, totalTorrentPieces - 1)
        val spanCount = (lastP - firstP + 1).coerceAtLeast(1)
        val readStart = swarm.lastPrioritizedPiece.coerceIn(firstP, lastP)
        val readAheadWindow = ((currentTelemetry.resolvedReadAheadMb.coerceIn(4, 32).toLong() * 1024L * 1024L) /
            pieceLen.coerceAtLeast(16_384)).toInt().coerceIn(4, 28)
        val readEnd = minOf(lastP, readStart + readAheadWindow)
        swarm.readAheadEndPiece = readEnd

        val bitfield = runCatching { status?.pieces() }.getOrNull()
        val bitfieldSize = runCatching { bitfield?.size() ?: 0 }.getOrDefault(0)
        // If bitfield is unavailable, avoid thousands of per-piece JNI calls on huge 4K torrents
        val canUseBitfield = bitfield != null && bitfieldSize > 0
        val hasPieceFn: (Int) -> Boolean = { idx ->
            if (canUseBitfield && idx in 0 until bitfieldSize) {
                runCatching { bitfield.getBit(idx) }.getOrDefault(false)
            } else {
                false
            }
        }

        val binCount = minOf(64, spanCount)
        val bins = ArrayList<PieceBinState>(binCount)
        var completedInFile = 0
        if (canUseBitfield) {
            for (b in 0 until binCount) {
                val binStart = firstP + ((b.toLong() * spanCount) / binCount).toInt()
                val binEnd = (firstP + (((b + 1).toLong() * spanCount) / binCount).toInt() - 1)
                    .coerceIn(binStart, lastP)
                val binTotal = (binEnd - binStart + 1).coerceAtLeast(1)
                var binDone = 0
                var overlapsReadAhead = false
                for (p in binStart..binEnd) {
                    if (hasPieceFn(p)) {
                        binDone++
                        completedInFile++
                    }
                    if (p in readStart..readEnd) {
                        overlapsReadAhead = true
                    }
                }
                val state = when {
                    binDone >= binTotal -> PieceBinState.READY
                    overlapsReadAhead && binDone == 0 -> PieceBinState.PRIORITIZED
                    binDone > 0 -> PieceBinState.PARTIAL
                    else -> PieceBinState.EMPTY
                }
                bins.add(state)
            }
        } else {
            completedInFile = (status?.numPieces() ?: 0).coerceIn(0, spanCount)
            for (b in 0 until binCount) {
                val binStart = firstP + ((b.toLong() * spanCount) / binCount).toInt()
                val binEnd = (firstP + (((b + 1).toLong() * spanCount) / binCount).toInt() - 1)
                    .coerceIn(binStart, lastP)
                val overlapsReadAhead = readStart <= binEnd && readEnd >= binStart
                bins.add(if (overlapsReadAhead) PieceBinState.PRIORITIZED else PieceBinState.EMPTY)
            }
        }

        return TorrentPieceTelemetry(
            piecesCompleted = completedInFile,
            totalPieces = spanCount,
            pieceLengthBytes = pieceLen,
            firstFilePiece = firstP,
            lastFilePiece = lastP,
            readAheadStartPiece = readStart,
            readAheadEndPiece = readEnd,
            shareRatio = ratio,
            pieceMapBins = bins
        )
    }

    private fun buildMagnetUri(
        infoHash: String,
        displayName: String?,
        trackers: List<String>,
        rawMagnet: String?
    ): String {
        val sb = StringBuilder()
        if (!rawMagnet.isNullOrBlank() && rawMagnet.startsWith("magnet:?", ignoreCase = true)) {
            sb.append(rawMagnet)
        } else {
            sb.append("magnet:?xt=urn:btih:").append(infoHash)
            if (!displayName.isNullOrBlank()) {
                sb.append("&dn=").append(URLEncoder.encode(displayName, "UTF-8"))
            }
        }
        val existingLower = sb.toString().lowercase(Locale.US)
        trackers.forEach { tr ->
            val encoded = URLEncoder.encode(tr, "UTF-8")
            if (!existingLower.contains(encoded.lowercase(Locale.US))) {
                sb.append("&tr=").append(encoded)
            }
        }
        return sb.toString()
    }

    private fun inferVideoMime(fileName: String, strictMp4Mime: Boolean): String {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
            lower.endsWith(".mkv") -> if (strictMp4Mime) "video/x-matroska" else "video/x-matroska"
            lower.endsWith(".webm") -> "video/webm"
            lower.endsWith(".avi") -> "video/x-msvideo"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".ts") || lower.endsWith(".m2ts") -> "video/mp2t"
            else -> "video/mp4"
        }
    }

    private fun isVideoFileName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return VIDEO_EXTENSIONS.any { lower.endsWith(it) }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    private fun deleteDirectoryContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
    }

    companion object {
        private const val TAG = "TorrentStreamEngine"

        private val HEX_40_REGEX = Regex("^[a-fA-F0-9]{40}$")
        private val BASE32_32_REGEX = Regex("^[A-Z2-7]{32}$")

        private val VIDEO_EXTENSIONS = listOf(
            ".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v", ".ts", ".m2ts", ".mpg", ".mpeg", ".flv", ".wmv"
        )

        private const val DHT_BOOTSTRAP_NODES =
            "router.bittorrent.com:6881,dht.transmissionbt.com:6881,router.utorrent.com:6881,dht.aelitis.com:6881"

        private val DEFAULT_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://tracker.moeking.me:6969/announce",
            "udp://explodie.org:6969/announce"
        )

        fun isValidHexInfoHash(value: String): Boolean = HEX_40_REGEX.matches(value.trim())

        fun parseMagnetOrHash(input: String): ParsedMagnet? {
            val trimmed = input.trim()
            if (HEX_40_REGEX.matches(trimmed)) {
                val hash = trimmed.lowercase(Locale.US)
                return ParsedMagnet(
                    infoHash = hash,
                    displayName = null,
                    trackers = emptyList(),
                    rawMagnet = "magnet:?xt=urn:btih:$hash"
                )
            }
            if (!trimmed.startsWith("magnet:?", ignoreCase = true)) return null

            val query = trimmed.substringAfter('?', "")
            var hash: String? = null
            var name: String? = null
            val trackers = mutableListOf<String>()

            query.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val key = pair.substring(0, eq).lowercase(Locale.US)
                    val rawVal = pair.substring(eq + 1)
                    val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                    when (key) {
                        "xt" -> {
                            val lower = decoded.lowercase(Locale.US)
                            if (lower.startsWith("urn:btih:")) {
                                val candidate = decoded.substringAfterLast(':').trim()
                                hash = when {
                                    HEX_40_REGEX.matches(candidate) -> candidate.lowercase(Locale.US)
                                    BASE32_32_REGEX.matches(candidate.uppercase(Locale.US)) ->
                                        base32ToHex(candidate.uppercase(Locale.US))
                                    else -> null
                                }
                            }
                        }
                        "dn" -> if (decoded.isNotBlank()) name = decoded
                        "tr" -> if (decoded.isNotBlank()) trackers.add(decoded)
                    }
                }
            }

            val resolvedHash = hash ?: return null
            return ParsedMagnet(
                infoHash = resolvedHash,
                displayName = name,
                trackers = trackers.distinct(),
                rawMagnet = trimmed
            )
        }

        private fun base32ToHex(base32: String): String? {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
            val out = ByteArray(20)
            var buffer = 0
            var bitsLeft = 0
            var outIdx = 0
            for (ch in base32) {
                val v = alphabet.indexOf(ch)
                if (v < 0) return null
                buffer = (buffer shl 5) or v
                bitsLeft += 5
                if (bitsLeft >= 8) {
                    if (outIdx < out.size) {
                        out[outIdx++] = ((buffer shr (bitsLeft - 8)) and 0xFF).toByte()
                    }
                    bitsLeft -= 8
                }
            }
            if (outIdx != 20) return null
            return out.joinToString("") { "%02x".format(it) }
        }
    }
}
