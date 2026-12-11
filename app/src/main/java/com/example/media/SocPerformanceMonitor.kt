package com.example.media

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PerformanceHintManager
import android.os.PowerManager
import com.example.data.model.BufferSizePreset
import com.example.data.model.CodecFilterConfig
import com.example.data.model.DetectedSocInfo
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.SocTweakMode
import com.example.data.model.ThermalGuardMode
import com.example.data.model.ThermalSeverity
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Monitors Android Thermal API (status + headroom), battery temperature, available RAM,
 * Wi-Fi link speed/band, and ADPF hardware capabilities to drive:
 * - Smart Thermal Guard (auto-adapting P2P & encoder load before hard OS throttling)
 * - Automatic / Manual Buffer Size resolution (TCP socket + stream chunks + read-ahead)
 * - Snapdragon Venus & Exynos MFC operating rate pacing
 */
class SocPerformanceMonitor(
    private val context: Context,
    val detectedSoc: DetectedSocInfo = SocDetector.detectDeviceSoc()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    @Volatile
    private var currentConfig: CodecFilterConfig = CodecFilterConfig()

    private val wifiLockHeld = AtomicBoolean(false)
    private val activeTvStreamCount = AtomicInteger(0)

    @Volatile
    private var lastHeadroomSampleMs: Long = 0L

    @Volatile
    private var lastHeadroomValue: Float? = null

    @Volatile
    private var headroomSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    @Volatile
    private var lastThermalStatusCode: Int = 0

    private var pollingJob: Job? = null
    private var thermalListenerRegistered = false

    private val adpfAvailable: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            val mgr = context.getSystemService(PerformanceHintManager::class.java)
            mgr != null && mgr.preferredUpdateRateNanos > 0L
        }.getOrDefault(false)
    } else {
        false
    }

    private val _telemetry = MutableStateFlow(SocPerformanceTelemetry(adpfSupported = adpfAvailable))
    val telemetry: StateFlow<SocPerformanceTelemetry> = _telemetry.asStateFlow()

    private val thermalStatusListener: PowerManager.OnThermalStatusChangedListener? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager.OnThermalStatusChangedListener { status ->
                lastThermalStatusCode = status
                scope.launch { sampleAndPublish(allowHeadroomQuery = false) }
            }
        } else {
            null
        }

    fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !thermalListenerRegistered) {
            thermalStatusListener?.let { listener ->
                runCatching {
                    powerManager?.addThermalStatusListener(listener)
                    lastThermalStatusCode = powerManager?.currentThermalStatus ?: 0
                    thermalListenerRegistered = true
                }
            }
        }
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            sampleAndPublish(allowHeadroomQuery = true)
            while (isActive) {
                delay(HEADROOM_POLL_INTERVAL_MS)
                sampleAndPublish(allowHeadroomQuery = true)
            }
        }
    }

    fun stop() {
        pollingJob?.cancel()
        pollingJob = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListenerRegistered) {
            thermalStatusListener?.let { listener ->
                runCatching { powerManager?.removeThermalStatusListener(listener) }
            }
            thermalListenerRegistered = false
        }
    }

    fun updateConfig(config: CodecFilterConfig) {
        currentConfig = config
        scope.launch { sampleAndPublish(allowHeadroomQuery = false) }
    }

    fun setWifiLockHeld(held: Boolean) {
        if (wifiLockHeld.getAndSet(held) != held) {
            scope.launch { sampleAndPublish(allowHeadroomQuery = false) }
        }
    }

    fun setActiveTvStreamCount(count: Int) {
        val clamped = count.coerceAtLeast(0)
        val prevActive = activeTvStreamCount.getAndSet(clamped) > 0
        val nowActive = clamped > 0
        if (prevActive != nowActive) {
            scope.launch { sampleAndPublish(allowHeadroomQuery = false) }
        }
    }

    fun refreshNow() {
        scope.launch {
            val now = System.currentTimeMillis()
            val canQueryHeadroom = (now - lastHeadroomSampleMs) >= HEADROOM_MIN_COOLDOWN_MS
            sampleAndPublish(allowHeadroomQuery = canQueryHeadroom)
        }
    }

    private fun sampleAndPublish(allowHeadroomQuery: Boolean) {
        val cfg = currentConfig
        val now = System.currentTimeMillis()

        // 1. Sample ADPF Thermal Headroom safely (>= 15s interval so OS never returns NaN lockout)
        if (allowHeadroomQuery && headroomSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if ((now - lastHeadroomSampleMs) >= HEADROOM_MIN_COOLDOWN_MS) {
                lastHeadroomSampleMs = now
                val raw = runCatching { powerManager?.getThermalHeadroom(30) ?: Float.NaN }
                    .getOrDefault(Float.NaN)
                if (raw.isNaN() || raw <= 0f) {
                    if (lastHeadroomValue == null) {
                        headroomSupported = false
                    }
                } else {
                    lastHeadroomValue = raw.coerceIn(0f, 1.5f)
                }
            }
        }

        // 2. Battery temperature fallback (°C)
        val batteryTempC = readBatteryTemperatureC()

        // 3. Combine Android ThermalStatus + Headroom heuristic + Battery °C
        val severity = resolveThermalSeverity(
            thermalStatusCode = lastThermalStatusCode,
            headroom = lastHeadroomValue,
            batteryTempC = batteryTempC
        )

        // 4. Memory state
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val availRamMb = (memInfo.availMem / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val isLowMemory = memInfo.lowMemory

        // 5. Wi-Fi radio frequency & link speed
        val (wifiFreqMhz, wifiLinkMbps) = readWifiRadioMetrics()

        // 6. Resolve unified Buffer Size (Auto vs Manual)
        val (resolvedTier, resolvedReason) = resolveBufferPreset(
            preset = cfg.bufferSizePreset,
            availRamMb = availRamMb,
            isLowMemory = isLowMemory,
            wifiFreqMhz = wifiFreqMhz,
            wifiLinkMbps = wifiLinkMbps,
            severity = severity,
            guardMode = cfg.thermalGuardMode
        )

        val effectiveTcpBufferKb = if (cfg.highThroughputTcpEnabled) {
            resolvedTier.tcpBufferKb
        } else {
            minOf(resolvedTier.tcpBufferKb, 128)
        }
        val effectiveChunkKb = resolvedTier.streamChunkKb
        val effectiveReadAheadMb = if (cfg.bufferSizePreset == BufferSizePreset.AUTO) {
            resolvedTier.recommendedReadAheadMb
        } else {
            cfg.readAheadMb.coerceIn(4, 32)
        }

        // 7. Compute silicon-calibrated operating rate & P2P multi-core threading
        val effectiveSoc = SocDetector.resolveEffectiveSoc(cfg.socTweakMode, detectedSoc)
        val cpuCores = detectedSoc.cpuCoreCount
        val tvPriority = cfg.adaptiveWorkloadScheduler && activeTvStreamCount.get() > 0

        val baseAioThreads = when {
            cpuCores >= 8 -> 6
            cpuCores >= 6 -> 4
            else -> 2
        }

        val (aioThreads, maxPeers, codecFps, throttling, summary) = computeThermalBudget(
            guardMode = cfg.thermalGuardMode,
            severity = severity,
            effectiveSoc = effectiveSoc,
            turboEnabled = cfg.turboCodecOperatingRate,
            baseAioThreads = baseAioThreads,
            configuredMaxPeers = cfg.p2pMaxConnections,
            tvPriorityActive = tvPriority
        )

        _telemetry.value = SocPerformanceTelemetry(
            thermalSeverity = severity,
            thermalHeadroom = lastHeadroomValue,
            batteryTempC = batteryTempC,
            availableRamMb = availRamMb,
            isLowMemory = isLowMemory,
            wifiFrequencyMhz = wifiFreqMhz,
            wifiLinkSpeedMbps = wifiLinkMbps,
            wifiLowLatencyLockHeld = wifiLockHeld.get(),
            resolvedBufferTier = resolvedTier,
            resolvedTcpBufferKb = effectiveTcpBufferKb,
            resolvedStreamChunkKb = effectiveChunkKb,
            resolvedReadAheadMb = effectiveReadAheadMb,
            bufferResolutionReason = resolvedReason,
            effectiveP2pAioThreads = aioThreads,
            effectiveP2pMaxConnections = maxPeers,
            effectiveCodecOperatingRateFps = codecFps,
            adpfSupported = adpfAvailable,
            tvPriorityActive = tvPriority,
            isThermalThrottling = throttling,
            guardStatusSummary = summary,
            lastUpdatedMs = now
        )
    }

    private fun resolveThermalSeverity(
        thermalStatusCode: Int,
        headroom: Float?,
        batteryTempC: Float
    ): ThermalSeverity {
        val statusSeverity = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when {
                thermalStatusCode >= PowerManager.THERMAL_STATUS_CRITICAL -> ThermalSeverity.CRITICAL
                thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalSeverity.SEVERE
                thermalStatusCode >= PowerManager.THERMAL_STATUS_MODERATE -> ThermalSeverity.MODERATE
                thermalStatusCode >= PowerManager.THERMAL_STATUS_LIGHT -> ThermalSeverity.LIGHT
                else -> ThermalSeverity.COOL
            }
        } else {
            ThermalSeverity.COOL
        }

        // Official Android ADPF heuristic when vendor leaves thermalStatus at NONE
        val headroomSeverity = when {
            headroom == null -> ThermalSeverity.COOL
            headroom >= 1.05f -> ThermalSeverity.CRITICAL
            headroom >= 0.98f -> ThermalSeverity.SEVERE
            headroom >= 0.90f -> ThermalSeverity.MODERATE
            headroom >= 0.80f -> ThermalSeverity.LIGHT
            else -> ThermalSeverity.COOL
        }

        val batterySeverity = when {
            batteryTempC >= 45.5f -> ThermalSeverity.CRITICAL
            batteryTempC >= 43.0f -> ThermalSeverity.SEVERE
            batteryTempC >= 40.5f -> ThermalSeverity.MODERATE
            batteryTempC >= 38.0f -> ThermalSeverity.LIGHT
            else -> ThermalSeverity.COOL
        }

        return maxOf(statusSeverity, maxOf(headroomSeverity, batterySeverity))
    }

    private fun resolveBufferPreset(
        preset: BufferSizePreset,
        availRamMb: Int,
        isLowMemory: Boolean,
        wifiFreqMhz: Int,
        wifiLinkMbps: Int,
        severity: ThermalSeverity,
        guardMode: ThermalGuardMode
    ): Pair<BufferSizePreset, String> {
        if (preset != BufferSizePreset.AUTO) {
            return preset to "Manual preset · ${preset.label} TCP · ${preset.streamChunkKb} KB chunks"
        }

        // Combined conditions: RAM + Wi-Fi speed/band + Thermal state
        if (isLowMemory || (availRamMb in 1..900) ||
            (guardMode == ThermalGuardMode.SMART_GUARD && severity >= ThermalSeverity.SEVERE)
        ) {
            val cause = when {
                isLowMemory || (availRamMb in 1..900) -> "Low free RAM (${availRamMb} MB)"
                else -> "Thermal protection (${severity.label})"
            }
            return BufferSizePreset.KB_64 to "Auto → 64 KB ($cause)"
        }

        val is24Ghz = wifiFreqMhz in 2400..2500
        val isSlowLink = wifiLinkMbps in 1..149
        if (is24Ghz || isSlowLink ||
            guardMode == ThermalGuardMode.COOL_QUIET ||
            (guardMode == ThermalGuardMode.SMART_GUARD && severity == ThermalSeverity.MODERATE)
        ) {
            val cause = when {
                is24Ghz -> "2.4 GHz Wi-Fi"
                isSlowLink -> "${wifiLinkMbps} Mbps link"
                guardMode == ThermalGuardMode.COOL_QUIET -> "Cool & Quiet mode"
                else -> "Moderate heat"
            }
            return BufferSizePreset.KB_256 to "Auto → 256 KB ($cause)"
        }

        val isFastWifi = (wifiFreqMhz >= 4900 && wifiLinkMbps >= 600) || wifiLinkMbps >= 800
        val hasAbundantRam = availRamMb >= 2500
        if (isFastWifi && hasAbundantRam && severity == ThermalSeverity.COOL) {
            val band = if (wifiFreqMhz >= 5925) "6 GHz" else "5 GHz"
            return BufferSizePreset.MB_1 to "Auto → 1 MB ($band · ${wifiLinkMbps} Mbps · Cool)"
        }

        val bandTag = when {
            wifiFreqMhz >= 5925 -> "6 GHz"
            wifiFreqMhz >= 4900 -> "5 GHz"
            wifiFreqMhz >= 2400 -> "2.4 GHz"
            else -> "LAN"
        }
        val speedTag = if (wifiLinkMbps > 0) " · ${wifiLinkMbps} Mbps" else ""
        return BufferSizePreset.KB_512 to "Auto → 512 KB ($bandTag$speedTag · ${severity.label})"
    }

    private data class ThermalBudget(
        val aioThreads: Int,
        val maxPeers: Int,
        val codecFps: Int,
        val isThrottling: Boolean,
        val summary: String
    )

    private fun computeThermalBudget(
        guardMode: ThermalGuardMode,
        severity: ThermalSeverity,
        effectiveSoc: SocTweakMode,
        turboEnabled: Boolean,
        baseAioThreads: Int,
        configuredMaxPeers: Int,
        tvPriorityActive: Boolean
    ): ThermalBudget {
        val coolFps = when {
            !turboEnabled -> 30
            effectiveSoc == SocTweakMode.SNAPDRAGON -> 120
            effectiveSoc == SocTweakMode.EXYNOS -> 60
            else -> 60
        }
        val warmFps = when {
            !turboEnabled -> 30
            effectiveSoc == SocTweakMode.SNAPDRAGON -> 60
            effectiveSoc == SocTweakMode.EXYNOS -> 45
            else -> 45
        }
        val coolAio = if (tvPriorityActive) (baseAioThreads - 1).coerceAtLeast(2) else baseAioThreads

        return when (guardMode) {
            ThermalGuardMode.MAX_PERFORMANCE -> ThermalBudget(
                aioThreads = baseAioThreads,
                maxPeers = configuredMaxPeers,
                codecFps = coolFps,
                isThrottling = false,
                summary = if (tvPriorityActive) {
                    "Max Perf · TV Priority active ($baseAioThreads AIO threads)"
                } else {
                    "Max Perf · Unrestricted SoC clocks & peers"
                }
            )

            ThermalGuardMode.COOL_QUIET -> {
                val peers = (configuredMaxPeers * 0.70f).toInt().coerceAtLeast(20)
                ThermalBudget(
                    aioThreads = 2,
                    maxPeers = peers,
                    codecFps = 30,
                    isThrottling = severity >= ThermalSeverity.MODERATE,
                    summary = "Cool & Quiet · 30 fps cap · $peers peers · 2 AIO threads"
                )
            }

            ThermalGuardMode.SMART_GUARD -> when (severity) {
                ThermalSeverity.COOL -> ThermalBudget(
                    aioThreads = coolAio,
                    maxPeers = configuredMaxPeers,
                    codecFps = coolFps,
                    isThrottling = false,
                    summary = if (tvPriorityActive) {
                        "Cool · TV Priority lane active · Full speed"
                    } else {
                        "Cool · Full SoC speed active"
                    }
                )

                ThermalSeverity.LIGHT -> ThermalBudget(
                    aioThreads = coolAio.coerceAtMost(4),
                    maxPeers = configuredMaxPeers,
                    codecFps = warmFps,
                    isThrottling = false,
                    summary = "Warm · Pacing encoder to ${warmFps} fps"
                )

                ThermalSeverity.MODERATE -> {
                    val peers = (configuredMaxPeers * 0.65f).toInt().coerceAtLeast(20)
                    ThermalBudget(
                        aioThreads = 2,
                        maxPeers = peers,
                        codecFps = 30,
                        isThrottling = true,
                        summary = "Moderate heat · P2P trimmed to $peers peers · 30 fps encoder"
                    )
                }

                ThermalSeverity.SEVERE, ThermalSeverity.CRITICAL -> {
                    val peers = (configuredMaxPeers * 0.35f).toInt().coerceAtLeast(15)
                    ThermalBudget(
                        aioThreads = 2,
                        maxPeers = peers,
                        codecFps = 24,
                        isThrottling = true,
                        summary = "Hot · Protecting SoC ($peers peers, 64 KB buffer, 24 fps cap)"
                    )
                }
            }
        }
    }

    private fun readBatteryTemperatureC(): Float {
        return runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            if (tenths > 0) tenths / 10f else 0f
        }.getOrDefault(0f)
    }

    private fun readWifiRadioMetrics(): Pair<Int, Int> {
        return runCatching {
            var wifiInfo: WifiInfo? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    wifiInfo = caps.transportInfo as? WifiInfo
                }
            }
            if (wifiInfo == null) {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wifiInfo = wm?.connectionInfo
            }
            val freq = wifiInfo?.frequency?.takeIf { it > 0 } ?: 0
            val speed = wifiInfo?.linkSpeed?.takeIf { it > 0 } ?: 0
            freq to speed
        }.getOrDefault(0 to 0)
    }

    companion object {
        private const val HEADROOM_POLL_INTERVAL_MS = 15_000L
        private const val HEADROOM_MIN_COOLDOWN_MS = 12_000L
    }
}
