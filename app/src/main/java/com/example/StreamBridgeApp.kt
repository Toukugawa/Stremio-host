package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.data.BridgeRepository
import com.example.data.db.AppDatabase
import com.example.data.prefs.SettingsRepository
import com.example.media.CodecInspector
import com.example.media.DiskRangeCache
import com.example.media.HardwareTranscoder
import com.example.media.SessionMemoryCleaner
import com.example.media.SocPerformanceMonitor
import com.example.media.TorrentStreamEngine
import com.example.media.WorkloadCoordinator
import com.example.diagnostics.DiagnosticLogCategory
import com.example.diagnostics.DiagnosticLogLevel
import com.example.diagnostics.DiagnosticLogRecorder
import com.example.server.BridgeHttpServer
import com.example.server.LanDiscoveryHelper
import com.example.server.ServerSelfTester
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StreamBridgeApp : Application() {

    lateinit var diagnosticLogRecorder: DiagnosticLogRecorder
        private set

    private val appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (::diagnosticLogRecorder.isInitialized) {
            diagnosticLogRecorder.record(
                level = DiagnosticLogLevel.ERROR,
                category = DiagnosticLogCategory.SYSTEM,
                message = "Recovered from background coroutine error",
                throwable = throwable,
                flushImmediately = true
            )
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    lateinit var database: AppDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var repository: BridgeRepository
        private set
    lateinit var diskRangeCache: DiskRangeCache
        private set
    lateinit var codecInspector: CodecInspector
        private set
    lateinit var socPerformanceMonitor: SocPerformanceMonitor
        private set
    lateinit var workloadCoordinator: WorkloadCoordinator
        private set
    lateinit var hardwareTranscoder: HardwareTranscoder
        private set
    lateinit var torrentEngine: TorrentStreamEngine
        private set
    lateinit var sessionMemoryCleaner: SessionMemoryCleaner
        private set
    lateinit var httpServer: BridgeHttpServer
        private set
    lateinit var lanDiscoveryHelper: LanDiscoveryHelper
        private set
    lateinit var selfTester: ServerSelfTester
        private set

    override fun onCreate() {
        super.onCreate()
        diagnosticLogRecorder = DiagnosticLogRecorder(this).apply {
            initializeAndInstallCrashHandler()
        }
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        repository = BridgeRepository(database, settingsRepository)
        diskRangeCache = DiskRangeCache(this)
        codecInspector = CodecInspector(this)
        socPerformanceMonitor = SocPerformanceMonitor(this)
        workloadCoordinator = WorkloadCoordinator()
        hardwareTranscoder = HardwareTranscoder(this, repository, diskRangeCache, socPerformanceMonitor)
        torrentEngine = TorrentStreamEngine(this, diagnosticLogRecorder)
        sessionMemoryCleaner = SessionMemoryCleaner(this, diskRangeCache, torrentEngine, workloadCoordinator)
        httpServer = BridgeHttpServer(
            context = this,
            repository = repository,
            diskRangeCache = diskRangeCache,
            codecInspector = codecInspector,
            torrentEngine = torrentEngine,
            socPerformanceMonitor = socPerformanceMonitor,
            workloadCoordinator = workloadCoordinator,
            diagnostics = diagnosticLogRecorder,
            onIdleSessionEnded = {
                runSessionCleanup(
                    trigger = "Idle TV Disconnect",
                    respectAutoSetting = true,
                    onlyIfIdle = true
                )
            }
        )
        lanDiscoveryHelper = LanDiscoveryHelper(this)
        selfTester = ServerSelfTester()

        // Start Android Thermal API & SoC performance monitor
        socPerformanceMonitor.start()

        // Keep startup I/O and network inspection off the Main Thread
        appScope.launch {
            diskRangeCache.ensureDirectories()
            httpServer.updateLanIp(lanDiscoveryHelper.resolveLocalLanIp())
            httpServer.refreshStorageStats()
            sessionMemoryCleaner.refreshSnapshot()
        }

        // Keep server's live rate-limiter cap, SoC monitor & P2P settings in sync with DataStore
        appScope.launch {
            repository.configFlow.collect { cfg ->
                httpServer.updateDownstreamLimitMbps(cfg.downstreamLimitMbps)
                socPerformanceMonitor.updateConfig(cfg)
                torrentEngine.applyConfig(cfg)
            }
        }

        // Live-apply Smart Thermal Guard & Auto Buffer changes to running P2P engine
        appScope.launch {
            socPerformanceMonitor.telemetry.collect { telemetry ->
                torrentEngine.applyRuntimeTelemetry(telemetry)
            }
        }
    }

    fun runSessionCleanup(
        trigger: String,
        respectAutoSetting: Boolean = true,
        onlyIfIdle: Boolean = true
    ) {
        appScope.launch {
            if (respectAutoSetting && !repository.getConfig().autoMemoryCleanup) return@launch
            val hasActiveStreams = httpServer.currentActiveConnections > 0 || torrentEngine.hasActiveReaders
            val hasActiveTranscode = hardwareTranscoder.activeJob.value != null
            if (onlyIfIdle && (hasActiveStreams || hasActiveTranscode)) {
                sessionMemoryCleaner.refreshSnapshot()
                return@launch
            }
            sessionMemoryCleaner.runCleanup(
                trigger = trigger,
                hasActiveTranscode = hasActiveTranscode
            )
            httpServer.refreshStorageStats()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                runSessionCleanup(
                    trigger = "Low System Memory",
                    respectAutoSetting = true,
                    onlyIfIdle = false
                )
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                runSessionCleanup(
                    trigger = "App Background Trim",
                    respectAutoSetting = true,
                    onlyIfIdle = true
                )
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runSessionCleanup(
            trigger = "Low System Memory",
            respectAutoSetting = true,
            onlyIfIdle = false
        )
    }
}
