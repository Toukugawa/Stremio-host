package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.db.BridgedMediaEntity
import com.example.data.model.BridgeMediaStatus
import com.example.data.model.CodecFilterConfig
import com.example.data.model.DetectedSocInfo
import com.example.data.model.ServerStats
import com.example.data.model.SocTweakMode
import com.example.data.model.TvProfile
import com.example.media.ActiveTranscodeJob
import com.example.media.CodecInspector
import com.example.media.SocDetector
import com.example.ui.components.BeginnerLearnMoreTip
import com.example.ui.components.StatusPill
import com.example.ui.components.copyToClipboard
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.localizedBadge
import com.example.ui.components.localizedDetail
import com.example.ui.components.localizedLabel
import com.example.ui.components.localizedSubtitle
import com.example.ui.components.localizedTitle
import com.example.ui.components.shareUrl
import com.example.ui.components.tr
import com.example.ui.theme.MonoFontFamily

@Composable
fun TranscodeBridgeScreen(
    stats: ServerStats,
    config: CodecFilterConfig,
    detectedSoc: DetectedSocInfo,
    mediaList: List<BridgedMediaEntity>,
    activeTranscode: ActiveTranscodeJob?,
    isTabletMode: Boolean,
    onApplyProfile: (TvProfile) -> Unit,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onStartTranscode: (BridgedMediaEntity, Boolean) -> Unit,
    onCancelTranscode: () -> Unit,
    onDeleteMedia: (BridgedMediaEntity) -> Unit,
    onNotify: (String) -> Unit
) {
    val context = LocalContext.current
    val copiedTemplate = tr(R.string.toast_copied_item, "%s")
    var showGranularRules by remember { mutableStateOf(false) }
    val effectiveSoc = SocDetector.resolveEffectiveSoc(config.socTweakMode, detectedSoc)

    if (isTabletMode) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1.04f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (activeTranscode != null) {
                    item {
                        ActiveTranscodeBanner(
                            activeTranscode = activeTranscode,
                            onCancelTranscode = onCancelTranscode
                        )
                    }
                }
                item {
                    TvProfilesSection(
                        config = config,
                        onApplyProfile = onApplyProfile
                    )
                }
                item {
                    SiliconAndFragCard(
                        config = config,
                        detectedSoc = detectedSoc,
                        effectiveSoc = effectiveSoc,
                        onUpdateConfig = onUpdateConfig,
                        onNotify = onNotify
                    )
                }
                item {
                    GranularCodecRulesCard(
                        config = config,
                        showGranularRules = showGranularRules,
                        onToggleExpand = { showGranularRules = !showGranularRules },
                        onUpdateConfig = onUpdateConfig
                    )
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(0.96f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Text(
                        text = tr(R.string.section_bridged_library, mediaList.size),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                if (mediaList.isEmpty()) {
                    item { EmptyMediaLibraryCard() }
                } else {
                    items(mediaList, key = { it.id }) { item ->
                        BridgedMediaCard(
                            item = item,
                            baseUrl = stats.baseUrl,
                            isAnotherJobRunning = activeTranscode != null && activeTranscode.mediaId != item.id,
                            onStartTranscode = { forceFull -> onStartTranscode(item, forceFull) },
                            onCopyMp4 = {
                                val url = "${stats.baseUrl}/stream/${item.id}.mp4"
                                copyToClipboard(context, "${item.title} MP4", url)
                                onNotify(copiedTemplate.replace("%s", "${item.title} MP4"))
                            },
                            onCopyHls = {
                                val url = "${stats.baseUrl}/hls/${item.id}/playlist.m3u8"
                                copyToClipboard(context, "${item.title} HLS", url)
                                onNotify(copiedTemplate.replace("%s", "${item.title} HLS"))
                            },
                            onShare = {
                                shareUrl(context, item.title, "${stats.baseUrl}/stream/${item.id}.mp4")
                            },
                            onDelete = { onDeleteMedia(item) }
                        )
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
            if (activeTranscode != null) {
                item {
                    ActiveTranscodeBanner(
                        activeTranscode = activeTranscode,
                        onCancelTranscode = onCancelTranscode
                    )
                }
            }
            item {
                TvProfilesSection(
                    config = config,
                    onApplyProfile = onApplyProfile
                )
            }
            item {
                SiliconAndFragCard(
                    config = config,
                    detectedSoc = detectedSoc,
                    effectiveSoc = effectiveSoc,
                    onUpdateConfig = onUpdateConfig,
                    onNotify = onNotify
                )
            }
            item {
                GranularCodecRulesCard(
                    config = config,
                    showGranularRules = showGranularRules,
                    onToggleExpand = { showGranularRules = !showGranularRules },
                    onUpdateConfig = onUpdateConfig
                )
            }
            item {
                Text(
                    text = tr(R.string.section_bridged_library, mediaList.size),
                    style = MaterialTheme.typography.titleLarge
                )
            }
            if (mediaList.isEmpty()) {
                item { EmptyMediaLibraryCard() }
            } else {
                items(mediaList, key = { it.id }) { item ->
                    BridgedMediaCard(
                        item = item,
                        baseUrl = stats.baseUrl,
                        isAnotherJobRunning = activeTranscode != null && activeTranscode.mediaId != item.id,
                        onStartTranscode = { forceFull -> onStartTranscode(item, forceFull) },
                        onCopyMp4 = {
                            val url = "${stats.baseUrl}/stream/${item.id}.mp4"
                            copyToClipboard(context, "${item.title} MP4", url)
                            onNotify(copiedTemplate.replace("%s", "${item.title} MP4"))
                        },
                        onCopyHls = {
                            val url = "${stats.baseUrl}/hls/${item.id}/playlist.m3u8"
                            copyToClipboard(context, "${item.title} HLS", url)
                            onNotify(copiedTemplate.replace("%s", "${item.title} HLS"))
                        },
                        onShare = {
                            shareUrl(context, item.title, "${stats.baseUrl}/stream/${item.id}.mp4")
                        },
                        onDelete = { onDeleteMedia(item) }
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ActiveTranscodeBanner(
    activeTranscode: ActiveTranscodeJob,
    onCancelTranscode: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${activeTranscode.modeLabel} · ${activeTranscode.progressPercent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = activeTranscode.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onCancelTranscode,
                    modifier = Modifier.testTag("cancel_transcode_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cancel,
                        contentDescription = tr(R.string.cd_cancel_transcode),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            LinearProgressIndicator(
                progress = { activeTranscode.progressPercent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                color = MaterialTheme.colorScheme.secondary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerLowest
            )
        }
    }
}

@Composable
private fun TvProfilesSection(
    config: CodecFilterConfig,
    onApplyProfile: (TvProfile) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = tr(R.string.section_tv_profiles),
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            text = tr(R.string.section_tv_profiles_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        BeginnerLearnMoreTip(
            bodyRes = R.string.tip_tv_profile_body,
            testTag = "tip_tv_profile"
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(TvProfile.entries, key = { it.id }) { profile ->
                val selected = config.tvProfile == profile
                Card(
                    modifier = Modifier
                        .width(248.dp)
                        .testTag("tv_profile_${profile.id}")
                        .clickable { onApplyProfile(profile) },
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        }
                    ),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                text = profile.localizedBadge(),
                                containerColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(
                            text = profile.localizedTitle(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = profile.localizedSubtitle(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SiliconAndFragCard(
    config: CodecFilterConfig,
    detectedSoc: DetectedSocInfo,
    effectiveSoc: SocTweakMode,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit,
    onNotify: (String) -> Unit
) {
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr(R.string.card_silicon_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = tr(R.string.label_detected_soc, detectedSoc.chipsetName),
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(
                    text = if (config.useSoftwareEncoder) tr(R.string.badge_sw_fallback) else effectiveSoc.localizedLabel(),
                    containerColor = if (config.useSoftwareEncoder) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = if (config.useSoftwareEncoder) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_silicon_body,
                testTag = "tip_silicon"
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SocTweakMode.entries.forEach { mode ->
                    val labelText = mode.localizedLabel()
                    FilterChip(
                        selected = config.socTweakMode == mode,
                        onClick = {
                            onUpdateConfig { it.copy(socTweakMode = mode) }
                            onNotify(labelText)
                        },
                        label = { Text(labelText, maxLines = 1) },
                        modifier = Modifier.testTag("soc_mode_${mode.id}")
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Text(
                    text = if (config.useSoftwareEncoder) {
                        tr(R.string.soc_detail_sw_active)
                    } else {
                        effectiveSoc.localizedDetail()
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            CodecSwitchRow(
                title = tr(R.string.switch_sw_encoder_title),
                subtitle = if (config.useSoftwareEncoder) {
                    tr(R.string.switch_sw_encoder_on)
                } else {
                    tr(R.string.switch_sw_encoder_off, detectedSoc.preferredHwEncoderName ?: detectedSoc.architectureTag)
                },
                checked = config.useSoftwareEncoder,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(useSoftwareEncoder = checked) }
                },
                switchTag = "software_encoder_switch"
            )

            CodecSwitchRow(
                title = tr(R.string.switch_dirty_frag_title),
                subtitle = if (config.enableDirtyFrag) {
                    tr(R.string.switch_dirty_frag_on)
                } else {
                    tr(R.string.switch_dirty_frag_off)
                },
                checked = config.enableDirtyFrag,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(enableDirtyFrag = checked) }
                },
                switchTag = "dirty_frag_switch"
            )
        }
    }
}

@Composable
private fun GranularCodecRulesCard(
    config: CodecFilterConfig,
    showGranularRules: Boolean,
    onToggleExpand: () -> Unit,
    onUpdateConfig: ((CodecFilterConfig) -> CodecFilterConfig) -> Unit
) {
    val origLabel = tr(R.string.res_original)
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(16.dp)
                    .testTag("toggle_codec_rules_btn"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.FilterAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_codec_rules_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "${if (config.maxOutputHeight == 0) origLabel else "${config.maxOutputHeight}p"} · ${config.targetVideoBitrateMbps}M · ${if (config.legacyHlsStrictMp4) "HLS v3" else "HLS v4"} · ${if (config.enableDirtyFrag) tr(R.string.badge_dirty_frag) else tr(R.string.badge_clean_mp4)}",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (showGranularRules) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = tr(R.string.cd_toggle_rules)
                )
            }

            AnimatedVisibility(visible = showGranularRules) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    CodecSwitchRow(
                        title = tr(R.string.switch_auto_transcode_title),
                        subtitle = tr(R.string.switch_auto_transcode_desc),
                        checked = config.autoTranscodeOnProbe,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(autoTranscodeOnProbe = checked) }
                        },
                        switchTag = "auto_transcode_switch"
                    )
                    CodecSwitchRow(
                        title = tr(R.string.switch_legacy_hls_title),
                        subtitle = tr(R.string.switch_legacy_hls_desc),
                        checked = config.legacyHlsStrictMp4,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(legacyHlsStrictMp4 = checked) }
                        },
                        switchTag = "legacy_hls_strict_mp4_switch"
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    CodecSwitchRow(
                        title = tr(R.string.switch_hevc_title),
                        subtitle = tr(R.string.switch_hevc_desc),
                        checked = config.transcodeHevcToH264,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(transcodeHevcToH264 = checked) }
                        }
                    )
                    CodecSwitchRow(
                        title = tr(R.string.switch_av1_title),
                        subtitle = tr(R.string.switch_av1_desc),
                        checked = config.transcodeAv1Vp9ToH264,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(transcodeAv1Vp9ToH264 = checked) }
                        }
                    )
                    CodecSwitchRow(
                        title = tr(R.string.switch_audio_title),
                        subtitle = tr(R.string.switch_audio_desc),
                        checked = config.transcodeIncompatibleAudioToAac,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(transcodeIncompatibleAudioToAac = checked) }
                        }
                    )
                    CodecSwitchRow(
                        title = tr(R.string.switch_remux_title),
                        subtitle = tr(R.string.switch_remux_desc),
                        checked = config.remuxMkvToMp4,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(remuxMkvToMp4 = checked) }
                        }
                    )

                    Text(
                        text = tr(R.string.label_max_resolution),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to origLabel, 1080 to "1080p", 720 to "720p").forEach { (h, label) ->
                            FilterChip(
                                selected = config.maxOutputHeight == h,
                                onClick = { onUpdateConfig { it.copy(maxOutputHeight = h) } },
                                label = { Text(label) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = tr(R.string.label_target_bitrate),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${config.targetVideoBitrateMbps} Mbps",
                            fontFamily = MonoFontFamily,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = config.targetVideoBitrateMbps.toFloat(),
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(targetVideoBitrateMbps = v.toInt()) }
                        },
                        valueRange = 4f..24f,
                        steps = 9
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyMediaLibraryCard() {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.MovieFilter,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = tr(R.string.empty_library_title),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = tr(R.string.empty_library_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BridgedMediaCard(
    item: BridgedMediaEntity,
    baseUrl: String,
    isAnotherJobRunning: Boolean,
    onStartTranscode: (Boolean) -> Unit,
    onCopyMp4: () -> Unit,
    onCopyHls: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val isTranscoded = item.status == BridgeMediaStatus.TRANSCODED_READY.name && !item.transcodedFilePath.isNullOrBlank()
    val isTranscoding = item.status == BridgeMediaStatus.TRANSCODING.name
    val isError = item.status == BridgeMediaStatus.ERROR.name
    val needsFix = !isTranscoded && (item.needsVideoTranscode || item.needsAudioTranscode || item.needsContainerRemux)

    val (badgeText, badgeBg, badgeFg) = when {
        isTranscoded -> Triple(tr(R.string.badge_mp4_ready), MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary)
        isTranscoding -> Triple(tr(R.string.badge_transcoding_pct, item.transcodeProgress), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.secondary)
        isError -> Triple(tr(R.string.badge_transcode_error), MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error)
        needsFix -> Triple(tr(R.string.badge_needs_fix), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.secondary)
        else -> Triple(tr(R.string.badge_direct_ok), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.tertiary)
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = 1.dp,
            color = if (isTranscoded) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    StatusPill(text = badgeText, containerColor = badgeBg, contentColor = badgeFg)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    IconButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, contentDescription = tr(R.string.cd_share_endpoint), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = tr(R.string.cd_delete_item), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill(
                    text = if (isTranscoded) "MP4" else item.containerFormat,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
                StatusPill(
                    text = if (isTranscoded) "H.264" else CodecInspector.friendlyCodecName(item.videoMime),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (item.needsVideoTranscode && !isTranscoded) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                )
                StatusPill(
                    text = if (isTranscoded) "AAC" else CodecInspector.friendlyCodecName(item.audioMime),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (item.needsAudioTranscode && !isTranscoded) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary
                )
                if (item.height > 0) {
                    StatusPill(
                        text = "${item.height}p",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val sizeText = when {
                isTranscoded && item.transcodedFileBytes > 0 -> tr(R.string.media_output_size, formatBytes(item.transcodedFileBytes))
                item.contentLengthBytes > 0 -> tr(R.string.media_source_size, formatBytes(item.contentLengthBytes))
                else -> tr(R.string.media_streamed_cache)
            }
            Text(
                text = tr(R.string.media_duration_fmt, sizeText, formatDuration(item.durationMs)),
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Filled.Warning else if (isTranscoded || !needsFix) Icons.Filled.CheckCircle else Icons.Filled.Tune,
                        contentDescription = null,
                        tint = if (isError) MaterialTheme.colorScheme.error else if (isTranscoded || !needsFix) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = when {
                            isError -> item.errorMessage ?: tr(R.string.badge_transcode_error)
                            isTranscoded -> tr(R.string.media_converted_ready, "$baseUrl/stream/${item.id}.mp4")
                            else -> item.verdictDetail
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isTranscoding) {
                LinearProgressIndicator(
                    progress = { item.transcodeProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onStartTranscode(!needsFix) },
                    enabled = !isTranscoding && !isAnotherJobRunning,
                    modifier = Modifier
                        .weight(1.2f)
                        .height(48.dp)
                        .testTag("transcode_item_${item.id}"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when {
                            isTranscoding -> tr(R.string.action_converting)
                            isTranscoded -> tr(R.string.action_retranscode)
                            needsFix -> tr(R.string.action_transcode_for_tv)
                            else -> tr(R.string.action_force_mp4)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onCopyMp4,
                    modifier = Modifier
                        .weight(0.9f)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("MP4", maxLines = 1)
                }

                TextButton(
                    onClick = onCopyHls,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("HLS")
                }
            }
        }
    }
}

@Composable
private fun CodecSwitchRow(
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
