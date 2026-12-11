package com.example.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.data.db.RequestLogEntity
import com.example.data.model.CodecFilterConfig
import com.example.data.model.DetectedSocInfo
import com.example.data.model.ServerStats
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentSwarmUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class DiagnosticLogLevel(val tag: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERR"),
    CRASH("CRASH")
}

enum class DiagnosticLogCategory(val tag: String) {
    P2P("P2P"),
    SERVER("TV"),
    TRANSCODE("CODEC"),
    SOC("SOC"),
    SYSTEM("SYS")
}

data class DiagnosticLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: DiagnosticLogLevel,
    val category: DiagnosticLogCategory,
    val message: String,
    val detail: String? = null
)

enum class CrashKind {
    JVM_EXCEPTION,
    NATIVE_CRASH,
    ANR,
    LOW_MEMORY,
    OTHER
}

data class CrashReportSummary(
    val crashId: String,
    val timestampMs: Long,
    val kind: CrashKind,
    val headline: String,
    val fullTrace: String,
    val acknowledged: Boolean = false
)

/**
 * Thread-safe diagnostic timeline recorder, persistent JVM + OS native crash capturer,
 * and zero-permission .txt diagnostic bundle exporter.
 */
class DiagnosticLogRecorder(
    private val context: Context
) {
    private val lock = Any()
    private val nextId = AtomicLong(1L)
    private val installed = AtomicBoolean(false)

    val sessionStartMs: Long = System.currentTimeMillis()

    private val logDir: File = File(context.filesDir, "diagnostic_logs")
    private val sharedDir: File = File(context.cacheDir, "shared_logs")
    private val currentSessionFile: File = File(logDir, "session_current.log")
    private val previousSessionFile: File = File(logDir, "session_previous.log")
    private val lastCrashFile: File = File(logDir, "last_crash.txt")
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val ringBuffer = ArrayDeque<DiagnosticLogEntry>(MAX_EVENTS)

    private val _events = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val events: StateFlow<List<DiagnosticLogEntry>> = _events.asStateFlow()

    private val _latestCrash = MutableStateFlow<CrashReportSummary?>(null)
    val latestCrash: StateFlow<CrashReportSummary?> = _latestCrash.asStateFlow()

    private val _unacknowledgedCrash = MutableStateFlow<CrashReportSummary?>(null)
    val unacknowledgedCrash: StateFlow<CrashReportSummary?> = _unacknowledgedCrash.asStateFlow()

    private val _previousSessionTail = MutableStateFlow<String>("")
    val previousSessionTail: StateFlow<String> = _previousSessionTail.asStateFlow()

    fun initializeAndInstallCrashHandler() {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            if (!logDir.exists()) logDir.mkdirs()
            rotateSessionLogsLocked()
            loadCrashAndExitReasons()
            installUncaughtExceptionHandler()
            record(
                level = DiagnosticLogLevel.INFO,
                category = DiagnosticLogCategory.SYSTEM,
                message = "Session started (v${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}, ABIs: ${Build.SUPPORTED_ABIS.joinToString(",")})",
                flushImmediately = true
            )
        }
    }

    fun record(
        level: DiagnosticLogLevel,
        category: DiagnosticLogCategory,
        message: String,
        detail: String? = null,
        throwable: Throwable? = null,
        flushImmediately: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val combinedDetail = buildString {
            if (!detail.isNullOrBlank()) {
                append(detail.trim())
            }
            if (throwable != null) {
                if (isNotEmpty()) append("\n")
                append(formatThrowableShort(throwable))
            }
        }.ifBlank { null }

        val entry = DiagnosticLogEntry(
            id = nextId.getAndIncrement(),
            timestampMs = now,
            level = level,
            category = category,
            message = message.take(260),
            detail = combinedDetail?.take(1200)
        )

        val snapshot: List<DiagnosticLogEntry>
        synchronized(lock) {
            if (ringBuffer.size >= MAX_EVENTS) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(entry)
            snapshot = ringBuffer.toList().reversed()
            appendToDiskLocked(entry, flushImmediately || level >= DiagnosticLogLevel.WARN)
        }
        _events.value = snapshot

        when (level) {
            DiagnosticLogLevel.ERROR, DiagnosticLogLevel.CRASH ->
                Log.e(LOGCAT_TAG, "[${category.tag}] $message", throwable)
            DiagnosticLogLevel.WARN ->
                Log.w(LOGCAT_TAG, "[${category.tag}] $message")
            DiagnosticLogLevel.INFO ->
                Log.i(LOGCAT_TAG, "[${category.tag}] $message")
        }
    }

    fun acknowledgeCrashBanner() {
        val current = _unacknowledgedCrash.value ?: _latestCrash.value ?: return
        prefs.edit().putString(KEY_ACK_CRASH_ID, current.crashId).apply()
        _unacknowledgedCrash.value = null
        _latestCrash.value = current.copy(acknowledged = true)
    }

    fun clearDiagnosticLogs() {
        synchronized(lock) {
            ringBuffer.clear()
            runCatching { currentSessionFile.writeText("") }
            runCatching { previousSessionFile.writeText("") }
            runCatching { if (lastCrashFile.exists()) lastCrashFile.delete() }
        }
        _events.value = emptyList()
        _previousSessionTail.value = ""
        _latestCrash.value?.let { crash ->
            prefs.edit().putString(KEY_ACK_CRASH_ID, crash.crashId).apply()
        }
        _latestCrash.value = null
        _unacknowledgedCrash.value = null
        record(
            level = DiagnosticLogLevel.INFO,
            category = DiagnosticLogCategory.SYSTEM,
            message = "Diagnostic logs cleared by user",
            flushImmediately = true
        )
    }

    fun buildFullDiagnosticBundle(
        stats: ServerStats,
        config: CodecFilterConfig,
        detectedSoc: DetectedSocInfo,
        socTelemetry: SocPerformanceTelemetry,
        engineStatus: TorrentEngineStatus,
        activeSwarms: List<TorrentSwarmUiState>,
        requestLogs: List<RequestLogEntity>,
        redactLocalIps: Boolean
    ): String {
        val nowStr = formatIsoTimestamp(System.currentTimeMillis())
        val uptimeSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(0L)
        val raw = buildString {
            appendLine("================================================================")
            appendLine("STREAMBRIDGE DIAGNOSTIC REPORT")
            appendLine("Generated: $nowStr | Session Uptime: ${uptimeSec}s")
            appendLine("================================================================")
            appendLine()

            appendLine("[1. DEVICE & APP ENVIRONMENT]")
            appendLine("App Version   : ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}, ${BuildConfig.APPLICATION_ID})")
            appendLine("Device        : ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android OS    : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("Detected SoC  : ${detectedSoc.chipsetName} (${detectedSoc.detectedVendor}) | ${detectedSoc.cpuCoreCount} cores")
            appendLine("Thermal State : ${socTelemetry.thermalSeverity.label} | Battery: ${if (socTelemetry.batteryTempC > 0f) String.format(Locale.US, "%.1f C", socTelemetry.batteryTempC) else "N/A"} | Headroom: ${socTelemetry.thermalHeadroom?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"}")
            appendLine("Free RAM      : ${socTelemetry.availableRamMb} MB (lowMem=${socTelemetry.isLowMemory})")
            appendLine("Wi-Fi Radio   : ${socTelemetry.wifiFrequencyMhz} MHz | Link ${socTelemetry.wifiLinkSpeedMbps} Mbps | LowLatencyLock=${socTelemetry.wifiLowLatencyLockHeld}")
            appendLine("Active Buffer : ${socTelemetry.bufferResolutionReason} | TCP ${socTelemetry.resolvedTcpBufferKb} KB | Chunk ${socTelemetry.resolvedStreamChunkKb} KB | ReadAhead ${socTelemetry.resolvedReadAheadMb} MB")
            appendLine()

            appendLine("[2. LATEST CRASH / PROCESS EXIT REPORT]")
            val crash = _latestCrash.value
            if (crash == null) {
                appendLine("No crash or abnormal exit recorded.")
            } else {
                appendLine("Crash ID      : ${crash.crashId}")
                appendLine("Recorded At   : ${formatIsoTimestamp(crash.timestampMs)}")
                appendLine("Crash Kind    : ${crash.kind.name}")
                appendLine("Headline      : ${crash.headline}")
                appendLine("--- Trace / Exit Details ---")
                appendLine(crash.fullTrace.trim())
            }
            appendLine()

            appendLine("[3. ACTIVE CONFIGURATION]")
            appendLine("Server Online : ${stats.isRunning} | LAN: ${stats.baseUrl} | Port: ${config.serverPort}")
            appendLine("TV Profile    : ${config.tvProfile.name} | Legacy HLS v3: ${config.legacyHlsStrictMp4}")
            appendLine("Silicon Mode  : ${config.socTweakMode.name} | SoftwareFallback: ${config.useSoftwareEncoder} | DirtyFrag: ${config.enableDirtyFrag}")
            appendLine("Thermal Guard : ${config.thermalGuardMode.name} | AdaptiveScheduler: ${config.adaptiveWorkloadScheduler} | TurboRate: ${config.turboCodecOperatingRate}")
            appendLine("Buffer Preset : ${config.bufferSizePreset.name} | ReadAhead: ${config.readAheadMb} MB | DownstreamCap: ${config.downstreamLimitMbps} Mbps")
            appendLine("P2P Engine    : enabled=${config.p2pEnabled} | running=${engineStatus.isRunning} | nativeLib=${engineStatus.nativeLibraryAvailable} | DHT=${engineStatus.dhtNodes}")
            appendLine("P2P Limits    : maxPeers=${config.p2pMaxConnections} (effective=${socTelemetry.effectiveP2pMaxConnections}) | aioThreads=${socTelemetry.effectiveP2pAioThreads} | uploadCap=${config.p2pUploadLimitKbps} KB/s | idlePurge=${config.p2pIdlePurgeMinutes}m")
            if (!stats.lastError.isNullOrBlank()) {
                appendLine("Server Error  : ${stats.lastError}")
            }
            if (!engineStatus.lastError.isNullOrBlank()) {
                appendLine("P2P Error     : ${engineStatus.lastError}")
            }
            appendLine()

            appendLine("[4. CONNECTED TV / APP CLIENTS (${stats.connectedClients.size})]")
            if (stats.connectedClients.isEmpty()) {
                appendLine("None connected.")
            } else {
                stats.connectedClients.forEach { c ->
                    appendLine("- ${c.clientAppTag} (${c.deviceLabel}) @ ${c.ip} | ${c.lastActivity} | rate=${c.currentThroughputBps / 1024} KB/s | sent=${c.totalBytesSent / 1024} KB | reqs=${c.requestCount}")
                }
            }
            appendLine()

            appendLine("[5. ACTIVE P2P SWARMS (${activeSwarms.size})]")
            if (activeSwarms.isEmpty()) {
                appendLine("No active P2P swarms.")
            } else {
                activeSwarms.forEach { s ->
                    appendLine("- ${s.displayName} [${s.infoHash}] status=${s.status} file=#${s.selectedFileIndex} progress=${s.progressPercent}%")
                    appendLine("  Rates: down=${s.downloadRateBps / 1024} KB/s up=${s.uploadRateBps / 1024} KB/s | Peers=${s.connectedPeers} (seeds=${s.connectedSeeders}) | Readers=${s.activeStreamReaders}")
                    appendLine("  Pieces: ${s.pieceTelemetry.piecesCompleted}/${s.pieceTelemetry.totalPieces} (size=${s.pieceTelemetry.pieceLengthBytes / 1024} KB, window=#${s.pieceTelemetry.readAheadStartPiece}-#${s.pieceTelemetry.readAheadEndPiece})")
                    if (!s.errorMessage.isNullOrBlank()) {
                        appendLine("  Error: ${s.errorMessage}")
                    }
                    s.peers.take(8).forEach { p ->
                        appendLine("    * ${p.clientName} @ ${p.endpoint} | ${p.progressPercent}% | down=${p.downloadRateBps / 1024} KB/s up=${p.uploadRateBps / 1024} KB/s")
                    }
                }
            }
            appendLine()

            appendLine("[6. RECENT TV HTTP REQUESTS (${requestLogs.size.coerceAtMost(40)})]")
            if (requestLogs.isEmpty()) {
                appendLine("No TV HTTP requests recorded.")
            } else {
                requestLogs.take(40).forEach { log ->
                    val rangePart = log.rangeHeader?.let { " | Range: $it" } ?: ""
                    appendLine("${formatShortTime(log.timestampMs)} | ${log.statusCode} ${log.method} ${log.path}$rangePart | ${log.clientIp} | ${log.bytesServed}B in ${log.latencyMs}ms | ${log.diagnosis}")
                }
            }
            appendLine()

            val currentEvents = synchronized(lock) { ringBuffer.toList() }
            appendLine("[7. CURRENT SESSION DIAGNOSTIC TIMELINE (${currentEvents.size} events)]")
            if (currentEvents.isEmpty()) {
                appendLine("No events recorded.")
            } else {
                currentEvents.forEach { e ->
                    appendLine("${formatShortTime(e.timestampMs)} [${e.level.tag}/${e.category.tag}] ${e.message}")
                    if (!e.detail.isNullOrBlank()) {
                        e.detail.lines().forEach { line ->
                            appendLine("    $line")
                        }
                    }
                }
            }
            appendLine()

            val prevTail = _previousSessionTail.value
            if (prevTail.isNotBlank()) {
                appendLine("[8. PREVIOUS SESSION TAIL (BEFORE LAST RESTART/CRASH)]")
                appendLine(prevTail.trim())
                appendLine()
            }

            appendLine("==================== END OF DIAGNOSTIC REPORT ====================")
        }

        return if (redactLocalIps) redactPrivateIps(raw) else raw
    }

    fun defaultExportFilename(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "StreamBridge_Diag_$stamp.txt"
    }

    fun createShareableLogFileUri(bundleText: String): Uri? {
        return runCatching {
            if (!sharedDir.exists()) sharedDir.mkdirs()
            // Keep only the most recent 5 exported files to avoid cluttering cache
            sharedDir.listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(4)
                ?.forEach { runCatching { it.delete() } }

            val outFile = File(sharedDir, defaultExportFilename())
            outFile.writeText(bundleText, Charsets.UTF_8)
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
        }.onFailure { err ->
            Log.e(LOGCAT_TAG, "Failed to create shareable diagnostic file", err)
        }.getOrNull()
    }

    private fun installUncaughtExceptionHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeCrashSync(thread, throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrashSync(thread: Thread, throwable: Throwable) {
        val now = System.currentTimeMillis()
        val stack = StringWriter().also { sw ->
            throwable.printStackTrace(PrintWriter(sw))
        }.toString()
        val headline = "${throwable.javaClass.simpleName}: ${throwable.message ?: "Uncaught exception"} (thread=${thread.name})"
        val crashId = "jvm_$now"

        synchronized(lock) {
            if (!logDir.exists()) logDir.mkdirs()
            val payload = buildString {
                appendLine("CRASH_ID=$crashId")
                appendLine("TIMESTAMP_MS=$now")
                appendLine("KIND=${CrashKind.JVM_EXCEPTION.name}")
                appendLine("HEADLINE=$headline")
                appendLine("---STACK---")
                appendLine(stack)
            }
            lastCrashFile.writeText(payload, Charsets.UTF_8)
            appendToDiskLocked(
                DiagnosticLogEntry(
                    id = nextId.getAndIncrement(),
                    timestampMs = now,
                    level = DiagnosticLogLevel.CRASH,
                    category = DiagnosticLogCategory.SYSTEM,
                    message = headline,
                    detail = stack.take(1200)
                ),
                flush = true
            )
        }
    }

    private fun rotateSessionLogsLocked() {
        synchronized(lock) {
            if (currentSessionFile.exists() && currentSessionFile.length() > 0L) {
                runCatching {
                    val lines = currentSessionFile.readLines(Charsets.UTF_8)
                    val tail = lines.takeLast(140).joinToString("\n")
                    previousSessionFile.writeText(tail, Charsets.UTF_8)
                    _previousSessionTail.value = tail
                }
            } else if (previousSessionFile.exists()) {
                _previousSessionTail.value = runCatching {
                    previousSessionFile.readText(Charsets.UTF_8)
                }.getOrDefault("")
            }
            runCatching { currentSessionFile.writeText("", Charsets.UTF_8) }
        }
    }

    private fun loadCrashAndExitReasons() {
        val ackId = prefs.getString(KEY_ACK_CRASH_ID, null)
        val jvmCrash = readSavedJvmCrashFile()
        val osCrash = readLatestAbnormalOsExitReason()

        // Prefer whichever abnormal exit occurred most recently
        val selected = when {
            jvmCrash != null && osCrash != null -> {
                // If JVM crash and OS REASON_CRASH happened within 5s, prefer rich JVM stack trace
                if (osCrash.kind == CrashKind.JVM_EXCEPTION &&
                    kotlin.math.abs(osCrash.timestampMs - jvmCrash.timestampMs) <= 5_000L
                ) {
                    jvmCrash
                } else if (osCrash.timestampMs > jvmCrash.timestampMs) {
                    osCrash
                } else {
                    jvmCrash
                }
            }
            jvmCrash != null -> jvmCrash
            else -> osCrash
        }

        if (selected != null) {
            val isAck = selected.crashId == ackId
            val resolved = selected.copy(acknowledged = isAck)
            _latestCrash.value = resolved
            _unacknowledgedCrash.value = if (isAck) null else resolved
        }
    }

    private fun readSavedJvmCrashFile(): CrashReportSummary? {
        if (!lastCrashFile.exists() || lastCrashFile.length() <= 0L) return null
        return runCatching {
            val text = lastCrashFile.readText(Charsets.UTF_8)
            val lines = text.lines()
            val id = lines.firstOrNull { it.startsWith("CRASH_ID=") }?.removePrefix("CRASH_ID=")
                ?: "jvm_${lastCrashFile.lastModified()}"
            val ts = lines.firstOrNull { it.startsWith("TIMESTAMP_MS=") }?.removePrefix("TIMESTAMP_MS=")?.toLongOrNull()
                ?: lastCrashFile.lastModified()
            val kindName = lines.firstOrNull { it.startsWith("KIND=") }?.removePrefix("KIND=")
            val kind = runCatching { CrashKind.valueOf(kindName ?: "") }.getOrDefault(CrashKind.JVM_EXCEPTION)
            val headline = lines.firstOrNull { it.startsWith("HEADLINE=") }?.removePrefix("HEADLINE=")
                ?: "Unexpected app exception"
            val trace = text.substringAfter("---STACK---\n", text).trim()
            CrashReportSummary(
                crashId = id,
                timestampMs = ts,
                kind = kind,
                headline = headline,
                fullTrace = trace
            )
        }.getOrNull()
    }

    private fun readLatestAbnormalOsExitReason(): CrashReportSummary? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val abnormal = reasons.firstOrNull { info ->
                info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    info.reason == ApplicationExitInfo.REASON_CRASH ||
                    info.reason == ApplicationExitInfo.REASON_ANR ||
                    info.reason == ApplicationExitInfo.REASON_LOW_MEMORY
            } ?: return null

            val kind = when (abnormal.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> CrashKind.NATIVE_CRASH
                ApplicationExitInfo.REASON_CRASH -> CrashKind.JVM_EXCEPTION
                ApplicationExitInfo.REASON_ANR -> CrashKind.ANR
                ApplicationExitInfo.REASON_LOW_MEMORY -> CrashKind.LOW_MEMORY
                else -> CrashKind.OTHER
            }
            val reasonLabel = when (abnormal.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native C/C++ Crash (signal/status ${abnormal.status})"
                ApplicationExitInfo.REASON_CRASH -> "App Crash (status ${abnormal.status})"
                ApplicationExitInfo.REASON_ANR -> "App Not Responding (ANR)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Terminated by Android Low Memory Killer"
                else -> "Abnormal Process Exit (${abnormal.reason})"
            }
            val desc = abnormal.description?.takeIf { it.isNotBlank() } ?: "No OS description"
            val traceSnippet = runCatching {
                abnormal.traceInputStream?.use { stream ->
                    val bytes = ByteArray(12_288)
                    val n = stream.read(bytes)
                    if (n > 0) String(bytes, 0, n, Charsets.UTF_8) else ""
                }.orEmpty()
            }.getOrDefault("")

            val fullDetails = buildString {
                appendLine("OS Exit Reason : $reasonLabel")
                appendLine("Description    : $desc")
                appendLine("Process        : ${abnormal.processName} (pid=${abnormal.pid}, importance=${abnormal.importance})")
                appendLine("PSS / RSS      : ${abnormal.pss / 1024} MB / ${abnormal.rss / 1024} MB")
                if (traceSnippet.isNotBlank()) {
                    appendLine("--- OS Native / ANR Trace Snippet ---")
                    appendLine(traceSnippet.take(8_000))
                }
            }

            CrashReportSummary(
                crashId = "os_${abnormal.timestamp}_${abnormal.reason}",
                timestampMs = abnormal.timestamp,
                kind = kind,
                headline = "$reasonLabel · $desc".take(160),
                fullTrace = fullDetails.trim()
            )
        }.getOrNull()
    }

    private fun appendToDiskLocked(entry: DiagnosticLogEntry, flush: Boolean) {
        runCatching {
            if (!logDir.exists()) logDir.mkdirs()
            // Cap current session file size at ~256 KB
            if (currentSessionFile.exists() && currentSessionFile.length() > MAX_SESSION_FILE_BYTES) {
                val tail = currentSessionFile.readLines(Charsets.UTF_8).takeLast(200)
                currentSessionFile.writeText(tail.joinToString("\n") + "\n", Charsets.UTF_8)
            }
            BufferedWriter(FileWriter(currentSessionFile, true)).use { bw ->
                bw.append(formatShortTime(entry.timestampMs))
                bw.append(" [").append(entry.level.tag).append('/').append(entry.category.tag).append("] ")
                bw.append(entry.message).append('\n')
                if (!entry.detail.isNullOrBlank()) {
                    entry.detail.lines().take(12).forEach { line ->
                        bw.append("    ").append(line).append('\n')
                    }
                }
                if (flush) bw.flush()
            }
        }
    }

    private fun formatThrowableShort(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().lines().take(12).joinToString("\n")
    }

    private fun redactPrivateIps(text: String): String {
        return PRIVATE_IPV4_REGEX.replace(text) { match ->
            val prefix = match.groupValues[1]
            "$prefix.x.x"
        }
    }

    private fun formatShortTime(ts: Long): String {
        return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(ts))
    }

    private fun formatIsoTimestamp(ts: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
    }

    companion object {
        private const val LOGCAT_TAG = "StreamBridgeDiag"
        private const val PREFS_NAME = "streambridge_diagnostic_prefs"
        private const val KEY_ACK_CRASH_ID = "acknowledged_crash_id"
        private const val MAX_EVENTS = 500
        private const val MAX_SESSION_FILE_BYTES = 262_144L
        private val PRIVATE_IPV4_REGEX = Regex("""\b(192\.168|10\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01]))\.(\d{1,3})\.(\d{1,3})\b""")
    }
}
