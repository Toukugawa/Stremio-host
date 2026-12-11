package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.CodecFilterConfig
import com.example.data.model.DetectedSocInfo
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.ThermalGuardMode
import com.example.data.model.ThermalSeverity
import com.example.media.SocDetector
import com.example.ui.theme.MonoFontFamily
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocPerformanceTelemetryCard(
    detectedSoc: DetectedSocInfo,
    config: CodecFilterConfig,
    telemetry: SocPerformanceTelemetry,
    onRefreshTelemetry: () -> Unit
) {
    val effectiveSoc = SocDetector.resolveEffectiveSoc(config.socTweakMode, detectedSoc)
    val thermalAccent = when (telemetry.thermalSeverity) {
        ThermalSeverity.COOL -> MaterialTheme.colorScheme.tertiary
        ThermalSeverity.LIGHT -> MaterialTheme.colorScheme.primary
        ThermalSeverity.MODERATE -> MaterialTheme.colorScheme.secondary
        ThermalSeverity.SEVERE, ThermalSeverity.CRITICAL -> MaterialTheme.colorScheme.error
    }
    val thermalContainer = when (telemetry.thermalSeverity) {
        ThermalSeverity.COOL -> MaterialTheme.colorScheme.tertiaryContainer
        ThermalSeverity.LIGHT -> MaterialTheme.colorScheme.primaryContainer
        ThermalSeverity.MODERATE -> MaterialTheme.colorScheme.secondaryContainer
        ThermalSeverity.SEVERE, ThermalSeverity.CRITICAL -> MaterialTheme.colorScheme.errorContainer
    }

    val headroomProgress = when {
        telemetry.thermalHeadroom != null -> telemetry.thermalHeadroom.coerceIn(0f, 1f)
        telemetry.batteryTempC > 0f -> ((telemetry.batteryTempC - 25f) / 22f).coerceIn(0.08f, 1f)
        else -> when (telemetry.thermalSeverity) {
            ThermalSeverity.COOL -> 0.18f
            ThermalSeverity.LIGHT -> 0.45f
            ThermalSeverity.MODERATE -> 0.72f
            ThermalSeverity.SEVERE -> 0.90f
            ThermalSeverity.CRITICAL -> 1.0f
        }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = 1.dp,
            color = if (telemetry.isThermalThrottling) {
                thermalAccent.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("soc_telemetry_card")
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
                        imageVector = Icons.Filled.Speed,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_soc_telemetry_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "${detectedSoc.chipsetName} · ${detectedSoc.architectureTag}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshTelemetry,
                    modifier = Modifier.testTag("refresh_soc_telemetry_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = tr(R.string.cd_refresh_soc),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Hardware Silicon Capability Pills
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill(
                    text = effectiveSoc.localizedLabel(),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                )
                StatusPill(
                    text = tr(R.string.label_cores_short, detectedSoc.cpuCoreCount),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
                if (detectedSoc.hasHwHevcDecoder) {
                    StatusPill(
                        text = "HEVC HW",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.tertiary
                    )
                }
                if (detectedSoc.hasHwAv1Decoder) {
                    StatusPill(
                        text = "AV1 HW",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.tertiary
                    )
                }
                if (detectedSoc.supportsHdrToneMap && config.hdrToSdrToneMapEnabled) {
                    StatusPill(
                        text = "HDR→SDR GPU",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.secondary
                    )
                }
                if (telemetry.adpfSupported) {
                    StatusPill(
                        text = "ADPF",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Thermal Guard Panel
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                text = telemetry.thermalSeverity.localizedLabel(),
                                containerColor = thermalContainer,
                                contentColor = thermalAccent
                            )
                            StatusPill(
                                text = config.thermalGuardMode.localizedLabel(),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val tempLabel = if (telemetry.batteryTempC > 0f) {
                            String.format(Locale.US, "%.1f°C", telemetry.batteryTempC)
                        } else {
                            "— °C"
                        }
                        val headroomLabel = telemetry.thermalHeadroom?.let {
                            " · ${(it * 100f).toInt()}%"
                        }.orEmpty()
                        Text(
                            text = "$tempLabel$headroomLabel",
                            fontFamily = MonoFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = thermalAccent
                        )
                    }

                    LinearProgressIndicator(
                        progress = { headroomProgress },
                        color = thermalAccent,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                    )

                    Text(
                        text = localizeGuardSummary(telemetry, config.thermalGuardMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Active Buffer, Radio & Workload Matrix
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = localizeBufferReason(telemetry, config.bufferSizePreset),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(
                            text = if (telemetry.tvPriorityActive) {
                                tr(R.string.badge_tv_priority)
                            } else {
                                tr(R.string.badge_balanced)
                            },
                            containerColor = if (telemetry.tvPriorityActive) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (telemetry.tvPriorityActive) {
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
                        TelemetryStatItem(
                            label = tr(R.string.stat_tcp_chunk),
                            value = "${telemetry.resolvedTcpBufferKb}K / ${telemetry.resolvedStreamChunkKb}K"
                        )
                        TelemetryStatItem(
                            label = tr(R.string.stat_read_ahead),
                            value = "${telemetry.resolvedReadAheadMb} MB"
                        )
                        TelemetryStatItem(
                            label = tr(R.string.stat_p2p_workers),
                            value = "${telemetry.effectiveP2pAioThreads}T / ${telemetry.effectiveP2pMaxConnections}"
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val wifiText = if (telemetry.wifiLinkSpeedMbps > 0) {
                            "${telemetry.wifiBandLabel} · ${telemetry.wifiLinkSpeedMbps}M"
                        } else {
                            telemetry.wifiBandLabel
                        }
                        TelemetryStatItem(
                            label = tr(R.string.stat_wifi_link),
                            value = wifiText
                        )
                        TelemetryStatItem(
                            label = tr(R.string.stat_encoder_rate),
                            value = "${telemetry.effectiveCodecOperatingRateFps} fps"
                        )
                        TelemetryStatItem(
                            label = tr(R.string.stat_wifi_boost),
                            value = if (telemetry.wifiLowLatencyLockHeld) {
                                tr(R.string.status_active)
                            } else {
                                tr(R.string.status_standby)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatItem(
    label: String,
    value: String
) {
    Column {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 0.5.sp
        )
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocEngineSettingsCard(
    detectedSoc: DetectedSocInfo,
    config: CodecFilterConfig,
    telemetry: SocPerformanceTelemetry,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onNotify: (String) -> Unit
) {
    val effectiveSoc = SocDetector.resolveEffectiveSoc(config.socTweakMode, detectedSoc)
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
                        imageVector = Icons.Filled.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_soc_settings_title),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = tr(R.string.card_soc_settings_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                StatusPill(
                    text = effectiveSoc.localizedLabel(),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                )
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_soc_engine_body,
                testTag = "tip_soc_engine"
            )

            // Thermal Guard Policy Selector
            Text(
                text = tr(R.string.label_thermal_policy),
                style = MaterialTheme.typography.titleSmall
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ThermalGuardMode.entries.forEach { mode ->
                    val modeLabel = mode.localizedLabel()
                    FilterChip(
                        selected = config.thermalGuardMode == mode,
                        onClick = {
                            onUpdateConfig { it.copy(thermalGuardMode = mode) }
                            onNotify(modeLabel)
                        },
                        label = { Text(modeLabel) },
                        modifier = Modifier.testTag("thermal_mode_${mode.id}")
                    )
                }
            }
            Text(
                text = config.thermalGuardMode.localizedDetail(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Live status strip
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Text(
                    text = "${detectedSoc.architectureTag} · ${tr(R.string.label_cores_short, detectedSoc.cpuCoreCount)} · ${localizeGuardSummary(telemetry, config.thermalGuardMode)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SocToggleRow(
                title = tr(R.string.label_hdr_tone_map),
                subtitle = tr(R.string.label_hdr_tone_map_desc),
                checked = config.hdrToSdrToneMapEnabled,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(hdrToSdrToneMapEnabled = checked) }
                },
                testTag = "hdr_tone_map_switch"
            )

            SocToggleRow(
                title = tr(R.string.label_turbo_codec_rate),
                subtitle = tr(R.string.label_turbo_codec_rate_desc),
                checked = config.turboCodecOperatingRate,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(turboCodecOperatingRate = checked) }
                },
                testTag = "turbo_codec_rate_switch"
            )

            SocToggleRow(
                title = tr(R.string.label_adaptive_workload),
                subtitle = tr(R.string.label_adaptive_workload_desc),
                checked = config.adaptiveWorkloadScheduler,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(adaptiveWorkloadScheduler = checked) }
                },
                testTag = "adaptive_workload_switch"
            )

            SocToggleRow(
                title = tr(R.string.label_high_throughput_tcp),
                subtitle = tr(R.string.label_high_throughput_tcp_desc),
                checked = config.highThroughputTcpEnabled,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(highThroughputTcpEnabled = checked) }
                },
                testTag = "high_throughput_tcp_switch"
            )
        }
    }
}

@Composable
private fun SocToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
