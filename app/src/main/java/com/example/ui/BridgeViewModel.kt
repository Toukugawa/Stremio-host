package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.StreamBridgeApp
import com.example.data.db.BridgedMediaEntity
import com.example.data.db.RequestLogEntity
import com.example.data.model.BridgeMediaStatus
import com.example.data.model.CodecFilterConfig
import com.example.data.model.HardwareCodecInfo
import com.example.data.model.SelfTestCheck
import com.example.data.model.ServerStats
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentSwarmUiState
import com.example.data.model.TvProfile
import com.example.diagnostics.CrashReportSummary
import com.example.diagnostics.DiagnosticLogEntry
import com.example.media.ActiveTranscodeJob
import com.example.media.TorrentStreamEngine
import com.example.server.StreamBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

class BridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StreamBridgeApp
    private val repository = app.repository
    private val codecInspector = app.codecInspector
    private val hardwareTranscoder = app.hardwareTranscoder
    private val diskRangeCache = app.diskRangeCache
    private val httpServer = app.httpServer
    private val torrentEngine = app.torrentEngine
    private val lanDiscovery = app.lanDiscoveryHelper
    private val selfTester = app.selfTester
    private val diagnosticRecorder = app.diagnosticLogRecorder

    val serverStats: StateFlow<ServerStats> = httpServer.stats
    val activeSwarms: StateFlow<List<TorrentSwarmUiState>> = torrentEngine.swarms
    val torrentEngineStatus: StateFlow<TorrentEngineStatus> = torrentEngine.engineStatus
    val diagnosticEvents: StateFlow<List<DiagnosticLogEntry>> = diagnosticRecorder.events
    val latestCrash: StateFlow<CrashReportSummary?> = diagnosticRecorder.latestCrash
    val unacknowledgedCrash: StateFlow<CrashReportSummary?> = diagnosticRecorder.unacknowledgedCrash
    val sessionStartMs: Long = diagnosticRecorder.sessionStartMs

    private val _redactLocalIps = MutableStateFlow(true)
    val redactLocalIps: StateFlow<Boolean> = _redactLocalIps.asStateFlow()

    val config: StateFlow<CodecFilterConfig> = repository.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = CodecFilterConfig()
    )

    val bridgedMedia: StateFlow<List<BridgedMediaEntity>> = repository.bridgedMediaFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val requestLogs: StateFlow<List<RequestLogEntity>> = repository.requestLogsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val activeTranscode: StateFlow<ActiveTranscodeJob?> = hardwareTranscoder.activeJob

    val memoryReport: StateFlow<com.example.data.model.MemoryCleanupReport> = app.sessionMemoryCleaner.report

    val socTelemetry: StateFlow<SocPerformanceTelemetry> = app.socPerformanceMonitor.telemetry

    private val _detectedSoc = MutableStateFlow(app.socPerformanceMonitor.detectedSoc)
    val detectedSoc: StateFlow<com.example.data.model.DetectedSocInfo> = _detectedSoc.asStateFlow()

    private val _hardwareCodecs = MutableStateFlow<List<HardwareCodecInfo>>(emptyList())
    val hardwareCodecs: StateFlow<List<HardwareCodecInfo>> = _hardwareCodecs.asStateFlow()

    private val _selfTestChecks = MutableStateFlow<List<SelfTestCheck>>(emptyList())
    val selfTestChecks: StateFlow<List<SelfTestCheck>> = _selfTestChecks.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _isRunningSelfTest = MutableStateFlow(false)
    val isRunningSelfTest: StateFlow<Boolean> = _isRunningSelfTest.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _titleInput = MutableStateFlow("")
    val titleInput: StateFlow<String> = _titleInput.asStateFlow()

    init {
        refreshNetwork()
        viewModelScope.launch(Dispatchers.Default) {
            _hardwareCodecs.value = codecInspector.inspectDeviceHardwareCodecs()
        }
    }

    fun onUrlInputChange(value: String) {
        _urlInput.value = value
    }

    fun onTitleInputChange(value: String) {
        _titleInput.value = value
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun refreshNetwork() {
        viewModelScope.launch(Dispatchers.IO) {
            val ip = lanDiscovery.resolveLocalLanIp()
            httpServer.updateLanIp(ip)
            httpServer.refreshStorageStats()
        }
    }

    fun toggleServer() {
        if (serverStats.value.isRunning) {
            StreamBridgeService.stop(app)
            _snackbarMessage.value = "StreamBridge server stopped"
        } else {
            refreshNetwork()
            StreamBridgeService.start(app)
            _snackbarMessage.value = "Starting LAN streaming server on port ${config.value.serverPort}..."
        }
    }

    fun restartServerIfRunning() {
        if (serverStats.value.isRunning) {
            StreamBridgeService.start(app)
            _snackbarMessage.value = "Server restarted with updated configuration"
        }
    }

    fun probeAndBridgeRemoteUrl() {
        val trimmed = _urlInput.value.trim()
        val title = _titleInput.value.trim().takeIf { it.isNotBlank() }

        // Handle pasted magnet:? links or 40-char BitTorrent infoHashes directly via P2P engine
        val parsedMagnet = TorrentStreamEngine.parseMagnetOrHash(trimmed)
        if (parsedMagnet != null) {
            viewModelScope.launch(Dispatchers.IO) {
                val cfg = repository.getConfig()
                if (!cfg.p2pEnabled) {
                    repository.updateConfig { it.copy(p2pEnabled = true) }
                }
                if (!serverStats.value.isRunning) {
                    StreamBridgeService.start(app)
                }
                torrentEngine.start(repository.getConfig())
                val added = torrentEngine.addFromMagnetOrHash(trimmed, title)
                if (added != null) {
                    _urlInput.value = ""
                    _titleInput.value = ""
                    httpServer.refreshStorageStats()
                    val label = title ?: added.displayName ?: added.infoHash.take(8)
                    _snackbarMessage.value = "Joined P2P swarm: $label — copy TV stream or open in Stremio"
                } else {
                    _snackbarMessage.value = torrentEngine.engineStatus.value.lastError
                        ?: "Could not start P2P swarm for that magnet link"
                }
            }
            return
        }

        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            _snackbarMessage.value = "Enter an http://, https://, magnet: link, or 40-char infoHash"
            return
        }
        probeAndSave(
            sourceUri = trimmed,
            isLocalFile = false,
            customTitle = title
        )
    }

    fun selectTorrentFile(infoHash: String, fileIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            torrentEngine.selectFileForSwarm(infoHash, fileIndex)
            _snackbarMessage.value = "Switched P2P stream to file #$fileIndex"
        }
    }

    fun removeTorrentSwarm(infoHash: String) {
        viewModelScope.launch(Dispatchers.IO) {
            torrentEngine.removeSwarm(infoHash)
            httpServer.refreshStorageStats()
            _snackbarMessage.value = "Stopped P2P swarm and purged temp cache"
        }
    }

    fun purgeP2pCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val count = torrentEngine.purgeSwarms(forceAll = true)
            httpServer.refreshStorageStats()
            _snackbarMessage.value = if (count > 0) {
                "Purged $count P2P swarm(s) and temp cache"
            } else {
                "Cleared P2P temporary cache"
            }
        }
    }

    fun probeAndBridgeLocalUri(uri: Uri) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        probeAndSave(
            sourceUri = uri.toString(),
            isLocalFile = true,
            customTitle = null
        )
    }

    private fun probeAndSave(
        sourceUri: String,
        isLocalFile: Boolean,
        customTitle: String?
    ) {
        if (_isProbing.value) return
        viewModelScope.launch {
            _isProbing.value = true
            try {
                val cfg = repository.getConfig()
                val probe = codecInspector.probeMedia(
                    sourceUri = sourceUri,
                    isLocalFile = isLocalFile,
                    config = cfg,
                    customTitle = customTitle
                )
                val id = UUID.randomUUID().toString().take(8)
                val status = if (probe.requiresBridgeProcessing) {
                    BridgeMediaStatus.PROBED.name
                } else {
                    BridgeMediaStatus.DIRECT_READY.name
                }
                val entity = BridgedMediaEntity(
                    id = id,
                    title = probe.title,
                    sourceUri = probe.sourceUri,
                    isLocalFile = probe.isLocalFile,
                    containerFormat = probe.containerFormat,
                    videoMime = probe.videoMime,
                    audioMime = probe.audioMime,
                    width = probe.width,
                    height = probe.height,
                    durationMs = probe.durationMs,
                    contentLengthBytes = probe.contentLengthBytes,
                    needsVideoTranscode = probe.needsVideoTranscode,
                    needsAudioTranscode = probe.needsAudioTranscode,
                    needsContainerRemux = probe.needsContainerRemux,
                    verdictTitle = probe.verdictTitle,
                    verdictDetail = probe.verdictDetail,
                    status = status
                )
                repository.upsertMedia(entity)
                if (!isLocalFile) {
                    _urlInput.value = ""
                    _titleInput.value = ""
                }
                if (cfg.autoTranscodeOnProbe && probe.requiresBridgeProcessing && activeTranscode.value == null) {
                    startTranscode(entity, forceFull = false)
                    _snackbarMessage.value = "Auto-transcoding ${probe.title} for ${cfg.tvProfile.title}..."
                } else {
                    _snackbarMessage.value = "${probe.title}: ${probe.verdictTitle}"
                }
            } catch (e: Exception) {
                _snackbarMessage.value = "Probe failed: ${e.message ?: "Unable to read media"}"
            } finally {
                _isProbing.value = false
            }
        }
    }

    fun startTranscode(media: BridgedMediaEntity, forceFull: Boolean = false) {
        viewModelScope.launch {
            val cfg = repository.getConfig()
            hardwareTranscoder.startTranscode(
                media = media,
                config = cfg,
                forceFullTranscode = forceFull
            ) { success, message ->
                httpServer.refreshStorageStats()
                _snackbarMessage.value = if (success) {
                    "Ready for TV: $message"
                } else {
                    "Transcode error: $message"
                }
            }
        }
    }

    fun cancelTranscode() {
        hardwareTranscoder.cancelActiveTranscode()
        _snackbarMessage.value = "Transcode cancelled"
    }

    fun deleteMedia(media: BridgedMediaEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            media.transcodedFilePath?.let { path ->
                runCatching { File(path).delete() }
            }
            runCatching { diskRangeCache.dirtyFragFileForMedia(media.id).delete() }
            repository.deleteMedia(media.id)
            httpServer.refreshStorageStats()
            _snackbarMessage.value = "Removed ${media.title}"
        }
    }

    fun applyTvProfile(profile: TvProfile) {
        viewModelScope.launch {
            repository.applyTvProfile(profile)
            reEvaluateLibraryWithCurrentConfig()
            _snackbarMessage.value = "Applied profile: ${profile.title}"
        }
    }

    fun updateConfig(transform: (CodecFilterConfig) -> CodecFilterConfig) {
        viewModelScope.launch {
            val prevCfg = repository.getConfig()
            repository.updateConfig(transform)
            val newCfg = repository.getConfig()
            httpServer.updateDownstreamLimitMbps(newCfg.downstreamLimitMbps)
            val codecRulesChanged = prevCfg.tvProfile != newCfg.tvProfile ||
                prevCfg.transcodeHevcToH264 != newCfg.transcodeHevcToH264 ||
                prevCfg.transcodeAv1Vp9ToH264 != newCfg.transcodeAv1Vp9ToH264 ||
                prevCfg.transcodeIncompatibleAudioToAac != newCfg.transcodeIncompatibleAudioToAac ||
                prevCfg.remuxMkvToMp4 != newCfg.remuxMkvToMp4 ||
                prevCfg.maxOutputHeight != newCfg.maxOutputHeight ||
                prevCfg.legacyHlsStrictMp4 != newCfg.legacyHlsStrictMp4
            if (codecRulesChanged) {
                reEvaluateLibraryWithCurrentConfig()
            }
            if (newCfg.serverPort != prevCfg.serverPort && serverStats.value.isRunning) {
                restartServerIfRunning()
            }
        }
    }

    private suspend fun reEvaluateLibraryWithCurrentConfig() {
        val cfg = repository.getConfig()
        val items = repository.getAllMediaSnapshot()
        for (item in items) {
            if (item.status == BridgeMediaStatus.TRANSCODING.name ||
                item.status == BridgeMediaStatus.TRANSCODED_READY.name
            ) {
                continue
            }
            val updatedProbe = codecInspector.evaluateCompatibility(
                title = item.title,
                sourceUri = item.sourceUri,
                isLocalFile = item.isLocalFile,
                container = item.containerFormat,
                videoMime = item.videoMime,
                audioMime = item.audioMime,
                width = item.width,
                height = item.height,
                durationMs = item.durationMs,
                bitrateBps = 0L,
                contentLength = item.contentLengthBytes,
                config = cfg
            )
            repository.upsertMedia(
                item.copy(
                    needsVideoTranscode = updatedProbe.needsVideoTranscode,
                    needsAudioTranscode = updatedProbe.needsAudioTranscode,
                    needsContainerRemux = updatedProbe.needsContainerRemux,
                    verdictTitle = updatedProbe.verdictTitle,
                    verdictDetail = updatedProbe.verdictDetail,
                    status = if (updatedProbe.requiresBridgeProcessing) {
                        BridgeMediaStatus.PROBED.name
                    } else {
                        BridgeMediaStatus.DIRECT_READY.name
                    }
                )
            )
        }
    }

    fun runSelfTest() {
        if (_isRunningSelfTest.value) return
        viewModelScope.launch {
            _isRunningSelfTest.value = true
            refreshNetwork()
            val stats = serverStats.value
            val cfg = repository.getConfig()
            val results = selfTester.runFullSuite(
                isServerRunning = stats.isRunning,
                lanIp = stats.lanIp,
                port = stats.port,
                legacyHlsStrictMp4 = cfg.legacyHlsStrictMp4
            )
            _selfTestChecks.value = results
            _isRunningSelfTest.value = false
            val passedCount = results.count { it.passed }
            _snackbarMessage.value = "Diagnostics complete: $passedCount/${results.size} checks passed"
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            repository.clearLogs()
            _snackbarMessage.value = "Cleared TV request logs"
        }
    }

    fun clearStreamCache() {
        viewModelScope.launch(Dispatchers.IO) {
            diskRangeCache.clearStreamCache()
            httpServer.refreshStorageStats()
            _snackbarMessage.value = "Cleared disk stream cache"
        }
    }

    fun clearTranscodedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            hardwareTranscoder.cancelActiveTranscode()
            diskRangeCache.clearTranscodedFiles()
            repository.clearAllTranscodedReferences()
            httpServer.refreshStorageStats()
            _snackbarMessage.value = "Cleared all transcoded MP4 files"
        }
    }

    fun refreshMemorySnapshot() {
        viewModelScope.launch(Dispatchers.IO) {
            app.sessionMemoryCleaner.refreshSnapshot()
            app.socPerformanceMonitor.refreshNow()
        }
    }

    fun refreshSocTelemetry() {
        app.socPerformanceMonitor.refreshNow()
        _snackbarMessage.value = "Refreshed SoC thermal, radio & buffer telemetry"
    }

    fun runManualMemoryCleanup() {
        viewModelScope.launch(Dispatchers.IO) {
            val report = app.sessionMemoryCleaner.runCleanup(
                trigger = "Manual Check",
                hasActiveTranscode = hardwareTranscoder.activeJob.value != null
            )
            httpServer.refreshStorageStats()
            _snackbarMessage.value = "Memory cleaned: ${report.heapUsedMb}/${report.heapMaxMb} MB heap · ${report.clearedMetadataEntries} refs · ${report.removedTempFiles} temp files"
        }
    }

    fun setRedactLocalIps(redact: Boolean) {
        _redactLocalIps.value = redact
    }

    fun acknowledgeCrashBanner() {
        diagnosticRecorder.acknowledgeCrashBanner()
    }

    fun clearDiagnosticLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            diagnosticRecorder.clearDiagnosticLogs()
        }
    }

    fun buildDiagnosticReportText(): String {
        return diagnosticRecorder.buildFullDiagnosticBundle(
            stats = serverStats.value,
            config = config.value,
            detectedSoc = detectedSoc.value,
            socTelemetry = socTelemetry.value,
            engineStatus = torrentEngineStatus.value,
            activeSwarms = activeSwarms.value,
            requestLogs = requestLogs.value,
            redactLocalIps = _redactLocalIps.value
        )
    }

    fun defaultDiagnosticFilename(): String = diagnosticRecorder.defaultExportFilename()

    fun createShareableReportUri(): Uri? {
        val text = buildDiagnosticReportText()
        return diagnosticRecorder.createShareableLogFileUri(text)
    }

    fun saveDiagnosticReportToUri(targetUri: Uri, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val reportText = buildDiagnosticReportText()
                app.contentResolver.openOutputStream(targetUri)?.use { out ->
                    out.write(reportText.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            launch(Dispatchers.Main) {
                onComplete(ok)
            }
        }
    }
}
