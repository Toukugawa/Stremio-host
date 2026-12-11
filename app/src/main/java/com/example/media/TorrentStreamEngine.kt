package com.example.media

import android.content.Context
import android.util.Log
import com.example.data.model.CodecFilterConfig
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentFileEntry
import com.example.data.model.TorrentSwarmStatus
import com.example.data.model.TorrentSwarmUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Native BitTorrent sequential streaming engine powered by libtorrent4j.
 * Turns P2P swarms (from Stremio TV infoHash routes or in-app magnet links)
 * into seekable local byte-range streams with head+tail+sliding-window piece
 * prioritization, balanced seeding while online, and automatic cache purging.
 */
class TorrentStreamEngine(
    private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Any()

    private val cacheRootDir: File = File(context.cacheDir, "p2p_stream_cache")

    @Volatile
    private var sessionManager: SessionManager? = null

    @Volatile
    private var currentConfig: CodecFilterConfig = CodecFilterConfig()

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

    private class ManagedSwarm(
        val infoHash: String,
        @Volatile var displayName: String,
        val saveDir: File,
        @Volatile var selectedFileIndex: Int = -1,
        @Volatile var handle: TorrentHandle? = null,
        @Volatile var torrentInfo: TorrentInfo? = null,
        @Volatile var files: List<TorrentFileEntry> = emptyList(),
        @Volatile var guessedFileIndex: Int = 0,
        @Volatile var errorMessage: String? = null,
        val metadataReady: CompletableDeferred<TorrentInfo?> = CompletableDeferred(),
        val activeReaders: AtomicInteger = AtomicInteger(0),
        val lastAccessedMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        val pieceWaiters: ConcurrentHashMap<Int, CompletableDeferred<Unit>> = ConcurrentHashMap(),
        @Volatile var lastPrioritizedPiece: Int = -1
    )

    fun start(config: CodecFilterConfig = currentConfig) {
        currentConfig = config
        if (!config.p2pEnabled) return
        synchronized(sessionLock) {
            if (sessionManager?.isRunning == true) {
                applySessionSettingsLocked(config)
                return
            }
            try {
                if (!cacheRootDir.exists()) {
                    cacheRootDir.mkdirs()
                }
                val manager = SessionManager()
                manager.addListener(createAlertListener())
                val sp = buildSettingsPack(config)
                manager.start(SessionParams(sp))
                sessionManager = manager
                _engineStatus.value = _engineStatus.value.copy(
                    isRunning = true,
                    nativeLibraryAvailable = true,
                    lastError = null
                )
                startTelemetryLoop()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start libtorrent4j session", t)
                sessionManager = null
                _engineStatus.value = _engineStatus.value.copy(
                    isRunning = false,
                    nativeLibraryAvailable = t !is UnsatisfiedLinkError,
                    lastError = t.message ?: "Native BitTorrent engine unavailable"
                )
            }
        }
    }

    fun applyConfig(config: CodecFilterConfig) {
        currentConfig = config
        if (!config.p2pEnabled) {
            stopAndPurgeAll()
            return
        }
        synchronized(sessionLock) {
            if (sessionManager?.isRunning == true) {
                applySessionSettingsLocked(config)
            }
        }
    }

    fun stopAndPurgeAll() {
        telemetryJob?.cancel()
        telemetryJob = null
        synchronized(sessionLock) {
            val mgr = sessionManager
            managedSwarms.values.forEach { swarm ->
                swarm.metadataReady.complete(null)
                swarm.pieceWaiters.values.forEach { it.complete(Unit) }
                swarm.pieceWaiters.clear()
                val h = swarm.handle
                if (mgr != null && h != null && h.isValid) {
                    runCatching { mgr.remove(h, SessionHandle.DELETE_FILES) }
                }
            }
            managedSwarms.clear()
            if (mgr != null) {
                runCatching { mgr.stop() }
            }
            sessionManager = null
        }
        deleteDirectoryContents(cacheRootDir)
        _swarms.value = emptyList()
        _engineStatus.value = _engineStatus.value.copy(
            isRunning = false,
            dhtNodes = 0,
            activeSwarmCount = 0,
            totalDownloadRateBps = 0L,
            totalUploadRateBps = 0L,
            cacheBytes = 0L
        )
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

        if (sessionManager?.isRunning != true) {
            start(currentConfig)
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
            if (handle != null && handle.isValid && extraTrackers.isNotEmpty()) {
                extraTrackers.distinct().forEach { tracker ->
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

        val resolvedMagnet = buildMagnetUri(hash, displayName, mergedTrackers, magnetUri)

        return try {
            // Check if libtorrent already holds this handle
            val existingHandle = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
            if (existingHandle != null && existingHandle.isValid) {
                attachHandle(swarm, existingHandle)
            } else {
                mgr.download(resolvedMagnet, saveDir, TorrentFlags.AUTO_MANAGED)
                // Also resolve handle shortly if already registered synchronously
                val found = runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
                if (found != null && found.isValid) {
                    attachHandle(swarm, found)
                }
            }
            publishUiSnapshot()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to add torrent $hash", e)
            swarm.errorMessage = e.message ?: "Unable to join P2P swarm"
            swarm.metadataReady.complete(null)
            publishUiSnapshot()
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
        val swarm = managedSwarms[infoHash.lowercase(Locale.US)] ?: return
        val ti = swarm.torrentInfo ?: return
        if (fileIndex !in 0 until ti.numFiles()) return
        swarm.selectedFileIndex = fileIndex
        swarm.lastAccessedMs.set(System.currentTimeMillis())
        swarm.lastPrioritizedPiece = -1
        val handle = swarm.handle
        if (handle != null && handle.isValid) {
            applySingleFilePriority(handle, ti, fileIndex)
        }
        publishUiSnapshot()
    }

    fun removeSwarm(infoHash: String) {
        val hash = infoHash.lowercase(Locale.US)
        val swarm = managedSwarms.remove(hash) ?: return
        swarm.metadataReady.complete(null)
        swarm.pieceWaiters.values.forEach { it.complete(Unit) }
        swarm.pieceWaiters.clear()
        synchronized(sessionLock) {
            val mgr = sessionManager
            val h = swarm.handle
            if (mgr != null && h != null && h.isValid) {
                runCatching { mgr.remove(h, SessionHandle.DELETE_FILES) }
            }
        }
        deleteDirectoryContents(swarm.saveDir)
        runCatching { swarm.saveDir.delete() }
        publishUiSnapshot()
    }

    /**
     * Purges idle swarms (or all swarms when forceAll=true) and sweeps temp files.
     * Returns number of swarms removed.
     */
    fun purgeSwarms(forceAll: Boolean = false): Int {
        val now = System.currentTimeMillis()
        val idleLimitMs = currentConfig.p2pIdlePurgeMinutes.coerceAtLeast(1) * 60_000L
        val toRemove = managedSwarms.values.filter { swarm ->
            if (forceAll) {
                true
            } else {
                swarm.activeReaders.get() == 0 && (now - swarm.lastAccessedMs.get()) >= idleLimitMs
            }
        }.map { it.infoHash }

        toRemove.forEach { removeSwarm(it) }
        if (forceAll && managedSwarms.isEmpty()) {
            deleteDirectoryContents(cacheRootDir)
        }
        publishUiSnapshot()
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

        val existing = swarm.torrentInfo
        if (existing != null) return swarm.files

        // Poll handle periodically alongside deferred in case metadata arrived before listener attached
        val resolved = withTimeoutOrNull(timeoutMs) {
            val poller = scope.launch {
                while (isActive && !swarm.metadataReady.isCompleted) {
                    val mgr = sessionManager
                    if (mgr != null && mgr.isRunning) {
                        val h = swarm.handle ?: runCatching { mgr.find(Sha1Hash.parseHex(hash)) }.getOrNull()
                        if (h != null && h.isValid) {
                            attachHandle(swarm, h)
                            val ti = runCatching { h.torrentFile() }.getOrNull()
                            if (ti != null && ti.isValid) {
                                onMetadataAvailable(swarm, h, ti)
                                break
                            }
                        }
                    }
                    delay(400L)
                }
            }
            try {
                swarm.metadataReady.await()
            } finally {
                poller.cancel()
            }
        }
        return if (resolved != null) swarm.files else null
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
        if (!ensureTorrentStarted(hash, extraTrackers = extraTrackers)) return null
        awaitMetadata(hash, timeoutMs = metadataTimeoutMs) ?: return null

        val swarm = managedSwarms[hash] ?: return null
        val ti = swarm.torrentInfo ?: return null
        val handle = swarm.handle ?: return null
        if (!handle.isValid) return null

        val fs = ti.files()
        val numFiles = fs.numFiles()
        if (numFiles <= 0) return null

        val resolvedIdx = if (requestedFileIdx in 0 until numFiles) {
            requestedFileIdx
        } else {
            swarm.guessedFileIndex.coerceIn(0, numFiles - 1)
        }

        if (swarm.selectedFileIndex != resolvedIdx) {
            swarm.selectedFileIndex = resolvedIdx
            swarm.lastPrioritizedPiece = -1
            applySingleFilePriority(handle, ti, resolvedIdx)
        }
        swarm.lastAccessedMs.set(System.currentTimeMillis())

        val filePath = fs.filePath(resolvedIdx)
        val fileSize = fs.fileSize(resolvedIdx)
        val fileOffset = fs.fileOffset(resolvedIdx)
        val pieceLength = ti.pieceLength().coerceAtLeast(16_384)
        val totalPieces = ti.numPieces().coerceAtLeast(1)
        val firstPiece = (fileOffset / pieceLength).toInt().coerceIn(0, totalPieces - 1)
        val lastPiece = (((fileOffset + fileSize - 1L).coerceAtLeast(fileOffset)) / pieceLength)
            .toInt()
            .coerceIn(firstPiece, totalPieces - 1)

        // Immediately boost head (~4 MB) and tail (~2 MB) pieces for MP4 moov / MKV Cues
        boostHeadAndTailPieces(handle, firstPiece, lastPiece, pieceLength)

        val localFile = File(swarm.saveDir, filePath)
        val mime = inferVideoMime(filePath, strictMp4Mime)
        publishUiSnapshot()

        return PreparedTorrentFile(
            infoHash = hash,
            displayName = swarm.displayName,
            fileIndex = resolvedIdx,
            fileName = File(filePath).name,
            localFile = localFile,
            fileSize = fileSize,
            fileOffsetInTorrent = fileOffset,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece,
            totalPieces = totalPieces,
            mimeType = mime
        )
    }

    fun beginStreamRead(infoHash: String) {
        val swarm = managedSwarms[infoHash.lowercase(Locale.US)] ?: return
        swarm.activeReaders.incrementAndGet()
        swarm.lastAccessedMs.set(System.currentTimeMillis())
        publishUiSnapshot()
    }

    fun endStreamRead(infoHash: String) {
        val swarm = managedSwarms[infoHash.lowercase(Locale.US)] ?: return
        val next = swarm.activeReaders.decrementAndGet()
        if (next < 0) swarm.activeReaders.set(0)
        swarm.lastAccessedMs.set(System.currentTimeMillis())
        publishUiSnapshot()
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
        val handle = swarm.handle ?: return false
        if (!handle.isValid) return false

        val clampedPiece = pieceIndex.coerceIn(prepared.firstPiece, prepared.lastPiece)
        swarm.lastAccessedMs.set(System.currentTimeMillis())

        // Always push sliding window deadlines forward when playback cursor advances or seeks
        if (swarm.lastPrioritizedPiece != clampedPiece) {
            swarm.lastPrioritizedPiece = clampedPiece
            prioritizeSlidingWindow(
                handle = handle,
                cursorPiece = clampedPiece,
                firstPiece = prepared.firstPiece,
                lastPiece = prepared.lastPiece,
                pieceLength = prepared.pieceLength
            )
        }

        if (runCatching { handle.havePiece(clampedPiece) }.getOrDefault(false)) {
            return true
        }

        val deadlineAt = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineAt) {
            if (!managedSwarms.containsKey(prepared.infoHash) || !handle.isValid) return false
            if (runCatching { handle.havePiece(clampedPiece) }.getOrDefault(false)) {
                return true
            }
            val waiter = swarm.pieceWaiters.computeIfAbsent(clampedPiece) { CompletableDeferred() }
            withTimeoutOrNull(750L) {
                waiter.await()
            }
            if (waiter.isCompleted) {
                swarm.pieceWaiters.remove(clampedPiece, waiter)
            }
        }
        return runCatching { handle.havePiece(clampedPiece) }.getOrDefault(false)
    }

    fun getStatsSnapshot(infoHashRaw: String, fileIdx: Int? = null): TorrentStatsSnapshot? {
        val hash = infoHashRaw.lowercase(Locale.US)
        val swarm = managedSwarms[hash] ?: return null
        val handle = swarm.handle
        val st = if (handle != null && handle.isValid) runCatching { handle.status() }.getOrNull() else null
        val targetIdx = when {
            fileIdx != null && fileIdx in swarm.files.indices -> fileIdx
            swarm.selectedFileIndex in swarm.files.indices -> swarm.selectedFileIndex
            else -> swarm.guessedFileIndex
        }
        val selectedFile = swarm.files.getOrNull(targetIdx)
        val progress = st?.progress()?.toDouble() ?: 0.0

        return TorrentStatsSnapshot(
            infoHash = hash,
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
            files = swarm.files,
            guessedFileIdx = swarm.guessedFileIndex
        )
    }

    private fun createAlertListener(): AlertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.PIECE_FINISHED.swig(),
            AlertType.TORRENT_ERROR.swig()
        )

        override fun alert(alert: Alert<*>) {
            when (alert) {
                is AddTorrentAlert -> {
                    val h = alert.handle()
                    if (h != null && h.isValid) {
                        val hash = h.infoHash().toHex().lowercase(Locale.US)
                        val swarm = managedSwarms[hash] ?: return
                        attachHandle(swarm, h)
                    }
                }
                is MetadataReceivedAlert -> {
                    val h = alert.handle()
                    if (h != null && h.isValid) {
                        val hash = h.infoHash().toHex().lowercase(Locale.US)
                        val swarm = managedSwarms[hash] ?: return
                        val ti = runCatching { h.torrentFile() }.getOrNull()
                        if (ti != null && ti.isValid) {
                            onMetadataAvailable(swarm, h, ti)
                        }
                    }
                }
                is PieceFinishedAlert -> {
                    val h = alert.handle()
                    if (h != null && h.isValid) {
                        val hash = h.infoHash().toHex().lowercase(Locale.US)
                        val swarm = managedSwarms[hash] ?: return
                        val pieceIdx = alert.pieceIndex()
                        swarm.pieceWaiters.remove(pieceIdx)?.complete(Unit)
                    }
                }
                is TorrentErrorAlert -> {
                    val h = alert.handle()
                    if (h != null && h.isValid) {
                        val hash = h.infoHash().toHex().lowercase(Locale.US)
                        val swarm = managedSwarms[hash] ?: return
                        swarm.errorMessage = alert.message()
                        publishUiSnapshot()
                    }
                }
            }
        }
    }

    private fun attachHandle(swarm: ManagedSwarm, handle: TorrentHandle) {
        swarm.handle = handle
        DEFAULT_TRACKERS.forEach { tr ->
            runCatching { handle.addTracker(AnnounceEntry(tr)) }
        }
        val ti = runCatching { handle.torrentFile() }.getOrNull()
        if (ti != null && ti.isValid) {
            onMetadataAvailable(swarm, handle, ti)
        }
    }

    private fun onMetadataAvailable(swarm: ManagedSwarm, handle: TorrentHandle, ti: TorrentInfo) {
        if (swarm.torrentInfo != null) {
            swarm.metadataReady.complete(swarm.torrentInfo)
            return
        }
        swarm.torrentInfo = ti
        if (ti.name().isNotBlank()) {
            swarm.displayName = ti.name()
        }
        val fs = ti.files()
        val entries = buildList {
            for (i in 0 until fs.numFiles()) {
                val path = fs.filePath(i)
                val size = fs.fileSize(i)
                add(
                    TorrentFileEntry(
                        index = i,
                        name = File(path).name,
                        sizeBytes = size,
                        isVideo = isVideoFileName(path)
                    )
                )
            }
        }
        swarm.files = entries
        val bestVideo = entries.filter { it.isVideo }.maxByOrNull { it.sizeBytes }
            ?: entries.maxByOrNull { it.sizeBytes }
        val guessed = bestVideo?.index ?: 0
        swarm.guessedFileIndex = guessed
        if (swarm.selectedFileIndex !in entries.indices) {
            swarm.selectedFileIndex = guessed
        }

        // Focus bandwidth on selected file & boost opening + closing container pieces
        applySingleFilePriority(handle, ti, swarm.selectedFileIndex)

        val pieceLength = ti.pieceLength().coerceAtLeast(16_384)
        val totalPieces = ti.numPieces().coerceAtLeast(1)
        val fileOffset = fs.fileOffset(swarm.selectedFileIndex)
        val fileSize = fs.fileSize(swarm.selectedFileIndex)
        val firstPiece = (fileOffset / pieceLength).toInt().coerceIn(0, totalPieces - 1)
        val lastPiece = (((fileOffset + fileSize - 1L).coerceAtLeast(fileOffset)) / pieceLength)
            .toInt()
            .coerceIn(firstPiece, totalPieces - 1)
        boostHeadAndTailPieces(handle, firstPiece, lastPiece, pieceLength)

        swarm.metadataReady.complete(ti)
        publishUiSnapshot()
    }

    private fun applySingleFilePriority(handle: TorrentHandle, ti: TorrentInfo, selectedIndex: Int) {
        runCatching {
            val count = ti.numFiles()
            val priorities = Array(count) { idx ->
                if (idx == selectedIndex) Priority.DEFAULT else Priority.IGNORE
            }
            handle.prioritizeFiles(priorities)
        }
    }

    private fun boostHeadAndTailPieces(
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
        }
    }

    private fun prioritizeSlidingWindow(
        handle: TorrentHandle,
        cursorPiece: Int,
        firstPiece: Int,
        lastPiece: Int,
        pieceLength: Int
    ) {
        val readAheadBytes = currentConfig.readAheadMb.coerceIn(4, 32).toLong() * 1024L * 1024L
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
            // Ensure file tail stays ready for container index / seeking
            if (cursorPiece == firstPiece && lastPiece > windowEnd) {
                val tailStart = maxOf(windowEnd + 1, lastPiece - 2)
                for (p in tailStart..lastPiece) {
                    if (!handle.havePiece(p)) {
                        handle.piecePriority(p, Priority.SIX)
                        handle.setPieceDeadline(p, 700 + (p - tailStart) * 150)
                    }
                }
            }
        }
    }

    private fun buildSettingsPack(config: CodecFilterConfig): SettingsPack {
        val uploadBps = if (config.p2pUploadLimitKbps <= 0) 0 else config.p2pUploadLimitKbps * 1024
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
            connectionsLimit(config.p2pMaxConnections.coerceIn(15, 200))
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

    private fun applySessionSettingsLocked(config: CodecFilterConfig) {
        val mgr = sessionManager ?: return
        if (!mgr.isRunning) return
        runCatching {
            val sp = buildSettingsPack(config)
            mgr.applySettings(sp)
        }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            var tick = 0
            while (isActive) {
                delay(1_000L)
                tick++
                publishUiSnapshot()
                if (tick % 10 == 0 && currentConfig.autoMemoryCleanup) {
                    purgeSwarms(forceAll = false)
                }
            }
        }
    }

    private fun publishUiSnapshot() {
        val mgr = sessionManager
        val list = managedSwarms.values
            .sortedByDescending { it.lastAccessedMs.get() }
            .map { swarm ->
                val h = swarm.handle
                val st = if (h != null && h.isValid) runCatching { h.status() }.getOrNull() else null
                val progressPct = ((st?.progress() ?: 0f) * 100f).toInt().coerceIn(0, 100)
                val downRate = st?.downloadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L
                val upRate = st?.uploadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L
                val status = when {
                    !swarm.errorMessage.isNullOrBlank() -> TorrentSwarmStatus.ERROR
                    swarm.torrentInfo == null -> TorrentSwarmStatus.RESOLVING_METADATA
                    swarm.activeReaders.get() > 0 -> TorrentSwarmStatus.STREAMING
                    progressPct >= 99 -> TorrentSwarmStatus.SEEDING
                    else -> TorrentSwarmStatus.BUFFERING
                }
                TorrentSwarmUiState(
                    infoHash = swarm.infoHash,
                    displayName = swarm.displayName,
                    status = status,
                    selectedFileIndex = swarm.selectedFileIndex.coerceAtLeast(0),
                    files = swarm.files,
                    downloadRateBps = downRate,
                    uploadRateBps = upRate,
                    connectedPeers = st?.numPeers() ?: 0,
                    connectedSeeders = st?.numSeeds() ?: 0,
                    progressPercent = progressPct,
                    totalDownloadedBytes = st?.totalPayloadDownload() ?: 0L,
                    totalUploadedBytes = st?.totalPayloadUpload() ?: 0L,
                    activeStreamReaders = swarm.activeReaders.get(),
                    lastAccessedMs = swarm.lastAccessedMs.get(),
                    errorMessage = swarm.errorMessage
                )
            }
        _swarms.value = list
        _engineStatus.value = TorrentEngineStatus(
            isRunning = mgr?.isRunning == true,
            dhtNodes = runCatching { mgr?.dhtNodes()?.toInt() ?: 0 }.getOrDefault(0),
            activeSwarmCount = list.size,
            totalDownloadRateBps = list.sumOf { it.downloadRateBps },
            totalUploadRateBps = list.sumOf { it.uploadRateBps },
            cacheBytes = getP2pCacheSizeBytes(),
            nativeLibraryAvailable = _engineStatus.value.nativeLibraryAvailable,
            lastError = _engineStatus.value.lastError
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

        private val VIDEO_EXTENSIONS = listOf(
            ".mp4", ".mkv", ".m4v", ".webm", ".avi", ".mov", ".ts", ".m2ts", ".wmv", ".flv"
        )

        private const val DHT_BOOTSTRAP_NODES =
            "router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.aelitis.com:6881"

        private val DEFAULT_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.tiny-vps.com:6969/announce",
            "udp://explodie.org:6969/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://tracker.dler.org:6969/announce",
            "https://tracker.tamersunion.org:443/announce"
        )

        fun isValidHexInfoHash(value: String): Boolean {
            if (value.length != 40) return false
            return value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }

        fun parseMagnetOrHash(input: String): ParsedMagnet? {
            val trimmed = input.trim()
            if (isValidHexInfoHash(trimmed)) {
                val hash = trimmed.lowercase(Locale.US)
                return ParsedMagnet(
                    infoHash = hash,
                    displayName = null,
                    trackers = emptyList(),
                    rawMagnet = "magnet:?xt=urn:btih:$hash"
                )
            }
            if (!trimmed.startsWith("magnet:?", ignoreCase = true)) return null
            val query = trimmed.substringAfter("?", "")
            var rawHash: String? = null
            var displayName: String? = null
            val trackers = mutableListOf<String>()

            query.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val key = pair.substring(0, eq).lowercase(Locale.US)
                    val value = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }
                        .getOrDefault(pair.substring(eq + 1))
                    when (key) {
                        "xt" -> {
                            val prefix = "urn:btih:"
                            if (value.startsWith(prefix, ignoreCase = true)) {
                                rawHash = value.substring(prefix.length).trim()
                            }
                        }
                        "dn" -> if (value.isNotBlank()) displayName = value
                        "tr" -> if (value.isNotBlank()) trackers.add(value)
                    }
                }
            }
            val hexHash = rawHash?.let { candidate ->
                when {
                    isValidHexInfoHash(candidate) -> candidate.lowercase(Locale.US)
                    candidate.length == 32 -> base32ToHex(candidate)
                    else -> null
                }
            } ?: return null

            return ParsedMagnet(
                infoHash = hexHash,
                displayName = displayName,
                trackers = trackers.distinct(),
                rawMagnet = trimmed
            )
        }

        private fun base32ToHex(base32: String): String? {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
            val cleaned = base32.uppercase(Locale.US).trimEnd('=')
            var buffer = 0
            var bitsLeft = 0
            val out = ArrayList<Byte>(20)
            for (ch in cleaned) {
                val idx = alphabet.indexOf(ch)
                if (idx < 0) return null
                buffer = (buffer shl 5) or idx
                bitsLeft += 5
                if (bitsLeft >= 8) {
                    bitsLeft -= 8
                    out.add(((buffer shr bitsLeft) and 0xFF).toByte())
                }
            }
            if (out.size != 20) return null
            return out.joinToString("") { "%02x".format(it) }
        }
    }
}
