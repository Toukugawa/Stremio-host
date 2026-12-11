package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.db.RequestLogEntity
import com.example.data.model.CodecFilterConfig
import com.example.data.model.DetectedSocInfo
import com.example.data.model.HardwareCodecInfo
import com.example.data.model.MemoryCleanupReport
import com.example.data.model.SelfTestCheck
import com.example.data.model.ServerStats
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentSwarmUiState
import com.example.diagnostics.CrashReportSummary
import com.example.media.SocDetector
import com.example.ui.components.BeginnerLearnMoreTip
import com.example.ui.components.DiagnosticLogsExportCard
import com.example.ui.components.LivePeerPieceTelemetryCard
import com.example.ui.components.LogViewerTab
import com.example.ui.components.P2pEngineStatusCard
import com.example.ui.components.SocPerformanceTelemetryCard
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytes
import com.example.ui.components.formatTimestamp
import com.example.ui.components.localizedLabel
import com.example.ui.components.tr
import com.example.ui.theme.MonoFontFamily

@Composable
fun DiagnosticsScreen(
    stats: ServerStats,
    config: CodecFilterConfig,
    detectedSoc: DetectedSocInfo,
    socTelemetry: SocPerformanceTelemetry,
    memoryReport: MemoryCleanupReport,
    activeSwarms: List<TorrentSwarmUiState>,
    torrentEngineStatus: TorrentEngineStatus,
    selfTestChecks: List<SelfTestCheck>,
    requestLogs: List<RequestLogEntity>,
    hardwareCodecs: List<HardwareCodecInfo>,
    isRunningSelfTest: Boolean,
    isTabletMode: Boolean,
    diagnosticEventCount: Int,
    latestCrash: CrashReportSummary?,
    redactLocalIps: Boolean,
    onToggleRedactLocalIps: (Boolean) -> Unit,
    onOpenLogViewer: (LogViewerTab) -> Unit,
    onShareLogFile: () -> Unit,
    onSaveLogFile: () -> Unit,
    onCopyLogReport: () -> Unit,
    onRunSelfTest: () -> Unit,
    onClearLogs: () -> Unit,
    onRunMemoryCleanup: () -> Unit,
    onRefreshMemory: () -> Unit,
    onRefreshSocTelemetry: () -> Unit,
    onPurgeP2pCache: () -> Unit
) {
    LaunchedEffect(Unit) {
        onRefreshMemory()
    }

    if (isTabletMode) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    LivePeerPieceTelemetryCard(
                        connectedClients = stats.connectedClients,
                        activeSwarms = activeSwarms,
                        engineStatus = torrentEngineStatus
                    )
                }
                item {
                    DiagnosticLogsExportCard(
                        eventCount = diagnosticEventCount,
                        latestCrash = latestCrash,
                        redactLocalIps = redactLocalIps,
                        onToggleRedactLocalIps = onToggleRedactLocalIps,
                        onOpenViewer = onOpenLogViewer,
                        onShareLogFile = onShareLogFile,
                        onSaveLogFile = onSaveLogFile,
                        onCopyReport = onCopyLogReport
                    )
                }
                item {
                    SelfTestCard(
                        selfTestChecks = selfTestChecks,
                        isRunningSelfTest = isRunningSelfTest,
                        onRunSelfTest = onRunSelfTest
                    )
                }
                item {
                    SocPerformanceTelemetryCard(
                        detectedSoc = detectedSoc,
                        config = config,
                        telemetry = socTelemetry,
                        onRefreshTelemetry = onRefreshSocTelemetry
                    )
                }
                item {
                    P2pEngineStatusCard(
                        engineStatus = torrentEngineStatus,
                        p2pEnabled = config.p2pEnabled,
                        onPurgeP2pCache = onPurgeP2pCache
                    )
                }
                item {
                    SessionMemoryHealthCard(
                        memoryReport = memoryReport,
                        autoCleanupEnabled = config.autoMemoryCleanup,
                        onRunMemoryCleanup = onRunMemoryCleanup
                    )
                }
                item {
                    HardwareCodecEngineCard(
                        config = config,
                        detectedSoc = detectedSoc,
                        hardwareCodecs = hardwareCodecs
                    )
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    TrafficInspectorHeader(
                        stats = stats,
                        logCount = requestLogs.size,
                        onClearLogs = onClearLogs
                    )
                }
                if (requestLogs.isEmpty()) {
                    item { EmptyTrafficCard() }
                } else {
                    items(requestLogs.take(40), key = { it.id }) { log ->
                        RequestLogCard(log = log)
                    }
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                LivePeerPieceTelemetryCard(
                    connectedClients = stats.connectedClients,
                    activeSwarms = activeSwarms,
                    engineStatus = torrentEngineStatus
                )
            }
            item {
                DiagnosticLogsExportCard(
                    eventCount = diagnosticEventCount,
                    latestCrash = latestCrash,
                    redactLocalIps = redactLocalIps,
                    onToggleRedactLocalIps = onToggleRedactLocalIps,
                    onOpenViewer = onOpenLogViewer,
                    onShareLogFile = onShareLogFile,
                    onSaveLogFile = onSaveLogFile,
                    onCopyReport = onCopyLogReport
                )
            }
            item {
                SelfTestCard(
                    selfTestChecks = selfTestChecks,
                    isRunningSelfTest = isRunningSelfTest,
                    onRunSelfTest = onRunSelfTest
                )
            }
            item {
                SocPerformanceTelemetryCard(
                    detectedSoc = detectedSoc,
                    config = config,
                    telemetry = socTelemetry,
                    onRefreshTelemetry = onRefreshSocTelemetry
                )
            }
            item {
                P2pEngineStatusCard(
                    engineStatus = torrentEngineStatus,
                    p2pEnabled = config.p2pEnabled,
                    onPurgeP2pCache = onPurgeP2pCache
                )
            }
            item {
                SessionMemoryHealthCard(
                    memoryReport = memoryReport,
                    autoCleanupEnabled = config.autoMemoryCleanup,
                    onRunMemoryCleanup = onRunMemoryCleanup
                )
            }
            item {
                TrafficInspectorHeader(
                    stats = stats,
                    logCount = requestLogs.size,
                    onClearLogs = onClearLogs
                )
            }
            if (requestLogs.isEmpty()) {
                item { EmptyTrafficCard() }
            } else {
                items(requestLogs.take(40), key = { it.id }) { log ->
                    RequestLogCard(log = log)
                }
            }
            item {
                HardwareCodecEngineCard(
                    config = config,
                    detectedSoc = detectedSoc,
                    hardwareCodecs = hardwareCodecs
                )
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun SessionMemoryHealthCard(
    memoryReport: MemoryCleanupReport,
    autoCleanupEnabled: Boolean,
    onRunMemoryCleanup: () -> Unit
) {
    val heapFraction = if (memoryReport.heapMaxMb > 0) {
        (memoryReport.heapUsedMb.toFloat() / memoryReport.heapMaxMb.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val statusColor = when {
        memoryReport.isLowMemory || heapFraction > 0.85f -> MaterialTheme.colorScheme.error
        heapFraction > 0.65f -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CleaningServices,
                        contentDescription = null,
                        tint = statusColor
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_memory_health_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = tr(R.string.card_memory_health_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = if (autoCleanupEnabled) tr(R.string.badge_auto_clean) else tr(R.string.badge_manual),
                    containerColor = if (autoCleanupEnabled) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (autoCleanupEnabled) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = tr(R.string.label_app_heap),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${memoryReport.heapUsedMb} / ${memoryReport.heapMaxMb} MB",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = statusColor
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = tr(R.string.label_device_free_ram),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${memoryReport.systemAvailMb} / ${memoryReport.systemTotalMb} MB",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            LinearProgressIndicator(
                progress = { heapFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = statusColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerLowest
            )

            if (memoryReport.lastCleanupTimestampMs > 0L) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    Text(
                        text = "${formatTimestamp(memoryReport.lastCleanupTimestampMs)} · ${memoryReport.lastCleanupTrigger} · Freed ${memoryReport.freedHeapMb} MB · ${memoryReport.clearedMetadataEntries} URL cache · ${memoryReport.removedTempFiles} temp",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            OutlinedButton(
                onClick = onRunMemoryCleanup,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("run_memory_cleanup_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(tr(R.string.action_run_memory_cleanup), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SelfTestCard(
    selfTestChecks: List<SelfTestCheck>,
    isRunningSelfTest: Boolean,
    onRunSelfTest: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.NetworkCheck,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = tr(R.string.card_selftest_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = tr(R.string.card_selftest_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_selftest_body,
                testTag = "tip_selftest"
            )

            Button(
                onClick = onRunSelfTest,
                enabled = !isRunningSelfTest,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("run_self_test_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (isRunningSelfTest) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(tr(R.string.action_testing_self_test), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Icon(Icons.Filled.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(tr(R.string.action_run_self_test), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (selfTestChecks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    selfTestChecks.forEach { check ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (check.passed) {
                                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (check.passed) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)
                                else MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (check.passed) Icons.Filled.CheckCircle else Icons.Filled.Error,
                                    contentDescription = null,
                                    tint = if (check.passed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = check.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = check.detail,
                                        fontFamily = MonoFontFamily,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!check.fixHint.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = tr(R.string.label_fix_prefix, check.fixHint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficInspectorHeader(
    stats: ServerStats,
    logCount: Int,
    onClearLogs: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tr(R.string.section_live_traffic, logCount),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = if (stats.isRunning) {
                    tr(R.string.traffic_capturing, stats.port)
                } else {
                    tr(R.string.traffic_standby)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (logCount > 0) {
            TextButton(
                onClick = onClearLogs,
                modifier = Modifier.testTag("clear_logs_button")
            ) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(tr(R.string.action_clear_logs))
            }
        }
    }
}

@Composable
private fun EmptyTrafficCard() {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = tr(R.string.empty_traffic_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = tr(R.string.empty_traffic_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RequestLogCard(log: RequestLogEntity) {
    val statusColor = when {
        log.statusCode in 200..299 -> MaterialTheme.colorScheme.tertiary
        log.statusCode in 300..399 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    val statusContainer = when {
        log.statusCode in 200..299 -> MaterialTheme.colorScheme.tertiaryContainer
        log.statusCode in 300..399 -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = "${log.statusCode} ${log.method}",
                        containerColor = statusContainer,
                        contentColor = statusColor
                    )
                    Text(
                        text = log.clientIp,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "${formatTimestamp(log.timestampMs)} · ${log.latencyMs}ms",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = log.path,
                fontFamily = MonoFontFamily,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val metaLine = buildString {
                append(log.mimeType)
                if (!log.rangeHeader.isNullOrBlank()) append(" · ${log.rangeHeader}")
                if (log.bytesServed > 0) append(" · ${formatBytes(log.bytesServed)}")
            }
            Text(
                text = metaLine,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = log.diagnosis,
                style = MaterialTheme.typography.bodySmall,
                color = if (log.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HardwareCodecEngineCard(
    config: CodecFilterConfig,
    detectedSoc: DetectedSocInfo,
    hardwareCodecs: List<HardwareCodecInfo>
) {
    val effectiveSoc = SocDetector.resolveEffectiveSoc(config.socTweakMode, detectedSoc)
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Column {
                    Text(
                        text = tr(R.string.card_hw_codec_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = tr(R.string.card_hw_codec_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Active Silicon & Pipeline Summary
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = tr(R.string.active_pipeline_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = detectedSoc.chipsetName,
                        fontFamily = MonoFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = if (config.useSoftwareEncoder) tr(R.string.badge_sw_fallback) else effectiveSoc.localizedLabel(),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                        StatusPill(
                            text = if (config.enableDirtyFrag) tr(R.string.badge_dirty_frag) else tr(R.string.badge_clean_mp4),
                            containerColor = if (config.enableDirtyFrag) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.tertiaryContainer
                            },
                            contentColor = if (config.enableDirtyFrag) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            }
                        )
                        StatusPill(
                            text = if (config.legacyHlsStrictMp4) "HLS v3" else "HLS v4",
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            hardwareCodecs.forEach { codec ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = codec.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = codec.name,
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusPill(
                        text = if (codec.isHardwareAccelerated) tr(R.string.badge_hw_accel) else tr(R.string.badge_sw_fallback),
                        containerColor = if (codec.isHardwareAccelerated) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (codec.isHardwareAccelerated) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}
