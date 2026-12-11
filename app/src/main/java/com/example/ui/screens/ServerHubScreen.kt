package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.db.BridgedMediaEntity
import com.example.data.model.CodecFilterConfig
import com.example.data.model.ConnectedTvClient
import com.example.data.model.ServerStats
import com.example.data.model.SocPerformanceTelemetry
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentSwarmUiState
import com.example.media.CodecInspector
import com.example.ui.components.ActiveP2pSwarmCard
import com.example.ui.components.BeginnerLearnMoreTip
import com.example.ui.components.EndpointCopyRow
import com.example.ui.components.MetricTile
import com.example.ui.components.StatusPill
import com.example.ui.components.copyToClipboard
import com.example.ui.components.formatBytes
import com.example.ui.components.formatThroughput
import com.example.ui.components.localizeClientActivity
import com.example.ui.components.localizedBadge
import com.example.ui.components.localizedTitle
import com.example.ui.components.shareUrl
import com.example.ui.components.tr
import com.example.ui.theme.MonoFontFamily

@Composable
fun ServerHubScreen(
    stats: ServerStats,
    config: CodecFilterConfig,
    socTelemetry: SocPerformanceTelemetry,
    activeSwarms: List<TorrentSwarmUiState>,
    torrentEngineStatus: TorrentEngineStatus,
    recentMedia: List<BridgedMediaEntity>,
    urlInput: String,
    titleInput: String,
    isProbing: Boolean,
    isTabletMode: Boolean,
    isDarkTheme: Boolean,
    onUrlInputChange: (String) -> Unit,
    onTitleInputChange: (String) -> Unit,
    onToggleServer: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onOpenTvGuide: () -> Unit,
    onProbeRemoteUrl: () -> Unit,
    onPickLocalVideo: (Uri) -> Unit,
    onSelectTorrentFile: (String, Int) -> Unit,
    onRemoveTorrentSwarm: (String) -> Unit,
    onNavigateToBridge: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNotify: (String) -> Unit
) {
    val context = LocalContext.current
    val copiedTemplate = tr(R.string.toast_copied_item, "%s")

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onPickLocalVideo(uri)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "beacon_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beacon_alpha"
    )

    if (isTabletMode) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1.06f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    ServerHeroCard(
                        stats = stats,
                        config = config,
                        socTelemetry = socTelemetry,
                        pulseAlpha = pulseAlpha,
                        isDarkTheme = isDarkTheme,
                        onToggleServer = onToggleServer,
                        onRefreshNetwork = onRefreshNetwork,
                        onOpenTvGuide = onOpenTvGuide
                    )
                }
                item { TelemetryGrid(stats = stats) }
                if (stats.connectedClients.isNotEmpty()) {
                    item {
                        ConnectedTvClientsCard(
                            clients = stats.connectedClients,
                            pulseAlpha = pulseAlpha,
                            onOpenDiagnostics = onNavigateToDiagnostics
                        )
                    }
                }
                item {
                    QuickBridgeProbeCard(
                        config = config,
                        urlInput = urlInput,
                        titleInput = titleInput,
                        isProbing = isProbing,
                        onUrlInputChange = onUrlInputChange,
                        onTitleInputChange = onTitleInputChange,
                        onProbeRemoteUrl = onProbeRemoteUrl,
                        onLaunchVideoPicker = { videoPickerLauncher.launch(arrayOf("video/*")) }
                    )
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(0.94f)
                    .fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    EndpointsSection(
                        stats = stats,
                        p2pLive = torrentEngineStatus.isRunning,
                        onCopy = { label, url ->
                            copyToClipboard(context, label, url)
                            onNotify(copiedTemplate.replace("%s", label))
                        },
                        onShare = { title, url -> shareUrl(context, title, url) }
                    )
                }
                if (activeSwarms.isNotEmpty()) {
                    item {
                        Text(
                            text = tr(R.string.section_active_p2p, activeSwarms.size),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    items(activeSwarms, key = { "p2p_${it.infoHash}" }) { swarm ->
                        ActiveP2pSwarmCard(
                            swarm = swarm,
                            baseUrl = stats.baseUrl,
                            onSelectFile = { fileIdx -> onSelectTorrentFile(swarm.infoHash, fileIdx) },
                            onCopyTvUrl = { tvUrl ->
                                copyToClipboard(context, swarm.displayName, tvUrl)
                                onNotify(copiedTemplate.replace("%s", swarm.displayName))
                            },
                            onRemoveSwarm = { onRemoveTorrentSwarm(swarm.infoHash) },
                            onOpenFullTelemetry = onNavigateToDiagnostics
                        )
                    }
                }
                if (recentMedia.isNotEmpty()) {
                    item {
                        RecentMediaHeader(onNavigateToBridge = onNavigateToBridge)
                    }
                    items(recentMedia.take(5), key = { it.id }) { item ->
                        RecentMediaRowCard(
                            item = item,
                            baseUrl = stats.baseUrl,
                            onCopy = { url ->
                                copyToClipboard(context, item.title, url)
                                onNotify(copiedTemplate.replace("%s", item.title))
                            }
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
            item {
                ServerHeroCard(
                    stats = stats,
                    config = config,
                    socTelemetry = socTelemetry,
                    pulseAlpha = pulseAlpha,
                    isDarkTheme = isDarkTheme,
                    onToggleServer = onToggleServer,
                    onRefreshNetwork = onRefreshNetwork,
                    onOpenTvGuide = onOpenTvGuide
                )
            }
            item { TelemetryGrid(stats = stats) }
            if (stats.connectedClients.isNotEmpty()) {
                item {
                    ConnectedTvClientsCard(
                        clients = stats.connectedClients,
                        pulseAlpha = pulseAlpha,
                        onOpenDiagnostics = onNavigateToDiagnostics
                    )
                }
            }
            if (activeSwarms.isNotEmpty()) {
                item {
                    Text(
                        text = tr(R.string.section_active_p2p, activeSwarms.size),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                items(activeSwarms, key = { "p2p_${it.infoHash}" }) { swarm ->
                    ActiveP2pSwarmCard(
                        swarm = swarm,
                        baseUrl = stats.baseUrl,
                        onSelectFile = { fileIdx -> onSelectTorrentFile(swarm.infoHash, fileIdx) },
                        onCopyTvUrl = { tvUrl ->
                            copyToClipboard(context, swarm.displayName, tvUrl)
                            onNotify(copiedTemplate.replace("%s", swarm.displayName))
                        },
                        onRemoveSwarm = { onRemoveTorrentSwarm(swarm.infoHash) },
                        onOpenFullTelemetry = onNavigateToDiagnostics
                    )
                }
            }
            item {
                EndpointsSection(
                    stats = stats,
                    p2pLive = torrentEngineStatus.isRunning,
                    onCopy = { label, url ->
                        copyToClipboard(context, label, url)
                        onNotify(copiedTemplate.replace("%s", label))
                    },
                    onShare = { title, url -> shareUrl(context, title, url) }
                )
            }
            item {
                QuickBridgeProbeCard(
                    config = config,
                    urlInput = urlInput,
                    titleInput = titleInput,
                    isProbing = isProbing,
                    onUrlInputChange = onUrlInputChange,
                    onTitleInputChange = onTitleInputChange,
                    onProbeRemoteUrl = onProbeRemoteUrl,
                    onLaunchVideoPicker = { videoPickerLauncher.launch(arrayOf("video/*")) }
                )
            }
            if (recentMedia.isNotEmpty()) {
                item { RecentMediaHeader(onNavigateToBridge = onNavigateToBridge) }
                items(recentMedia.take(3), key = { it.id }) { item ->
                    RecentMediaRowCard(
                        item = item,
                        baseUrl = stats.baseUrl,
                        onCopy = { url ->
                            copyToClipboard(context, item.title, url)
                            onNotify(copiedTemplate.replace("%s", item.title))
                        }
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ServerHeroCard(
    stats: ServerStats,
    config: CodecFilterConfig,
    socTelemetry: SocPerformanceTelemetry,
    pulseAlpha: Float,
    isDarkTheme: Boolean,
    onToggleServer: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onOpenTvGuide: () -> Unit
) {
    val imageAlpha = if (isDarkTheme) {
        if (stats.isRunning) 0.38f else 0.22f
    } else {
        if (stats.isRunning) 0.16f else 0.10f
    }
    val topScrimAlpha = if (isDarkTheme) 0.48f else 0.78f
    val midScrimAlpha = if (isDarkTheme) 0.88f else 0.94f

    val heroBorderColor by animateColorAsState(
        targetValue = if (stats.isRunning) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.62f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        label = "hero_border"
    )

    Card(
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(
            width = 1.dp,
            color = heroBorderColor
        ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(id = R.drawable.img_bridge_hero_1796866834529),
                contentDescription = tr(R.string.cd_server_hero),
                modifier = Modifier
                    .matchParentSize()
                    .alpha(imageAlpha),
                contentScale = ContentScale.Crop
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.background.copy(alpha = topScrimAlpha),
                                MaterialTheme.colorScheme.background.copy(alpha = midScrimAlpha),
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .alpha(if (stats.isRunning) pulseAlpha else 1f)
                                .background(
                                    if (stats.isRunning) MaterialTheme.colorScheme.tertiary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                        )
                        Text(
                            text = if (stats.isRunning) {
                                tr(R.string.server_status_online)
                            } else {
                                tr(R.string.server_status_offline)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (stats.isRunning) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AnimatedVisibility(visible = socTelemetry.isThermalThrottling) {
                            StatusPill(
                                text = tr(R.string.badge_thermal_guard),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        }
                        if (config.downstreamLimitMbps > 0) {
                            StatusPill(
                                text = tr(R.string.badge_cap_mbps, config.downstreamLimitMbps),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.secondary
                            )
                        }
                        StatusPill(
                            text = config.tvProfile.localizedBadge(),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                        IconButton(
                            onClick = onRefreshNetwork,
                            modifier = Modifier.testTag("refresh_network_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = tr(R.string.cd_refresh_network),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = tr(R.string.server_hero_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (stats.isRunning) {
                            tr(R.string.server_hero_running, stats.baseUrl)
                        } else {
                            tr(R.string.server_hero_standby)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = !stats.lastError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stats.lastError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onToggleServer,
                        modifier = Modifier
                            .weight(1.48f)
                            .height(52.dp)
                            .testTag("toggle_server_button"),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (stats.isRunning) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            contentColor = if (stats.isRunning) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimary
                            }
                        )
                    ) {
                        Icon(
                            imageVector = if (stats.isRunning) Icons.Filled.Stop else Icons.Filled.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (stats.isRunning) {
                                tr(R.string.action_stop_server)
                            } else {
                                tr(R.string.action_start_server)
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onOpenTvGuide,
                        modifier = Modifier
                            .weight(0.92f)
                            .height(52.dp)
                            .testTag("tv_setup_guide_button"),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tv,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(tr(R.string.action_tv_guide_short), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryGrid(stats: ServerStats) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricTile(
                label = tr(R.string.metric_active_clients),
                value = "${stats.activeConnections}",
                accent = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = tr(R.string.metric_lan_throughput),
                value = formatThroughput(stats.currentThroughputBps),
                accent = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricTile(
                label = tr(R.string.metric_cache_hit),
                value = tr(R.string.metric_requests_short, stats.cacheHitRatioPercent, stats.totalRequestsServed),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = tr(R.string.metric_local_storage),
                value = formatBytes(stats.diskCacheBytes + stats.transcodedBytes + stats.p2pCacheBytes),
                accent = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ConnectedTvClientsCard(
    clients: List<ConnectedTvClient>,
    pulseAlpha: Float,
    onOpenDiagnostics: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("connected_tv_clients_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        imageVector = Icons.Filled.Tv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = tr(R.string.section_connected_tvs, clients.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(
                    onClick = onOpenDiagnostics,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("connected_clients_diagnostics_btn")
                ) {
                    Text(
                        text = tr(R.string.action_view_peers_pieces),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            clients.forEach { client ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .alpha(if (client.isStreamingNow) pulseAlpha else 0.9f)
                                    .background(MaterialTheme.colorScheme.tertiary)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = client.deviceLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    StatusPill(
                                        text = client.clientAppTag,
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    text = "${client.ip} · ↑ ${formatThroughput(client.currentThroughputBps)}",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = localizeClientActivity(client.lastActivity),
                            containerColor = if (client.isStreamingNow) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (client.isStreamingNow) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondary
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EndpointsSection(
    stats: ServerStats,
    p2pLive: Boolean,
    onCopy: (String, String) -> Unit,
    onShare: (String, String) -> Unit
) {
    val serverLabel = tr(R.string.endpoint_server_label)
    val addonLabel = tr(R.string.endpoint_addon_label)
    val webLabel = tr(R.string.endpoint_web_label)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = tr(R.string.section_tv_endpoints),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (p2pLive) {
                    StatusPill(
                        text = tr(R.string.badge_p2p_live),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                }
                if (stats.nsdRegistered) {
                    StatusPill(
                        text = tr(R.string.badge_mdns_live),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }

        BeginnerLearnMoreTip(
            bodyRes = R.string.tip_endpoints_body,
            testTag = "tip_endpoints"
        )

        EndpointCopyRow(
            label = serverLabel,
            url = stats.baseUrl,
            hint = tr(R.string.endpoint_server_hint),
            onCopy = { onCopy(serverLabel, stats.baseUrl) },
            onShare = { onShare(serverLabel, stats.baseUrl) },
            testTagPrefix = "endpoint_server"
        )

        EndpointCopyRow(
            label = addonLabel,
            url = stats.stremioAddonUrl,
            hint = tr(R.string.endpoint_addon_hint),
            onCopy = { onCopy(addonLabel, stats.stremioAddonUrl) },
            onShare = { onShare(addonLabel, stats.stremioAddonUrl) },
            testTagPrefix = "endpoint_addon"
        )

        EndpointCopyRow(
            label = webLabel,
            url = stats.webPanelUrl,
            hint = tr(R.string.endpoint_web_hint),
            onCopy = { onCopy(webLabel, stats.webPanelUrl) },
            onShare = { onShare(webLabel, stats.webPanelUrl) },
            testTagPrefix = "endpoint_web"
        )
    }
}

@Composable
private fun QuickBridgeProbeCard(
    config: CodecFilterConfig,
    urlInput: String,
    titleInput: String,
    isProbing: Boolean,
    onUrlInputChange: (String) -> Unit,
    onTitleInputChange: (String) -> Unit,
    onProbeRemoteUrl: () -> Unit,
    onLaunchVideoPicker: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_bridge_probe_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (config.autoTranscodeOnProbe) {
                                tr(R.string.card_bridge_probe_auto_desc, config.tvProfile.localizedTitle())
                            } else {
                                tr(R.string.card_bridge_probe_manual_desc)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (config.autoTranscodeOnProbe) {
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = tr(R.string.badge_auto_tx),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_probe_body,
                testTag = "tip_probe"
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = onUrlInputChange,
                label = { Text(tr(R.string.label_stream_url)) },
                placeholder = { Text(tr(R.string.placeholder_stream_url)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("stream_url_input"),
                shape = RoundedCornerShape(12.dp)
            )

            OutlinedTextField(
                value = titleInput,
                onValueChange = onTitleInputChange,
                label = { Text(tr(R.string.label_display_title)) },
                placeholder = { Text(tr(R.string.placeholder_display_title)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("stream_title_input"),
                shape = RoundedCornerShape(12.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onProbeRemoteUrl,
                    enabled = !isProbing && urlInput.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("probe_url_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isProbing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(tr(R.string.action_probing), maxLines = 1)
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(tr(R.string.action_probe_and_bridge), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                FilledTonalButton(
                    onClick = onLaunchVideoPicker,
                    enabled = !isProbing,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("pick_local_video_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr(R.string.action_pick_local_video), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun RecentMediaHeader(onNavigateToBridge: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = tr(R.string.section_recent_media),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        TextButton(
            onClick = onNavigateToBridge,
            modifier = Modifier.testTag("view_all_media_button")
        ) {
            Text(tr(R.string.action_manage_all))
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun RecentMediaRowCard(
    item: BridgedMediaEntity,
    baseUrl: String,
    onCopy: (String) -> Unit
) {
    val streamUrl = "$baseUrl/stream/${item.id}.mp4"
    val isTranscoded = !item.transcodedFilePath.isNullOrBlank()
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${item.containerFormat} · ${CodecInspector.friendlyCodecName(item.videoMime)} · ${CodecInspector.friendlyCodecName(item.audioMime)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            FilledTonalButton(
                onClick = { onCopy(streamUrl) },
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = if (isTranscoded) tr(R.string.action_copy_tv_mp4) else tr(R.string.action_copy_link),
                    maxLines = 1
                )
            }
        }
    }
}
