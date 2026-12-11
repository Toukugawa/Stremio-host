package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.AppLanguage
import com.example.data.model.AppThemeMode
import com.example.data.model.BufferSizePreset
import com.example.data.model.CodecFilterConfig
import com.example.data.model.ColorMixLevel
import com.example.data.model.DetectedSocInfo
import com.example.data.model.LayoutFormMode
import com.example.data.model.ScreenFormInfo
import com.example.data.model.ServerStats
import com.example.data.model.SocPerformanceTelemetry
import com.example.ui.components.BeginnerLearnMoreTip
import com.example.ui.components.SocEngineSettingsCard
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytes
import com.example.ui.components.localizeBufferReason
import com.example.ui.components.localizedLabel
import com.example.ui.components.tr
import com.example.ui.theme.MonoFontFamily

@Composable
fun SettingsScreen(
    stats: ServerStats,
    config: CodecFilterConfig,
    detectedSoc: DetectedSocInfo,
    socTelemetry: SocPerformanceTelemetry,
    screenFormInfo: ScreenFormInfo,
    detectedDeviceLanguage: AppLanguage,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onClearStreamCache: () -> Unit,
    onClearTranscodedFiles: () -> Unit,
    onPurgeP2pCache: () -> Unit,
    onNotify: (String) -> Unit
) {
    val savedHeadersMsg = tr(R.string.toast_saved_headers)
    var portText by remember { mutableStateOf(config.serverPort.toString()) }
    var userAgentText by remember { mutableStateOf(config.customUserAgent) }
    var refererText by remember { mutableStateOf(config.customReferer) }

    LaunchedEffect(config.serverPort) {
        portText = config.serverPort.toString()
    }
    LaunchedEffect(config.customUserAgent, config.customReferer) {
        userAgentText = config.customUserAgent
        refererText = config.customReferer
    }

    if (screenFormInfo.isTabletMode) {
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
                    DisplayLanguageAndFormCard(
                        config = config,
                        screenFormInfo = screenFormInfo,
                        detectedDeviceLanguage = detectedDeviceLanguage,
                        onUpdateConfig = onUpdateConfig
                    )
                }
                item {
                    LanNetworkingCard(
                        config = config,
                        portText = portText,
                        onPortTextChange = { portText = it },
                        onUpdateConfig = onUpdateConfig,
                        onNotify = onNotify
                    )
                }
                item {
                    SocEngineSettingsCard(
                        detectedSoc = detectedSoc,
                        config = config,
                        telemetry = socTelemetry,
                        onUpdateConfig = onUpdateConfig,
                        onNotify = onNotify
                    )
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    P2pTorrentEngineCard(
                        stats = stats,
                        config = config,
                        onUpdateConfig = onUpdateConfig,
                        onPurgeP2pCache = onPurgeP2pCache,
                        onNotify = onNotify
                    )
                }
                item {
                    DiskCacheStorageCard(
                        stats = stats,
                        config = config,
                        socTelemetry = socTelemetry,
                        onUpdateConfig = onUpdateConfig,
                        onClearStreamCache = onClearStreamCache,
                        onClearTranscodedFiles = onClearTranscodedFiles,
                        onNotify = onNotify
                    )
                }
                item {
                    UpstreamProxyHeadersCard(
                        userAgentText = userAgentText,
                        refererText = refererText,
                        onUserAgentChange = { userAgentText = it },
                        onRefererChange = { refererText = it },
                        onSave = {
                            onUpdateConfig {
                                it.copy(
                                    customUserAgent = userAgentText.trim().ifBlank { "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) StreamBridge/1.0" },
                                    customReferer = refererText.trim()
                                )
                            }
                            onNotify(savedHeadersMsg)
                        }
                    )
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
                DisplayLanguageAndFormCard(
                    config = config,
                    screenFormInfo = screenFormInfo,
                    detectedDeviceLanguage = detectedDeviceLanguage,
                    onUpdateConfig = onUpdateConfig
                )
            }
            item {
                LanNetworkingCard(
                    config = config,
                    portText = portText,
                    onPortTextChange = { portText = it },
                    onUpdateConfig = onUpdateConfig,
                    onNotify = onNotify
                )
            }
            item {
                SocEngineSettingsCard(
                    detectedSoc = detectedSoc,
                    config = config,
                    telemetry = socTelemetry,
                    onUpdateConfig = onUpdateConfig,
                    onNotify = onNotify
                )
            }
            item {
                P2pTorrentEngineCard(
                    stats = stats,
                    config = config,
                    onUpdateConfig = onUpdateConfig,
                    onPurgeP2pCache = onPurgeP2pCache,
                    onNotify = onNotify
                )
            }
            item {
                DiskCacheStorageCard(
                    stats = stats,
                    config = config,
                    socTelemetry = socTelemetry,
                    onUpdateConfig = onUpdateConfig,
                    onClearStreamCache = onClearStreamCache,
                    onClearTranscodedFiles = onClearTranscodedFiles,
                    onNotify = onNotify
                )
            }
            item {
                UpstreamProxyHeadersCard(
                    userAgentText = userAgentText,
                    refererText = refererText,
                    onUserAgentChange = { userAgentText = it },
                    onRefererChange = { refererText = it },
                    onSave = {
                        onUpdateConfig {
                            it.copy(
                                customUserAgent = userAgentText.trim().ifBlank { "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) StreamBridge/1.0" },
                                customReferer = refererText.trim()
                            )
                        }
                        onNotify(savedHeadersMsg)
                    }
                )
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayLanguageAndFormCard(
    config: CodecFilterConfig,
    screenFormInfo: ScreenFormInfo,
    detectedDeviceLanguage: AppLanguage,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit
) {
    val detectedFormLocalized = if (screenFormInfo.detectedFormLabel == "Tablet") {
        tr(R.string.form_tablet)
    } else {
        tr(R.string.form_phone)
    }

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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(tr(R.string.card_display_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = tr(R.string.card_display_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 1. Device Language Auto-Detect + 6-Language Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr(R.string.label_app_language), style = MaterialTheme.typography.titleSmall)
                StatusPill(
                    text = tr(R.string.label_device_language_badge, detectedDeviceLanguage.nativeLabel),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AppLanguage.entries.forEach { lang ->
                    val label = if (lang == AppLanguage.AUTO) tr(R.string.lang_auto) else lang.nativeLabel
                    FilterChip(
                        selected = config.appLanguage == lang,
                        onClick = { onUpdateConfig { it.copy(appLanguage = lang) } },
                        label = { Text(label) },
                        modifier = Modifier.testTag("lang_${lang.code}")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 2. Eye-Comfort Theme Mode + Material You Color Mix
            Text(tr(R.string.label_eye_comfort_theme), style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AppThemeMode.entries.forEach { mode ->
                    val label = when (mode) {
                        AppThemeMode.SYSTEM -> tr(R.string.theme_system)
                        AppThemeMode.SOFT_LIGHT -> tr(R.string.theme_soft_light)
                        AppThemeMode.CALM_DARK -> tr(R.string.theme_calm_dark)
                    }
                    FilterChip(
                        selected = config.themeMode == mode,
                        onClick = { onUpdateConfig { it.copy(themeMode = mode) } },
                        label = { Text(label) },
                        modifier = Modifier.testTag("theme_${mode.id}")
                    )
                }
            }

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
                    Text(
                        text = tr(R.string.label_material_you_mix),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = tr(R.string.label_material_you_mix_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.useMaterialYou,
                    onCheckedChange = { enabled ->
                        onUpdateConfig { it.copy(useMaterialYou = enabled) }
                    },
                    modifier = Modifier.testTag("material_you_switch")
                )
            }

            AnimatedVisibility(visible = config.useMaterialYou) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = tr(R.string.label_color_mix_balance),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ColorMixLevel.entries.forEach { level ->
                            val label = when (level) {
                                ColorMixLevel.DREAM_CHASER -> tr(R.string.mix_dream_chaser)
                                ColorMixLevel.BALANCED -> tr(R.string.mix_balanced)
                                ColorMixLevel.WALLPAPER -> tr(R.string.mix_wallpaper)
                            }
                            FilterChip(
                                selected = config.colorMixLevel == level,
                                onClick = { onUpdateConfig { it.copy(colorMixLevel = level) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("mix_${level.id}")
                            )
                        }
                    }
                }
            }

            // Live Color Mix Swatch Preview
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = tr(R.string.label_live_palette_preview),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary,
                            MaterialTheme.colorScheme.secondary
                        ).forEach { swatch ->
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .background(swatch, CircleShape)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 3. Screen Ratio & Tablet/Phone Form Factor
            Text(tr(R.string.label_form_factor), style = MaterialTheme.typography.titleSmall)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Text(
                    text = tr(
                        R.string.form_detected_readout,
                        screenFormInfo.widthDp,
                        screenFormInfo.heightDp,
                        screenFormInfo.aspectRatioLabel,
                        detectedFormLocalized
                    ),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LayoutFormMode.entries.forEach { mode ->
                    val label = when (mode) {
                        LayoutFormMode.AUTO -> tr(R.string.form_auto)
                        LayoutFormMode.PHONE -> tr(R.string.form_phone)
                        LayoutFormMode.TABLET -> tr(R.string.form_tablet)
                    }
                    FilterChip(
                        selected = config.layoutFormMode == mode,
                        onClick = { onUpdateConfig { it.copy(layoutFormMode = mode) } },
                        label = { Text(label) },
                        modifier = Modifier.testTag("form_${mode.id}")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanNetworkingCard(
    config: CodecFilterConfig,
    portText: String,
    onPortTextChange: (String) -> Unit,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onNotify: (String) -> Unit
) {
    val invalidPortMsg = tr(R.string.toast_port_invalid)
    val portUpdatedFmt = tr(R.string.toast_port_updated, 11470)
    val unlimitedLabel = tr(R.string.label_unlimited)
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(tr(R.string.card_lan_network_title), style = MaterialTheme.typography.titleLarge)
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_lan_network_body,
                testTag = "tip_lan_network"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { onPortTextChange(it.filter { ch -> ch.isDigit() }.take(5)) },
                    label = { Text(tr(R.string.label_http_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("server_port_input"),
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = {
                        val parsed = portText.toIntOrNull()
                        if (parsed == null || parsed !in 1024..65535) {
                            onNotify(invalidPortMsg)
                        } else {
                            onUpdateConfig { it.copy(serverPort = parsed) }
                            onNotify(portUpdatedFmt.replace("11470", parsed.toString()))
                        }
                    },
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("apply_port_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(tr(R.string.action_apply))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(11470 to "11470 (Stremio)", 8080 to "8080", 12470 to "12470").forEach { (p, label) ->
                    FilterChip(
                        selected = config.serverPort == p,
                        onClick = {
                            onPortTextChange(p.toString())
                            onUpdateConfig { it.copy(serverPort = p) }
                            onNotify(portUpdatedFmt.replace("11470", p.toString()))
                        },
                        label = { Text(label) }
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            var sliderLimitMbps by remember(config.downstreamLimitMbps) {
                mutableFloatStateOf(config.downstreamLimitMbps.toFloat().coerceIn(0f, 80f))
            }
            val displayedLimitMbps = sliderLimitMbps.toInt()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr(R.string.label_downstream_limiter),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (displayedLimitMbps <= 0) unlimitedLabel else "$displayedLimitMbps Mbps",
                    fontFamily = MonoFontFamily,
                    color = if (displayedLimitMbps <= 0) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }
            Text(
                text = tr(R.string.label_downstream_limiter_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(0, 8, 15, 25, 50).forEach { mbps ->
                    val label = if (mbps == 0) unlimitedLabel else "$mbps Mbps"
                    FilterChip(
                        selected = displayedLimitMbps == mbps,
                        onClick = {
                            sliderLimitMbps = mbps.toFloat()
                            onUpdateConfig { it.copy(downstreamLimitMbps = mbps) }
                            onNotify(label)
                        },
                        label = { Text(label) },
                        modifier = Modifier.testTag("rate_limit_$mbps")
                    )
                }
            }
            Slider(
                value = sliderLimitMbps,
                onValueChange = { v -> sliderLimitMbps = v },
                onValueChangeFinished = {
                    val committed = sliderLimitMbps.toInt()
                    if (committed != config.downstreamLimitMbps) {
                        onUpdateConfig { it.copy(downstreamLimitMbps = committed) }
                    }
                },
                valueRange = 0f..80f,
                steps = 15,
                modifier = Modifier.testTag("rate_limit_slider")
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingToggleRow(
                title = tr(R.string.switch_nsd_title),
                subtitle = tr(R.string.switch_nsd_desc),
                checked = config.enableNsdDiscovery,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(enableNsdDiscovery = checked) }
                }
            )

            SettingToggleRow(
                title = tr(R.string.switch_wakelock_title),
                subtitle = tr(R.string.switch_wakelock_desc),
                checked = config.keepWakeLock,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(keepWakeLock = checked) }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun P2pTorrentEngineCard(
    stats: ServerStats,
    config: CodecFilterConfig,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onPurgeP2pCache: () -> Unit,
    onNotify: (String) -> Unit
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(tr(R.string.card_p2p_engine_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = tr(R.string.card_p2p_engine_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_p2p_engine_body,
                testTag = "tip_p2p_engine"
            )

            SettingToggleRow(
                title = tr(R.string.label_p2p_enable),
                subtitle = tr(R.string.label_p2p_enable_desc),
                checked = config.p2pEnabled,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(p2pEnabled = checked) }
                },
                switchTag = "p2p_enabled_switch"
            )

            AnimatedVisibility(visible = config.p2pEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tr(R.string.label_p2p_upload_cap),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                config.p2pUploadLimitKbps <= 0 -> tr(R.string.label_unlimited)
                                config.p2pUploadLimitKbps >= 1024 -> "${config.p2pUploadLimitKbps / 1024} MB/s"
                                else -> "${config.p2pUploadLimitKbps} KB/s"
                            },
                            fontFamily = MonoFontFamily,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Text(
                        text = tr(R.string.label_p2p_upload_cap_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            0 to tr(R.string.label_unlimited),
                            256 to "256 KB/s",
                            512 to "512 KB/s",
                            1024 to "1 MB/s",
                            2048 to "2 MB/s"
                        ).forEach { (kbps, label) ->
                            FilterChip(
                                selected = config.p2pUploadLimitKbps == kbps,
                                onClick = {
                                    onUpdateConfig { it.copy(p2pUploadLimitKbps = kbps) }
                                    onNotify(label)
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("p2p_upload_$kbps")
                            )
                        }
                    }

                    var peerSlider by remember(config.p2pMaxConnections) {
                        mutableFloatStateOf(config.p2pMaxConnections.toFloat().coerceIn(20f, 150f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(tr(R.string.label_p2p_max_peers), style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = tr(R.string.label_peers_count, peerSlider.toInt()),
                            fontFamily = MonoFontFamily,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Slider(
                        value = peerSlider,
                        onValueChange = { peerSlider = it },
                        onValueChangeFinished = {
                            val committed = peerSlider.toInt()
                            if (committed != config.p2pMaxConnections) {
                                onUpdateConfig { it.copy(p2pMaxConnections = committed) }
                            }
                        },
                        valueRange = 20f..150f,
                        steps = 12,
                        modifier = Modifier.testTag("p2p_max_peers_slider")
                    )

                    Text(tr(R.string.label_p2p_idle_purge), style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(2, 5, 15, 30).forEach { mins ->
                            val minLabel = tr(R.string.label_minutes_short, mins)
                            FilterChip(
                                selected = config.p2pIdlePurgeMinutes == mins,
                                onClick = {
                                    onUpdateConfig { it.copy(p2pIdlePurgeMinutes = mins) }
                                    onNotify(minLabel)
                                },
                                label = { Text(minLabel) },
                                modifier = Modifier.testTag("p2p_purge_${mins}m")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tr(R.string.label_temp_p2p_cache, stats.activeP2pSwarms),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = formatBytes(stats.p2pCacheBytes),
                            fontFamily = MonoFontFamily,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    OutlinedButton(
                        onClick = onPurgeP2pCache,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("settings_purge_p2p_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(tr(R.string.action_purge_p2p_cache), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiskCacheStorageCard(
    stats: ServerStats,
    config: CodecFilterConfig,
    socTelemetry: SocPerformanceTelemetry,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onClearStreamCache: () -> Unit,
    onClearTranscodedFiles: () -> Unit,
    onNotify: (String) -> Unit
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Text(tr(R.string.card_disk_cache_title), style = MaterialTheme.typography.titleLarge)
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_buffer_cache_body,
                testTag = "tip_buffer_cache"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(tr(R.string.label_stream_cache_used), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatBytes(stats.diskCacheBytes), fontFamily = MonoFontFamily, color = MaterialTheme.colorScheme.primary)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(tr(R.string.label_transcoded_used), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatBytes(stats.transcodedBytes), fontFamily = MonoFontFamily, color = MaterialTheme.colorScheme.secondary)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Unified Stream & TCP Buffer Size Preset (Auto + Manual tiers)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr(R.string.label_buffer_preset),
                    style = MaterialTheme.typography.titleSmall
                )
                StatusPill(
                    text = tr(R.string.buffer_live_badge, socTelemetry.resolvedTcpBufferKb),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = tr(R.string.label_buffer_preset_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                BufferSizePreset.entries.forEach { preset ->
                    val presetLabel = preset.localizedLabel()
                    FilterChip(
                        selected = config.bufferSizePreset == preset,
                        onClick = {
                            onUpdateConfig {
                                it.copy(
                                    bufferSizePreset = preset,
                                    readAheadMb = if (preset == BufferSizePreset.AUTO) it.readAheadMb else preset.recommendedReadAheadMb
                                )
                            }
                            onNotify(presetLabel)
                        },
                        label = { Text(presetLabel) },
                        modifier = Modifier.testTag("buffer_preset_${preset.id}")
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Text(
                    text = tr(
                        R.string.buffer_live_summary,
                        localizeBufferReason(socTelemetry, config.bufferSizePreset),
                        socTelemetry.resolvedStreamChunkKb,
                        socTelemetry.resolvedReadAheadMb
                    ),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(tr(R.string.label_max_cache_quota), style = MaterialTheme.typography.titleSmall)
                Text("${config.maxCacheSizeMb} MB", fontFamily = MonoFontFamily, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = config.maxCacheSizeMb.toFloat(),
                onValueChange = { v -> onUpdateConfig { it.copy(maxCacheSizeMb = v.toInt()) } },
                valueRange = 512f..8192f,
                steps = 14
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(tr(R.string.label_read_ahead_window), style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (config.bufferSizePreset == BufferSizePreset.AUTO) {
                        "${tr(R.string.buffer_auto)} (${socTelemetry.resolvedReadAheadMb} MB)"
                    } else {
                        "${config.readAheadMb} MB"
                    },
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Slider(
                value = if (config.bufferSizePreset == BufferSizePreset.AUTO) {
                    socTelemetry.resolvedReadAheadMb.toFloat().coerceIn(4f, 32f)
                } else {
                    config.readAheadMb.toFloat().coerceIn(4f, 32f)
                },
                onValueChange = { v ->
                    onUpdateConfig {
                        it.copy(
                            bufferSizePreset = if (it.bufferSizePreset == BufferSizePreset.AUTO) BufferSizePreset.KB_512 else it.bufferSizePreset,
                            readAheadMb = v.toInt()
                        )
                    }
                },
                valueRange = 4f..32f,
                steps = 6
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingToggleRow(
                title = tr(R.string.label_auto_memory_cleanup),
                subtitle = tr(R.string.label_auto_memory_cleanup_desc),
                checked = config.autoMemoryCleanup,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(autoMemoryCleanup = checked) }
                },
                switchTag = "auto_memory_cleanup_switch"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onClearStreamCache,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("clear_stream_cache_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr(R.string.action_clear_cache), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    onClick = onClearTranscodedFiles,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("clear_transcoded_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(tr(R.string.action_clear_transcoded), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun UpstreamProxyHeadersCard(
    userAgentText: String,
    refererText: String,
    onUserAgentChange: (String) -> Unit,
    onRefererChange: (String) -> Unit,
    onSave: () -> Unit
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Http, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                Text(tr(R.string.card_proxy_headers_title), style = MaterialTheme.typography.titleLarge)
            }
            Text(
                text = tr(R.string.card_proxy_headers_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_proxy_headers_body,
                testTag = "tip_proxy_headers"
            )

            OutlinedTextField(
                value = userAgentText,
                onValueChange = onUserAgentChange,
                label = { Text(tr(R.string.label_user_agent)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )

            OutlinedTextField(
                value = refererText,
                onValueChange = onRefererChange,
                label = { Text(tr(R.string.label_referer)) },
                placeholder = { Text("https://source-host.example/") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )

            Button(
                onClick = onSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_headers_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(tr(R.string.action_save_headers))
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTag: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTag != null) Modifier.testTag(switchTag) else Modifier
        )
    }
}
